package com.ravnex.clip;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** XLM-R Unigram tokenization and the multilingual E5 attention-masked mean embedding. */
final class SemanticModel implements AutoCloseable {
    private static final int LIMIT = 128;
    private final OrtEnvironment environment = OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final Node root = new Node();
    private final int unknown;

    private static final class Node {
        final Map<Integer, Node> children = new HashMap<>();
        int id = -1;
        double score;
    }

    SemanticModel(Context context) throws Exception {
        String config;
        try (InputStream input = context.getAssets().open("e5-tokenizer.json");
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = input.read(buffer)) != -1) bytes.write(buffer, 0, n);
            config = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        }
        JSONObject model = new JSONObject(config).getJSONObject("model");
        if (!"Unigram".equals(model.getString("type"))) {
            throw new IllegalArgumentException("Klip modelinin sözcük ayrıştırıcısı uyumsuz.");
        }
        unknown = model.getInt("unk_id");
        JSONArray vocabulary = model.getJSONArray("vocab");
        for (int i = 0; i < vocabulary.length(); i++) {
            if (i < 4) continue;
            JSONArray piece = vocabulary.getJSONArray(i);
            Node node = root;
            for (int code : piece.getString(0).codePoints().toArray()) {
                node = node.children.computeIfAbsent(code, unused -> new Node());
            }
            node.id = i;
            node.score = piece.getDouble(1);
        }
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            session = environment.createSession(OfflineModels.file(context, "e5-small-int8.onnx").getPath(), options);
        }
    }

    long[] tokenize(String text) {
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).trim()
                .replaceAll("[\\p{Z}\\s]+", " ");
        int[] chars = ("▁" + normalized.replace(' ', '▁')).codePoints().limit(1600).toArray();
        double[] score = new double[chars.length + 1];
        Arrays.fill(score, Double.NEGATIVE_INFINITY);
        score[0] = 0;
        int[] previous = new int[score.length];
        int[] token = new int[score.length];
        for (int i = 0; i < chars.length; i++) {
            if (score[i] - 100 > score[i + 1]) {
                score[i + 1] = score[i] - 100;
                previous[i + 1] = i;
                token[i + 1] = unknown;
            }
            Node node = root;
            for (int j = i; j < chars.length; j++) {
                node = node.children.get(chars[j]);
                if (node == null) break;
                if (node.id >= 0 && score[i] + node.score > score[j + 1]) {
                    score[j + 1] = score[i] + node.score;
                    previous[j + 1] = i;
                    token[j + 1] = node.id;
                }
            }
        }
        int[] reversed = new int[chars.length];
        int count = 0;
        for (int i = chars.length; i > 0; i = previous[i]) reversed[count++] = token[i];
        int kept = Math.min(count, LIMIT - 2);
        long[] ids = new long[kept + 2];
        ids[0] = 0; // <s>
        for (int i = 0; i < kept; i++) ids[i + 1] = reversed[count - i - 1];
        ids[kept + 1] = 2; // </s>
        return ids;
    }

    float[] embed(String text) throws Exception {
        long[] ids = tokenize("passage: " + text);
        long[] mask = new long[ids.length];
        Arrays.fill(mask, 1L);
        try (OnnxTensor tokens = OnnxTensor.createTensor(environment, new long[][] { ids });
             OnnxTensor attention = OnnxTensor.createTensor(environment, new long[][] { mask })) {
            Map<String, OnnxTensor> inputs = new HashMap<>();
            inputs.put("input_ids", tokens);
            inputs.put("attention_mask", attention);
            if (session.getInputNames().contains("token_type_ids")) {
                try (OnnxTensor types = OnnxTensor.createTensor(environment, new long[][] { new long[ids.length] })) {
                    inputs.put("token_type_ids", types);
                    return encode(inputs);
                }
            }
            return encode(inputs);
        }
    }

    private float[] encode(Map<String, OnnxTensor> inputs) throws Exception {
        try (OrtSession.Result output = session.run(inputs)) {
            Object result = output.get("last_hidden_state").orElseGet(() -> output.get(0)).getValue();
            float[] embedding;
            if (result instanceof float[][][] tensor) {
                float[][] states = tensor[0];
                embedding = new float[states[0].length];
                for (float[] row : states) {
                    for (int i = 0; i < row.length; i++) embedding[i] += row[i];
                }
            } else {
                embedding = ((float[][])result)[0];
            }
            double length = 0;
            for (float value : embedding) length += value * value;
            if (length == 0 || !Double.isFinite(length)) {
                throw new IllegalStateException("Klip modeli geçerli sonuç üretmedi.");
            }
            double norm = Math.sqrt(length);
            for (int i = 0; i < embedding.length; i++) embedding[i] /= norm;
            return embedding;
        }
    }

    @Override public void close() throws Exception { session.close(); }
}
