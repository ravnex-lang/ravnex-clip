package com.ravnex.clip;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import android.content.Context;
import android.util.JsonReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/** XLM-R Unigram tokenization and the multilingual E5 attention-masked mean embedding. */
final class SemanticModel implements AutoCloseable {
    private static final int LIMIT = 128;
    private final OrtEnvironment environment = OrtEnvironment.getEnvironment();
    private final OrtSession session;
    private final Node root = new Node();
    private final int unknown;

    private static final class Node {
        Map<Integer, Node> children;
        int id = -1;
        double score;

        Node child(int code) {
            if (children == null) children = new HashMap<>();
            return children.computeIfAbsent(code, unused -> new Node());
        }
    }

    SemanticModel(Context context, AtomicBoolean cancelled) throws Exception {
        var file = OfflineModels.file(context, "e5-small-int8.onnx", cancelled);
        int unknownId = -1;
        try (var input = context.getAssets().open("e5-tokenizer.json");
             var reader = new JsonReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            reader.beginObject();
            while (reader.hasNext()) {
                if (reader.nextName().equals("model")) unknownId = readModel(reader, cancelled);
                else reader.skipValue();
            }
            reader.endObject();
        }
        if (unknownId < 0) throw new IOException("Klip modelinin sözcük ayrıştırıcısı uyumsuz.");
        unknown = unknownId;
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            session = environment.createSession(file.getPath(), options);
        }
    }

    private int readModel(JsonReader reader, AtomicBoolean cancelled) throws IOException {
        int unknownId = -1;
        boolean unigram = false;
        reader.beginObject();
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "type" -> unigram = "Unigram".equals(reader.nextString());
                case "unk_id" -> unknownId = reader.nextInt();
                case "vocab" -> {
                    int id = 0;
                    reader.beginArray();
                    while (reader.hasNext()) {
                        if (cancelled.get()) throw new CancellationException();
                        reader.beginArray();
                        String piece = reader.nextString();
                        double score = reader.nextDouble();
                        reader.endArray();
                        if (id >= 4) {
                            Node node = root;
                            for (int offset = 0; offset < piece.length();) {
                                int code = piece.codePointAt(offset);
                                node = node.child(code);
                                offset += Character.charCount(code);
                            }
                            node.id = id;
                            node.score = score;
                        }
                        id++;
                    }
                    reader.endArray();
                }
                default -> reader.skipValue();
            }
        }
        reader.endObject();
        return unigram && root.children != null ? unknownId : -1;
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
                if (node.children == null) break;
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
