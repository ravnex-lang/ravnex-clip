package com.ravnex.clip;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

final class ClipProject {
    static final long MAX_DURATION_MS = 90 * 60_000L;
    static final long MAX_CLIP_MS = 600_000L;

    record TimedWord(String text, long startMs, long endMs) {}
    record Caption(long startMs, long endMs, List<TimedWord> words) {
        String text() {
            StringBuilder text = new StringBuilder();
            for (TimedWord word : words) {
                if (text.length() > 0) text.append(' ');
                text.append(word.text());
            }
            return text.toString();
        }

        Caption within(long from, long to) {
            List<TimedWord> kept = new ArrayList<>();
            for (TimedWord word : words) {
                long start = Math.max(from, word.startMs());
                long end = Math.min(to, word.endMs());
                if (end > start) kept.add(new TimedWord(word.text(), start, end));
            }
            if (kept.isEmpty()) return null;
            return new Caption(kept.get(0).startMs(), kept.get(kept.size() - 1).endMs(), kept);
        }

        Caption edit(String replacement) {
            if (replacement.equals(text())) return this;
            String[] values = replacement.trim().split("\\s+");
            List<TimedWord> edited = new ArrayList<>();
            if (!replacement.trim().isEmpty()) {
                for (int i = 0; i < values.length; i++) {
                    long from = values.length == words.size() ? words.get(i).startMs()
                            : startMs + (endMs - startMs) * i / values.length;
                    long to = values.length == words.size() ? words.get(i).endMs()
                            : startMs + (endMs - startMs) * (i + 1) / values.length;
                    edited.add(new TimedWord(values[i], from, to));
                }
            }
            return new Caption(startMs, endMs, edited);
        }
    }

    record Style(int size, int position, boolean box, int font, boolean highlight) {}
    static final Style DEFAULT_STYLE = new Style(100, 0, true, 0, true);

    static final class Clip {
        final String id;
        String title;
        long startMs;
        long endMs;
        float manualX = -1;
        Style style = DEFAULT_STYLE;
        List<Caption> captions;
        List<SpeakerTrack.Point> track = new ArrayList<>();
        boolean ready;
        boolean pendingGeneration;

        Clip(String id, String title, long startMs, long endMs, List<Caption> captions) {
            this.id = id;
            this.title = title;
            this.startMs = startMs;
            this.endMs = endMs;
            this.captions = captions;
        }
    }

    final Uri input;
    final String name;
    final String id;
    final SourceVideo source;
    final List<Clip> clips = new ArrayList<>();
    List<OfflineSpeech.Word> words = new ArrayList<>();
    SourceVideo.Profile profile;
    int generation;

    ClipProject(Uri input, String name, SourceVideo source) {
        this(UUID.randomUUID().toString(), input, name, source);
    }
    private ClipProject(String id, Uri input, String name, SourceVideo source) {
        this.input = input;
        this.name = name;
        this.source = source;
        this.id = id;
    }

    File directory(Context context) { return new File(context.getFilesDir(), "project-" + id); }

    File output(Context context, Clip clip) { return new File(directory(context), clip.id + ".mp4"); }

    List<Clip> pendingClips(long maxDurationMs, int limit) {
        List<Clip> pending = new ArrayList<>();
        for (Clip clip : clips) {
            if (pending.size() >= limit) break;
            if (clip.pendingGeneration && !clip.ready && clip.endMs - clip.startMs <= maxDurationMs) {
                pending.add(clip);
            }
        }
        return pending;
    }

    static List<Caption> captions(List<OfflineSpeech.Word> words, long startMs, long endMs) {
        List<Caption> captions = new ArrayList<>();
        if (endMs <= startMs) return captions;
        List<TimedWord> group = new ArrayList<>();
        int length = 0;
        for (OfflineSpeech.Word word : words) {
            if (word.endMs() <= startMs || word.startMs() >= endMs) continue;
            TimedWord next = new TimedWord(word.text(), Math.max(startMs, word.startMs()), Math.min(endMs, word.endMs()));
            if (!group.isEmpty() && (length + next.text().length() > 36 || group.size() >= 6
                    || next.startMs() - group.get(group.size() - 1).endMs() > 350
                    || next.endMs() - group.get(0).startMs() > 2400)) {
                addCaption(captions, group);
                group = new ArrayList<>();
                length = 0;
            }
            group.add(next);
            length += next.text().length() + 1;
        }
        if (!group.isEmpty()) addCaption(captions, group);
        return captions;
    }

    private static void addCaption(List<Caption> target, List<TimedWord> words) {
        target.add(new Caption(words.get(0).startMs(), words.get(words.size() - 1).endMs(), words));
    }

    void save(Context context) throws Exception {
        File dir = directory(context);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IllegalStateException("Proje klasörü oluşturulamadı.");
        JSONObject data = new JSONObject();
        data.put("version", 1).put("id", id).put("source", input.toString()).put("name", name)
                .put("width", source.width()).put("height", source.height()).put("duration", source.durationMs())
                .put("fps", source.fps()).put("audio", source.audio()).put("sourceBytes", source.sizeBytes())
                .put("generation", generation);
        if (profile != null) data.put("profile", new JSONArray().put(profile.height()).put(profile.fps()));
        JSONArray transcription = new JSONArray();
        for (OfflineSpeech.Word word : words) {
            transcription.put(new JSONArray().put(word.text()).put(word.startMs()).put(word.endMs()).put(word.confidence()));
        }
        data.put("words", transcription);
        JSONArray entries = new JSONArray();
        for (Clip clip : clips) {
            JSONArray captionData = new JSONArray();
            for (Caption cue : clip.captions) {
                JSONArray timed = new JSONArray();
                for (TimedWord word : cue.words()) {
                    timed.put(new JSONArray().put(word.text()).put(word.startMs()).put(word.endMs()));
                }
                captionData.put(new JSONArray().put(cue.startMs()).put(cue.endMs()).put(timed));
            }
            JSONArray track = new JSONArray();
            for (SpeakerTrack.Point point : clip.track) {
                track.put(new JSONArray().put(point.timeMs()).put(point.x()).put(point.y()).put(point.face()));
            }
            entries.put(new JSONObject().put("id", clip.id).put("title", clip.title).put("start", clip.startMs)
                    .put("end", clip.endMs).put("captions", captionData).put("ready", clip.ready)
                    .put("manual", clip.manualX).put("size", clip.style.size()).put("position", clip.style.position())
                    .put("box", clip.style.box()).put("font", clip.style.font()).put("highlight", clip.style.highlight())
                    .put("pendingGeneration", clip.pendingGeneration).put("track", track));
        }
        data.put("clips", entries);
        write(new AtomicFile(new File(dir, "project.json")), data.toString());
        write(new AtomicFile(new File(context.getFilesDir(), "current-project")), id);
    }

    static ClipProject restore(Context context) throws Exception {
        AtomicFile current = new AtomicFile(new File(context.getFilesDir(), "current-project"));
        if (!current.getBaseFile().isFile()) return null;
        String id = UUID.fromString(new String(current.readFully(), StandardCharsets.UTF_8)).toString();
        File path = new File(context.getFilesDir(), "project-" + id + "/project.json");
        JSONObject data = new JSONObject(new String(new AtomicFile(path).readFully(), StandardCharsets.UTF_8));
        if (data.getInt("version") != 1) throw new IllegalStateException("Proje sürümü desteklenmiyor.");
        SourceVideo info = new SourceVideo(data.getInt("width"), data.getInt("height"), data.getLong("duration"),
                data.getDouble("fps"), data.getBoolean("audio"), data.optLong("sourceBytes", -1));
        ClipProject project = new ClipProject(id, Uri.parse(data.getString("source")), data.getString("name"), info);
        project.generation = data.optInt("generation");
        JSONArray profile = data.optJSONArray("profile");
        if (profile != null) project.profile = new SourceVideo.Profile(profile.getInt(0), profile.getInt(1));
        JSONArray words = data.getJSONArray("words");
        for (int i = 0; i < words.length(); i++) {
            JSONArray item = words.getJSONArray(i);
            project.words.add(new OfflineSpeech.Word(item.getLong(1), item.getLong(2),
                    item.getString(0), (float)item.getDouble(3)));
        }
        JSONArray clips = data.getJSONArray("clips");
        for (int i = 0; i < clips.length(); i++) {
            JSONObject item = clips.getJSONObject(i);
            List<Caption> captions = new ArrayList<>();
            JSONArray cues = item.getJSONArray("captions");
            for (int j = 0; j < cues.length(); j++) {
                JSONArray cue = cues.getJSONArray(j);
                JSONArray pieces = cue.getJSONArray(2);
                List<TimedWord> timed = new ArrayList<>();
                for (int k = 0; k < pieces.length(); k++) {
                    JSONArray word = pieces.getJSONArray(k);
                    timed.add(new TimedWord(word.getString(0), word.getLong(1), word.getLong(2)));
                }
                captions.add(new Caption(cue.getLong(0), cue.getLong(1), timed));
            }
            Clip clip = new Clip(UUID.fromString(item.getString("id")).toString(), item.getString("title"),
                    item.getLong("start"), item.getLong("end"), captions);
            clip.style = new Style(item.getInt("size"), item.getInt("position"), item.getBoolean("box"),
                    item.optInt("font", DEFAULT_STYLE.font()), item.optBoolean("highlight", DEFAULT_STYLE.highlight()));
            clip.manualX = (float)item.optDouble("manual", -1);
            JSONArray points = item.getJSONArray("track");
            for (int j = 0; j < points.length(); j++) {
                JSONArray p = points.getJSONArray(j);
                clip.track.add(new SpeakerTrack.Point(p.getLong(0), (float)p.getDouble(1), (float)p.getDouble(2),
                        p.getBoolean(3)));
            }
            boolean hasOutput = project.output(context, clip).isFile();
            clip.ready = item.getBoolean("ready") && hasOutput;
            clip.pendingGeneration = !clip.ready && item.optBoolean("pendingGeneration", !hasOutput);
            project.clips.add(clip);
        }
        return project;
    }

    private static void write(AtomicFile file, String text) throws Exception {
        FileOutputStream stream = file.startWrite();
        try {
            stream.write(text.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(stream);
        } catch (Exception error) {
            file.failWrite(stream);
            throw error;
        }
    }
}
