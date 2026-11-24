package com.ravnex.clip;

import android.content.Context;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;

final class OfflineSpeech {
    record Word(long startMs, long endMs, String text, float confidence) {}

    interface Progress { void update(long positionUs); }
    static {
        System.loadLibrary("ravnex_speech");
    }

    static List<Word> recognize(Context context, Uri uri, AtomicBoolean cancelled, Progress progress)
            throws Exception {
        File model = OfflineModels.file(context, "whisper-small-q5_1.bin", cancelled);
        long handle = open(model.getAbsolutePath());
        if (handle == 0) throw new IOException("Türkçe konuşma modeli açılamadı.");
        List<Word> words = new ArrayList<>();
        int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1));
        try {
            PcmAudio.read(context, uri, cancelled, (startUs, samples) -> {
                if (cancelled.get()) throw new CancellationException();
                progress.update(startUs);
                if (samples.length < PcmAudio.RATE / 4 || quiet(samples)) return;
                byte[] result = infer(handle, samples, threads, cancelled);
                if (cancelled.get()) throw new CancellationException();
                if (result == null) throw new IOException("Konuşma tanıma durdu.");
                List<Word> window = parse(startUs / 1000, samples, result);
                merge(words, window);
            });
        } finally {
            close(handle);
        }
        return words;
    }

    private static boolean quiet(float[] samples) {
        double high = 0;
        for (int i = 0; i + 800 <= samples.length; i += 800) {
            double power = 0;
            for (int j = i; j < i + 800; j++) power += samples[j] * samples[j];
            high = Math.max(high, power / 800);
        }
        return high < 0.000004;
    }

    private static List<Word> parse(long offset, float[] samples, byte[] data) throws Exception {
        JSONArray segments = new JSONArray(new String(data, StandardCharsets.UTF_8));
        List<Word> words = new ArrayList<>();
        long duration = samples.length * 1000L / PcmAudio.RATE;
        String previousText = "";
        long previousEnd = -1000;
        for (int i = 0; i < segments.length(); i++) {
            JSONArray segment = segments.getJSONArray(i);
            long start = Math.max(0, segment.getLong(0) * 10);
            long end = Math.min(duration, segment.getLong(1) * 10);
            if (end <= start || !active(samples, start, end)) continue;
            JSONArray tokens = segment.getJSONArray(2);
            List<Word> phrase = new ArrayList<>();
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            long begin = -1, finish = -1;
            double confidence = 0;
            int count = 0;
            for (int j = 0; j < tokens.length(); j++) {
                JSONArray token = tokens.getJSONArray(j);
                String hex = token.getString(3);
                byte[] bytes = new byte[hex.length() / 2];
                for (int k = 0; k < bytes.length; k++) {
                    bytes[k] = (byte)Integer.parseInt(hex.substring(k * 2, k * 2 + 2), 16);
                }
                if (bytes.length == 0) continue;
                if (bytes[0] == 32 && text.size() > 0) {
                    add(phrase, text, offset, start, end, begin, finish, confidence, count);
                    text.reset();
                    begin = -1;
                    finish = -1;
                    confidence = 0;
                    count = 0;
                }
                if (token.getLong(0) >= 0 && begin < 0) begin = token.getLong(0) * 10;
                if (token.getLong(1) >= 0) finish = Math.max(finish, token.getLong(1) * 10);
                text.write(bytes);
                confidence += token.getDouble(2);
                count++;
            }
            add(phrase, text, offset, start, end, begin, finish, confidence, count);
            String normalized = String.join(" ", phrase.stream().map(Word::text).toArray(String[]::new))
                    .toLowerCase(Locale.forLanguageTag("tr")).replaceAll("[^\\p{L}\\p{N} ]", "").trim();
            if (normalized.isEmpty() || (normalized.equals(previousText) && start - previousEnd < 400)) continue;
            previousText = normalized;
            previousEnd = end;
            words.addAll(phrase);
        }
        return words;
    }

    private static boolean active(float[] samples, long startMs, long endMs) {
        int start = (int)(startMs * PcmAudio.RATE / 1000);
        int end = (int)(endMs * PcmAudio.RATE / 1000);
        double energy = 0;
        for (int i = start; i < end; i++) energy += samples[i] * samples[i];
        return end > start && energy / (end - start) >= 0.000001;
    }

    private static void add(List<Word> words, ByteArrayOutputStream text, long offset,
            long start, long end, long begin, long finish, double confidence, int count) {
        String value = new String(text.toByteArray(), StandardCharsets.UTF_8).trim();
        if (value.isEmpty() || count == 0) return;
        long from = Math.max(start, begin);
        long to = Math.min(end, finish);
        if (to <= from || begin < 0) {
            if (!value.matches(".*[\\p{L}\\p{N}].*") && !words.isEmpty()) {
                Word last = words.remove(words.size() - 1);
                words.add(new Word(last.startMs(), last.endMs(), last.text() + value, last.confidence()));
            }
            return;
        }
        words.add(new Word(offset + from, offset + to, value, (float)(confidence / count)));
    }

    private static void merge(List<Word> all, List<Word> window) {
        for (Word word : window) {
            if (all.isEmpty()) {
                all.add(word);
                continue;
            }
            Word previous = all.get(all.size() - 1);
            if (word.startMs() >= previous.endMs() - 80 && word.endMs() > previous.endMs()) {
                all.add(new Word(Math.max(previous.endMs(), word.startMs()), word.endMs(),
                        word.text(), word.confidence()));
            }
        }
    }

    private static native long open(String path);
    private static native byte[] infer(long handle, float[] audio, int threads, AtomicBoolean cancelled);
    private static native void close(long handle);
}
