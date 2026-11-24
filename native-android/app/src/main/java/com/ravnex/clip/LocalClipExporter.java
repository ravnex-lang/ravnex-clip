package com.ravnex.clip;

import android.app.Activity;
import android.media.MediaMetadataRetriever;
import android.media.metrics.LogSessionId;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.effect.Presentation;
import androidx.media3.transformer.Codec;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.DefaultEncoderFactory;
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
    // Give slow codecs time to initialize before declaring that the muxer has stalled.
    private static final long MUXER_STALL_TIMEOUT_MS = 90_000;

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

    /** Runs one project clip on the Media3 looper, with publication after track validation. */
    static void render(android.content.Context context, ClipProject project, ClipProject.Clip clip,
            java.util.concurrent.atomic.AtomicBoolean cancel, java.util.function.IntConsumer progress) throws Exception {
        SourceVideo.Profile profile = project.profile;
        File output = project.output(context, clip);
        File temporary = new File(output.getParentFile(), clip.id + ".part");
        if (temporary.exists() && !temporary.delete()) throw new java.io.IOException("Geçici dosya temizlenemedi.");
        Handler looper = new Handler(Looper.getMainLooper());
        java.util.concurrent.CountDownLatch finished = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Exception> error = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<Transformer> current = new java.util.concurrent.atomic.AtomicReference<>();
        looper.post(() -> {
            try {
                if (cancel.get()) {
                    finished.countDown();
                    return;
                }
                MediaItem item = new MediaItem.Builder().setUri(project.input)
                        .setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(clip.startMs).setEndPositionMs(clip.endMs).build())
                        .build();
                EditedMediaItem edited = new EditedMediaItem.Builder(item)
                        .setEffects(new Effects(Collections.emptyList(),
                                PortraitEffects.forClip(project.source, profile, clip))).build();
                Transformer transformer = new Transformer.Builder(context)
                        .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                        .setEnsureFileStartsOnVideoFrameEnabled(true)
                        .setMaxDelayBetweenMuxerSamplesMs(MUXER_STALL_TIMEOUT_MS)
                        .setEncoderFactory(profileEncoder(context, profile))
                        .addListener(new Transformer.Listener() {
                            @Override public void onCompleted(Composition composition, ExportResult result) {
                                finished.countDown();
                            }
                            @Override public void onError(Composition composition, ExportResult result,
                                    ExportException failure) {
                                error.set(failure);
                                finished.countDown();
                            }
                        }).build();
                current.set(transformer);
                transformer.start(edited, temporary.getAbsolutePath());
            } catch (Exception failure) {
                error.set(failure);
                finished.countDown();
            }
        });
        try {
            while (!finished.await(1, java.util.concurrent.TimeUnit.SECONDS)) {
                if (cancel.get()) {
                    looper.post(() -> {
                        try { if (current.get() != null) current.get().cancel(); }
                        finally { finished.countDown(); }
                    });
                    finished.await();
                    break;
                }
                looper.post(() -> {
                    Transformer transformer = current.get();
                    if (transformer != null && finished.getCount() != 0) {
                        androidx.media3.transformer.ProgressHolder value = new androidx.media3.transformer.ProgressHolder();
                        if (transformer.getProgress(value) == Transformer.PROGRESS_STATE_AVAILABLE) {
                            progress.accept(value.progress);
                        }
                    }
                });
            }
            if (cancel.get()) throw new java.util.concurrent.CancellationException();
            if (error.get() != null) throw new java.io.IOException(
                    "Kodlayıcı " + profile.label() + " üretimini tamamlayamadı.", error.get());
            validate(context, temporary, profile, clip.endMs - clip.startMs);
            android.system.Os.rename(temporary.getPath(), output.getPath());
        } finally {
            temporary.delete();
        }
    }

    private static Codec.EncoderFactory profileEncoder(android.content.Context context, SourceVideo.Profile profile) {
        DefaultEncoderFactory delegate = new DefaultEncoderFactory.Builder(context).setEnableFallback(false).build();
        return new Codec.EncoderFactory() {
            @Override public Codec createForAudioEncoding(Format format, LogSessionId session) throws ExportException {
                return delegate.createForAudioEncoding(format, session);
            }
            @Override public Codec createForVideoEncoding(Format format, LogSessionId session) throws ExportException {
                return delegate.createForVideoEncoding(format.buildUpon().setFrameRate(profile.fps()).build(), session);
            }
        };
    }

    private static void validate(android.content.Context context, File file, SourceVideo.Profile profile, long duration)
            throws Exception {
        SourceVideo decoded = SourceVideo.read(context, Uri.fromFile(file));
        if (decoded.width() != profile.width() || decoded.height() != profile.height()
                || !decoded.audio() || Math.abs(decoded.durationMs() - duration) > 250) {
            throw new java.io.IOException("MP4 boyutu, ses izi veya süresi beklenen çıktıyla eşleşmiyor.");
        }
        android.media.MediaExtractor media = new android.media.MediaExtractor();
        try {
            media.setDataSource(file.getAbsolutePath());
            int video = -1, audio = -1;
            for (int i = 0; i < media.getTrackCount(); i++) {
                String mime = media.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME);
                if (MimeTypes.VIDEO_H264.equals(mime)) video = i;
                if (MimeTypes.AUDIO_AAC.equals(mime)) audio = i;
            }
            if (video < 0 || audio < 0) throw new java.io.IOException("Çıktı H.264/AAC değil.");
            media.selectTrack(video);
            long first = Long.MAX_VALUE, last = Long.MIN_VALUE;
            int count = 0;
            while (media.getSampleTime() >= 0) {
                long time = media.getSampleTime();
                first = Math.min(first, time);
                last = Math.max(last, time);
                count++;
                media.advance();
            }
            double actual = last > first ? (count - 1) * 1_000_000d / (last - first) : 0;
            if (Math.abs(actual - profile.fps()) > 0.35 || Math.abs(decoded.fps() - profile.fps()) > 0.5) {
                throw new java.io.IOException("MP4 " + profile.fps()
                        + " FPS olarak doğrulanamadı. Kaynağın daha düşük kare hızını seçin.");
            }
        } finally {
            media.release();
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