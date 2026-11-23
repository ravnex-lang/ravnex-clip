package com.ravnex.clip;

import android.app.Activity;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.effect.Presentation;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.Transformer;
import com.google.common.collect.ImmutableList;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Offline MP4 crop/trim/export using Android codecs; not an AI or speech-recognition engine. */
public final class LocalClipExporter {
    public interface Callback {
        void progress(String value);
        void completed(List<File> videos);
        void failed(String message);
    }

    private final Activity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Transformer running;
    private boolean cancelled;
    private final ArrayList<File> finished = new ArrayList<>();
    private long totalMs;
    private int targetMs, count, outHeight, index;
    private Uri input;
    private Callback callback;

    public LocalClipExporter(Activity activity) { this.activity = activity; }

    public void start(Uri video, int seconds, int requestedCount, String quality, Callback cb) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post(() -> start(video, seconds, requestedCount, quality, cb));
            return;
        }
        if (running != null) { cb.failed("Yerel üretim zaten devam ediyor"); return; }
        input = video;
        callback = cb;
        cancelled = false;
        finished.clear();
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(activity, input);
            String duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (duration == null) throw new IllegalArgumentException("Video süresi okunamadı");
            totalMs = Long.parseLong(duration);
            if (totalMs < 1000) throw new IllegalArgumentException("Kaynak video çok kısa");
        } catch (Exception e) { cb.failed("Video açılamadı: " + e.getMessage()); return; }
        finally { try { retriever.release(); } catch (Exception ignored) {} }
        targetMs = Math.max(1000, seconds * 1000);
        count = Math.max(1, Math.min(requestedCount, (int)Math.max(1, totalMs / targetMs)));
        outHeight = "4K".equals(quality) ? 3840 : "2K".equals(quality) ? 2560 : 1920;
        index = 0;
        File dir = new File(activity.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "RAVNEX_CLIP");
        if (!dir.exists() && !dir.mkdirs()) { cb.failed("Video klasörü oluşturulamadı"); return; }
        cb.progress("Telefonda " + count + " klip hazırlanıyor (AI/altyazı olmadan)");
        next(dir);
    }

    private void next(File dir) {
        if (cancelled) return;
        if (index >= count) {
            List<File> finalFiles = new ArrayList<>(finished);
            running = null;
            callback.completed(finalFiles);
            return;
        }
        long clipMs = Math.min(totalMs, targetMs);
        long startMs = count == 1 ? 0 : Math.round((double)index * (totalMs-clipMs) / (count-1));
        long endMs = Math.min(totalMs, startMs + clipMs);
        File output = new File(dir, "ravnex-local-" + System.currentTimeMillis() + "-" + (index+1) + ".mp4");
        callback.progress("Klip " + (index+1) + "/" + count + " işleniyor...");
        try {
            MediaItem item = new MediaItem.Builder()
                .setUri(input)
                .setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(startMs)
                    .setEndPositionMs(endMs)
                    .build())
                .build();
            // Center crop at 9:16. Face-following and burned captions require the private backend.
            Effects effects = new Effects(
                Collections.emptyList(),
                ImmutableList.of(
                    Presentation.createForAspectRatio(9f / 16f, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP),
                    Presentation.createForHeight(outHeight)));
            EditedMediaItem edited = new EditedMediaItem.Builder(item).setEffects(effects).build();
            Transformer.Listener listener = new Transformer.Listener() {
                @Override public void onCompleted(Composition composition, ExportResult result) {
                    running = null;
                    if (!output.exists() || output.length() < 1000) {
                        callback.failed("Klip üretildi fakat MP4 dosyası doğrulanamadı"); return;
                    }
                    finished.add(output);
                    index++;
                    handler.post(() -> next(dir));
                }
                @Override public void onError(Composition composition, ExportResult result, ExportException exception) {
                    running = null;
                    output.delete();
                    callback.failed("Android kodlayıcısı: " + exception.getMessage() + " (Daha düşük çözünürlük deneyin)");
                }
            };
            running = new Transformer.Builder(activity)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(listener)
                .build();
            running.start(edited, output.getAbsolutePath());
        } catch (Exception e) {
            running = null;
            output.delete();
            callback.failed("Yerel üretim başarısız: " + e.getMessage());
        }
    }

    public void cancel() {
        handler.post(() -> {
            cancelled = true;
            if (running != null) { running.cancel(); running = null; }
            if (callback != null) callback.progress("Yerel üretim durduruldu");
        });
    }
}