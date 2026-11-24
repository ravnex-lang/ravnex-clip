package com.ravnex.clip;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.IBinder;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ClipService extends Service {
    static final String UPDATE = "com.ravnex.clip.PROCESS_UPDATE";
    private static final String CHANNEL = "ravnex-processing";
    private static final int NOTIFICATION = 801;
    static volatile boolean busy;
    static volatile String message = "";
    private final AtomicBoolean cancel = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private String lastProgress = "";
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null) {
            stopSelf(id);
            return START_NOT_STICKY;
        }
        if ("cancel".equals(intent.getAction())) {
            cancel.set(true);
            if (!busy) stopSelf(id);
            return START_NOT_STICKY;
        }
        if (busy) return START_NOT_STICKY;
        busy = true;
        cancel.set(false);
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
                CHANNEL, "Klip üretimi", NotificationManager.IMPORTANCE_LOW));
        startForeground(NOTIFICATION, notification("İşlem hazırlanıyor…"));
        worker.execute(() -> run(intent));
        return START_NOT_STICKY;
    }

    private void run(Intent intent) {
        try {
            switch (String.valueOf(intent.getAction())) {
                case "gallery", "url" -> importVideo(intent);
                case "generate" -> generate(intent);
                case "render" -> render(intent);
                default -> throw new IOException("İşlem tanınmıyor.");
            }
        } catch (CancellationException exception) {
            publish("İşlem iptal edildi.");
        } catch (OutOfMemoryError error) {
            Log.e("RavnexClip", "Analysis exceeds device memory", error);
            publish("İşlem hatası. Bu video için telefon belleği yetersiz.");
        } catch (Exception | LinkageError exception) {
            Log.e("RavnexClip", "Processing failed", exception);
            publish("İşlem hatası. " + (exception.getMessage() == null
                    ? exception.getClass().getSimpleName() : exception.getMessage()));
        } finally {
            main.post(() -> {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                busy = false;
                sendBroadcast(new Intent(UPDATE).setPackage(getPackageName()));
            });
        }
    }

    private void importVideo(Intent intent) throws Exception {
        File cached = null;
        Uri uri = intent.getData();
        try {
            if ("url".equals(intent.getAction())) {
                publish("HTTPS video indiriliyor…");
                cached = VideoImport.download(this, intent.getStringExtra("link"), cancel,
                        n -> publish("Video indiriliyor · " + n / (1024 * 1024) + " MB"));
                uri = Uri.fromFile(cached);
            } else if (!intent.getBooleanExtra("persisted", false)) {
                if (uri == null) throw new IOException("Galeri dosyası seçilmedi.");
                cached = VideoImport.cache(this, uri, cancel,
                        n -> publish("Video kopyalanıyor · " + n / (1024 * 1024) + " MB"));
                uri = Uri.fromFile(cached);
            }
            requireActive();
            publish("Kaynak video okunuyor…");
            SourceVideo properties = SourceVideo.read(this, uri);
            String title = intent.getStringExtra("name");
            new ClipProject(uri, title == null ? "Bağlantı videosu" : title, properties).save(this);
            cached = null;
            publish("Kaynak video hazır.");
        } finally {
            if (cached != null) cached.delete();
        }
    }

    private void generate(Intent intent) throws Exception {
        ClipProject project = project();
        String analysisBlock = project.source.analysisBlock();
        if (analysisBlock != null) throw new IOException(analysisBlock);
        SourceVideo.Profile profile = profile(project, intent);
        int wanted = intent.getIntExtra("count", 3);
        long maxDuration = intent.getIntExtra("seconds", 30) * 1000L;
        List<ClipProject.Clip> pending = project.pendingClips(maxDuration, wanted);
        if (!pending.isEmpty()) {
            project.profile = profile;
            publish("Yarım kalan klipler yeniden üretiliyor…");
            export(project, pending, pending.size());
            return;
        }
        if (project.words.isEmpty()) {
            publish("Türkçe konuşma modeli hazırlanıyor…");
            project.words = OfflineSpeech.recognize(this, project.input, cancel,
                    us -> publish("Konuşma tanıma · %" + Math.min(99, us / 10 / project.source.durationMs())));
            if (project.words.isEmpty()) throw new IOException("Anlaşılır Türkçe konuşma bulunamadı.");
            project.save(this);
        }
        publish("Konuşma içeriğine göre farklı klipler seçiliyor…");
        List<HighlightSelector.Span> spans;
        List<HighlightSelector.Span> before = new ArrayList<>();
        for (ClipProject.Clip clip : project.clips) {
            before.add(new HighlightSelector.Span(clip.startMs, clip.endMs, clip.title));
        }
        try (SemanticModel model = new SemanticModel(this, cancel)) {
            spans = HighlightSelector.select(project.words, project.source.durationMs(),
                    maxDuration, wanted, before, cancel, model::embed);
        }
        if (spans.isEmpty()) throw new IOException("Bu süre sınırında tamamlanmış konuşma bölümü bulunamadı.");
        project.profile = profile;
        project.generation++;
        ArrayList<ClipProject.Clip> newClips = new ArrayList<>();
        for (HighlightSelector.Span span : spans) {
            ClipProject.Clip clip = new ClipProject.Clip(UUID.randomUUID().toString(), span.title(),
                    span.startMs(), span.endMs(), ClipProject.captions(project.words, span.startMs(), span.endMs()));
            clip.pendingGeneration = true;
            newClips.add(clip);
        }
        project.clips.addAll(newClips);
        project.save(this);
        export(project, newClips, wanted);
    }

    private void render(Intent intent) throws Exception {
        ClipProject project = project();
        project.profile = profile(project, intent);
        String id = intent.getStringExtra("clip");
        for (ClipProject.Clip clip : project.clips) {
            if (clip.id.equals(id)) {
                export(project, java.util.Collections.singletonList(clip), 1);
                return;
            }
        }
        throw new IOException("Klip bulunamadı.");
    }

    private SourceVideo.Profile profile(ClipProject project, Intent intent) throws IOException {
        SourceVideo.Profile profile = new SourceVideo.Profile(intent.getIntExtra("height", 1920),
                intent.getIntExtra("fps", 30));
        String reason = project.source.unsupported(profile);
        if (reason != null) throw new IOException(reason);
        return profile;
    }

    private ClipProject project() throws Exception {
        ClipProject project = ClipProject.restore(this);
        if (project == null) throw new IOException("Önce kaynak video içe aktarın.");
        return project;
    }

    private void export(ClipProject project, List<ClipProject.Clip> clips, int wanted) throws Exception {
        try (SpeakerTrack tracker = new SpeakerTrack(this)) {
            int number = 0;
            for (ClipProject.Clip clip : clips) {
                requireActive();
                String label = "Klip " + (++number) + "/" + clips.size() + " · ";
                if (clip.track.isEmpty()) {
                    publish(label + "Konuşmacı takip ediliyor…");
                    clip.track = tracker.track(this, project.input, clip.startMs, clip.endMs,
                            project.source, project.words, cancel);
                    project.save(this);
                }
                publish(label + "MP4 üretiliyor…");
                LocalClipExporter.render(this, project, clip, cancel,
                        percent -> publish(label + "MP4 üretiliyor · %" + percent));
                clip.ready = true;
                clip.pendingGeneration = false;
                project.save(this);
            }
        }
        publish(clips.size() + " MP4 hazır." + (clips.size() < wanted ? " Başka uygun, farklı klip bulunamadı." : ""));
    }

    private void requireActive() {
        if (cancel.get()) throw new CancellationException();
    }

    private void publish(String text) {
        message = text;
        if (text.equals(lastProgress)) return;
        lastProgress = text;
        getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(text));
        sendBroadcast(new Intent(UPDATE).setPackage(getPackageName()));
    }

    private Notification notification(String text) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, StudioActivity.class), flags);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, ClipService.class).setAction("cancel"), flags);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("RAVNEX CLIP").setContentText(text).setContentIntent(open)
                .setOnlyAlertOnce(true).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "İptal", stop).build()).build();
    }

    @Override public void onDestroy() {
        cancel.set(true);
        worker.shutdown();
        super.onDestroy();
    }
}
