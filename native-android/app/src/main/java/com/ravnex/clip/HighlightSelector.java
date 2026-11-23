package com.ravnex.clip;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

final class HighlightSelector {
    static final long MIN_MS = 10_000;

    record Span(long startMs, long endMs, String title) {}
    record Sentence(long startMs, long endMs, String text, int words, double confidence, boolean complete) {}
    private record Candidate(Span span, String text, double score) {}
    private record Ranked(Candidate candidate, float[] embedding, Set<String> terms) {}

    interface Embedder { float[] embed(String text) throws Exception; }

    static List<Span> select(List<OfflineSpeech.Word> words, long durationMs, long maxMs, int count,
                             List<Span> previous, AtomicBoolean cancelled, Embedder embedder) throws Exception {
        List<Sentence> sentences = sentences(words);
        ArrayList<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < sentences.size(); i++) {
            if (cancelled.get()) throw new CancellationException();
            Sentence first = sentences.get(i);
            long start = Math.max(0, first.startMs() - 180);
            StringBuilder content = new StringBuilder();
            double confidence = 0;
            long spoken = 0;
            int totalWords = 0;
            for (int j = i; j < sentences.size(); j++) {
                Sentence last = sentences.get(j);
                if (j > i && last.startMs() - sentences.get(j - 1).endMs() > 3500) break;
                long end = Math.min(durationMs, last.endMs() + 220);
                if (end - start > maxMs) break;
                if (content.length() > 0) content.append(' ');
                content.append(last.text());
                totalWords += last.words();
                spoken += last.endMs() - last.startMs();
                confidence += last.confidence() * last.words();
                long previousEnd = i > 0 ? sentences.get(i - 1).endMs() : 0;
                long nextStart = j + 1 < sentences.size() ? sentences.get(j + 1).startMs() : durationMs;
                long paddedEnd = Math.min(Math.max(end, start + MIN_MS), nextStart);
                long paddedStart = Math.max(previousEnd, Math.min(start, paddedEnd - MIN_MS));
                if (paddedEnd - paddedStart < MIN_MS || totalWords < 7 || !last.complete()) continue;
                double clarity = confidence / totalWords;
                if (clarity < 0.28) continue;
                Set<String> vocabulary = terms(content.toString());
                if (vocabulary.size() < 4) continue;
                double density = Math.min(1, spoken / (double)(paddedEnd - paddedStart));
                double ratio = (double)vocabulary.size() / totalWords;
                double position = Math.min(1, (end - start) / (double)Math.min(maxMs, 35_000));
                double score = 0.43 * clarity + 0.21 * density + 0.20 * ratio + 0.16 * position;
                String title = first.text().split("\\s+", 8).length > 7
                        ? String.join(" ", java.util.Arrays.copyOf(first.text().split("\\s+"), 7)) + "…"
                        : first.text();
                candidates.add(new Candidate(new Span(paddedStart, paddedEnd, title), content.toString(), score));
            }
        }
        candidates.sort(Comparator.comparingDouble(Candidate::score).reversed());
        List<Ranked> ranked = new ArrayList<>();
        List<Span> selected = new ArrayList<>();
        for (Candidate candidate : candidates) {
            if (cancelled.get()) throw new CancellationException();
            if (ranked.size() >= Math.max(24, count * 8)) break;
            if (previous.stream().anyMatch(span -> overlap(candidate.span(), span) > 0.15)) continue;
            if (ranked.stream().anyMatch(value -> overlap(candidate.span(), value.candidate().span()) > 0.7
                    && Math.abs(candidate.span().startMs() - value.candidate().span().startMs()) < 2000
                    && Math.abs(candidate.span().endMs() - value.candidate().span().endMs()) < 2000)) continue;
            ranked.add(new Ranked(candidate, embedder.embed(candidate.text()), terms(candidate.text())));
        }
        List<Ranked> accepted = new ArrayList<>();
        for (Span span : previous) {
            if (cancelled.get()) throw new CancellationException();
            StringBuilder transcript = new StringBuilder();
            for (Sentence sentence : sentences) {
                if (sentence.startMs() >= span.endMs()) break;
                if (sentence.endMs() <= span.startMs()) continue;
                if (transcript.length() > 0) transcript.append(' ');
                transcript.append(sentence.text());
            }
            String value = transcript.toString();
            if (!value.isEmpty()) accepted.add(new Ranked(new Candidate(span, value, 0),
                    embedder.embed(value), terms(value)));
        }
        while (selected.size() < count) {
            Ranked best = null;
            double bestScore = Double.NEGATIVE_INFINITY;
            for (Ranked candidate : ranked) {
                double redundancy = 0;
                boolean duplicate = false;
                for (Ranked chosen : accepted) {
                    double shared = overlap(candidate.candidate().span(), chosen.candidate().span());
                    double similarity = cosine(candidate.embedding(), chosen.embedding());
                    if (shared > 0.15 || similarity > 0.94 || jaccard(candidate.terms(), chosen.terms()) >= 0.50) {
                        duplicate = true;
                        break;
                    }
                    redundancy = Math.max(redundancy, similarity);
                }
                double score = candidate.candidate().score() - 0.12 * redundancy;
                if (!duplicate && score > bestScore) {
                    best = candidate;
                    bestScore = score;
                }
            }
            if (best == null) break;
            accepted.add(best);
            selected.add(best.candidate().span());
        }
        return selected;
    }

    static List<Sentence> sentences(List<OfflineSpeech.Word> words) {
        List<Sentence> result = new ArrayList<>();
        StringBuilder sentence = new StringBuilder();
        long start = 0, end = 0;
        int count = 0;
        double certainty = 0;
        for (OfflineSpeech.Word word : words) {
            if (count > 0 && word.startMs() - end > 650) {
                result.add(new Sentence(start, end, sentence.toString(), count, certainty / count, true));
                sentence.setLength(0);
                count = 0;
                certainty = 0;
            }
            if (count == 0) start = word.startMs();
            if (count > 0) sentence.append(' ');
            sentence.append(word.text());
            count++;
            certainty += word.confidence();
            end = word.endMs();
            if (word.text().matches(".*[.!?…][\"”’)]?$")) {
                result.add(new Sentence(start, end, sentence.toString(), count, certainty / count, true));
                sentence.setLength(0);
                count = 0;
                certainty = 0;
            }
        }
        if (count > 0) result.add(new Sentence(start, end, sentence.toString(), count, certainty / count, false));
        return result;
    }

    private static double overlap(Span first, Span second) {
        long intersection = Math.min(first.endMs(), second.endMs()) - Math.max(first.startMs(), second.startMs());
        return Math.max(0, intersection) / (double)Math.min(first.endMs() - first.startMs(),
                second.endMs() - second.startMs());
    }

    private static double cosine(float[] left, float[] right) {
        double sum = 0;
        for (int i = 0; i < left.length; i++) sum += left[i] * right[i];
        return sum;
    }

    private static Set<String> terms(String text) {
        Set<String> terms = new HashSet<>();
        for (String term : text.toLowerCase(Locale.forLanguageTag("tr")).split("[^\\p{L}\\p{N}]+")) {
            if (term.length() > 2) terms.add(term);
        }
        return terms;
    }

    private static double jaccard(Set<String> first, Set<String> second) {
        int intersection = 0;
        for (String term : first) if (second.contains(term)) intersection++;
        return intersection / (double)Math.max(1, first.size() + second.size() - intersection);
    }
}
