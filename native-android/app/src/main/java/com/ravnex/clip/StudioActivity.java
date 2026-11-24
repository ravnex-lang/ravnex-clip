package com.ravnex.clip;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.media3.common.MediaItem;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.PlayerView;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class StudioActivity extends Activity {
    private static final int PICK = 10, SAVE = 11;
    private static final int BG = 0xff10151e, PANEL = 0xff1b2330, TEXT = 0xffedf0f5, ACCENT = 0xff97eaca;
    private static final int[] HEIGHTS = {1920, 2560, 3840, 0};
    private static final int[] FPS = {24, 30, 45, 60, 90, 120};
    private static final int[] LENGTHS = {10, 15, 30, 45, 60, 90, 120, 180, 240, 300, 600};
    private static final int[] COUNTS = {1, 2, 3, 4, 5, 6, 8, 10, 12};
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<View> inputs = new ArrayList<>();
    private ClipProject project;
    private LinearLayout clips;
    private TextView status, sourceInfo, availability;
    private Spinner quality, fps, length, count;
    private Button generate, cancel;
    private File pending;
    private EditText url;
    private boolean starting;
    private AlertDialog player;
    private final BroadcastReceiver updates = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            starting = false;
            status.setText(ClipService.message);
            if (!ClipService.busy) reload(false);
            updateControls();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null && state.getString("pending") != null) pending = new File(state.getString("pending"));
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            }
            return insets;
        });
        LinearLayout root = layout();
        root.setPadding(dp(20), dp(18), dp(20), dp(22));
        scroll.addView(root);
        root.addView(label("RAVNEX CLIP", 30, ACCENT, true));
        LinearLayout source = section(root, "Kaynak video");
        inputs.add(button(source, "Galeriden video seç", true, () -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*")
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(intent, PICK);
        }));
        url = field("Doğrudan HTTPS MP4 bağlantısı", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        source.addView(url);
        inputs.add(url);
        inputs.add(button(source, "Bağlantıyı içe aktar", false, () -> {
            String link = url.getText().toString().trim();
            if (link.isEmpty()) { status.setText("Bir HTTPS MP4 bağlantısı girin."); return; }
            process("url", intent -> intent.putExtra("link", link));
        }));
        sourceInfo = label("Video seçilmedi", 14, TEXT, false);
        source.addView(sourceInfo);
        inputs.add(button(source, "Kaynağı önizle", false, () -> {
            if (project != null) play(project.input, project.name);
            else status.setText("Önce kaynak video seçin.");
        }));

        LinearLayout options = section(root, "Klip ayarları");
        quality = option(options, "Çözünürlük", new String[] {"1080p · 1080×1920", "2K · 1440×2560", "4K · 2160×3840", "Kaynak boyutu"}, 0);
        fps = option(options, "Kare hızı", numbers(FPS), 1);
        length = option(options, "En uzun klip (saniye)", numbers(LENGTHS), 2);
        count = option(options, "En fazla klip", numbers(COUNTS), 2);
        inputs.add(quality);
        inputs.add(fps);
        inputs.add(length);
        inputs.add(count);
        availability = label("", 14, ACCENT, false);
        options.addView(availability);
        AdapterView.OnItemSelectedListener change = new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) { updateControls(); }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        };
        quality.setOnItemSelectedListener(change);
        fps.setOnItemSelectedListener(change);

        generate = button(options, "Telefonda otomatik klip üret", true, () -> process("generate", intent -> {
            addProfile(intent);
            intent.putExtra("seconds", LENGTHS[length.getSelectedItemPosition()]);
            intent.putExtra("count", COUNTS[count.getSelectedItemPosition()]);
        }));
        status = label("Galeriden bir video seçin veya bağlantı girin.", 15, TEXT, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        options.addView(status);
        cancel = button(options, "İptal et", false,
                () -> startService(new Intent(this, ClipService.class).setAction("cancel")));
        clips = section(root, "Klipler");
        button(root, "İsteğe bağlı özel sunucu", false,
                () -> startActivity(new Intent(this, MainActivity.class)));
        setContentView(scroll);
        ContextCompat.registerReceiver(this, updates, new IntentFilter(ClipService.UPDATE),
                ContextCompat.RECEIVER_NOT_EXPORTED);
        reload(true);
        if (!ClipService.message.isEmpty()) status.setText(ClipService.message);
        updateControls();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (pending != null) state.putString("pending", pending.getPath());
    }

    private void reload(boolean settings) {
        try {
            ClipProject newProject = ClipProject.restore(this);
            boolean changed = project == null || (newProject != null && !newProject.id.equals(project.id));
            project = newProject;
            if (project == null) return;
            SourceVideo data = project.source;
            String size = data.sizeBytes() >= 0
                    ? android.text.format.Formatter.formatFileSize(this, data.sizeBytes())
                    : "Boyut bilinmiyor";
            sourceInfo.setText(String.format(Locale.forLanguageTag("tr"),
                    "%s\n%d×%d · %.1f FPS · %.1f sn\n%s · %s", project.name, data.width(), data.height(),
                    data.fps(), data.durationMs() / 1000d, size, data.audio() ? "Ses var" : "Ses izi yok"));
            if (settings && project.profile != null) {
                quality.setSelection(HEIGHTS.length - 1);
                set(quality, HEIGHTS, project.profile.height());
                set(fps, FPS, project.profile.fps());
            } else if (changed) {
                if (data.fps() < 29.5) fps.setSelection(0);
                quality.setSelection(data.portraitHeight() < 1920 ? HEIGHTS.length - 1 : 0);
            }
            renderList();
        } catch (Exception error) {
            status.setText("Son proje açılamadı. " + error.getMessage());
        }
    }

    private void updateControls() {
        if (generate == null) return;
        boolean busy = starting || ClipService.busy;
        for (View input : inputs) input.setEnabled(!busy);
        String reason = "Bir kaynak video seçin.";
        if (project != null) {
            reason = project.source.analysisBlock();
            if (reason == null) reason = project.source.unsupported(profile());
        }
        availability.setText(reason == null ? profile().label() + " · Kaynak ve kodlayıcı ön kontrolü uygun." : reason);
        generate.setEnabled(!busy && reason == null);
        cancel.setVisibility(busy ? View.VISIBLE : View.GONE);
        clips.setAlpha(busy ? 0.55f : 1f);
    }

    private interface Configure { void apply(Intent intent); }
    private void process(String action, Configure configure) {
        if (starting || ClipService.busy) return;
        Intent intent = new Intent(this, ClipService.class).setAction(action);
        configure.apply(intent);
        try {
            starting = true;
            ClipService.message = "";
            status.setText("İşlem başlatılıyor…");
            updateControls();
            startForegroundService(intent);
        } catch (RuntimeException error) {
            starting = false;
            status.setText("İşlem başlatılamadı. " + error.getMessage());
            updateControls();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (request == PICK) {
            boolean persisted = false;
            try {
                getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                persisted = true;
            } catch (SecurityException ignored) {}
            boolean canReopen = persisted;
            String name = displayName(uri);
            process("gallery", intent -> intent.setData(uri).setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra("name", name).putExtra("persisted", canReopen));
        } else if (request == SAVE && pending != null) {
            File input = pending;
            pending = null;
            background(() -> {
                write(input, uri);
                report("Dosya kaydedildi.");
            });
        }
    }

    private String displayName(Uri uri) {
        try (var rows = getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (rows != null && rows.moveToFirst() && rows.getString(0) != null) return rows.getString(0);
        } catch (Exception ignored) {}
        return "Galeri videosu";
    }

    private void renderList() {
        while (clips.getChildCount() > 1) clips.removeViewAt(1);
        List<File> ready = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (project.clips.isEmpty()) clips.addView(label("Henüz klip yok.", 14, TEXT, false));
        for (ClipProject.Clip clip : project.clips) {
            File output = project.output(this, clip);
            clips.addView(label(clip.title, 17, TEXT, true));
            clips.addView(label(String.format(Locale.forLanguageTag("tr"), "%.1f–%.1f sn · %s",
                    clip.startMs / 1000d, clip.endMs / 1000d, clip.ready ? "MP4 hazır" : "Dışa aktarma gerekli"),
                    13, TEXT, false));
            if (clip.ready) {
                ready.add(output);
                names.add(filename(clip));
                button(clips, "MP4 önizle", false, () -> idle(() -> play(Uri.fromFile(output), clip.title)));
                button(clips, "Galeriye kaydet", false, () -> idle(() -> toGallery(output, filename(clip))));
                button(clips, "MP4 indir", false, () -> idle(() -> downloadMp4(output, filename(clip))));
                button(clips, "Paylaş", false, () -> idle(() -> share(output, filename(clip))));
            }
            button(clips, "Klibi düzenle", false, () -> idle(() -> edit(clip)));
            button(clips, "Altyazıyı düzenle", false, () -> idle(() -> captions(clip)));
            button(clips, "Yeniden dışa aktar", !clip.ready,
                    () -> idle(() -> process("render", intent -> {
                        addProfile(intent);
                        intent.putExtra("clip", clip.id);
                    })));
            button(clips, "Klibi sil", false, () -> idle(() -> new AlertDialog.Builder(this)
                    .setMessage("Bu klip projeden silinsin mi?").setNegativeButton("Vazgeç", null)
                    .setPositiveButton("Sil", (dialog, which) -> {
                        project.clips.remove(clip);
                        if (save()) output.delete();
                        else reload(false);
                    }).show()));
        }
        if (!ready.isEmpty()) button(clips, "Hazır klipleri ZIP indir", true, () -> idle(() -> zip(ready, names)));
    }

    private void edit(ClipProject.Clip clip) {
        LinearLayout form = layout();
        form.setPadding(dp(18), dp(8), dp(18), dp(8));
        EditText title = entered(form, "Klip adı", clip.title, InputType.TYPE_CLASS_TEXT);
        int number = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL;
        EditText start = entered(form, "Başlangıç (sn)", Double.toString(clip.startMs / 1000d), number);
        EditText end = entered(form, "Bitiş (sn)", Double.toString(clip.endMs / 1000d), number);
        EditText focus = entered(form, "Yatay kadraj (0 sol, 100 sağ, boş otomatik)",
                clip.manualX < 0 ? "" : Integer.toString(Math.round(clip.manualX * 100)), number);
        EditText size = entered(form, "Altyazı boyutu (%)", Integer.toString(clip.style.size()), number);
        Spinner placement = option(form, "Altyazı konumu", new String[] {"Alt", "Orta", "Üst"}, clip.style.position());
        Switch backdrop = new Switch(this);
        backdrop.setText("Altyazı arka planı");
        backdrop.setChecked(clip.style.box());
        form.addView(backdrop);
        Spinner font = option(form, "Altyazı yazı stili", new String[] {"Modern", "Sade", "Kompakt"}, clip.style.font());
        Switch highlight = new Switch(this);
        highlight.setText("Okunan kelimeyi vurgula");
        highlight.setChecked(clip.style.highlight());
        form.addView(highlight);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Klip düzenleme").setView(scroll)
                .setNegativeButton("Vazgeç", null).setPositiveButton("Kaydet", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                long from = Math.round(decimal(start) * 1000);
                long to = Math.round(decimal(end) * 1000);
                float x = focus.getText().toString().trim().isEmpty() ? -1 : (float)(decimal(focus) / 100);
                int textSize = (int)decimal(size);
                String name = title.getText().toString().trim();
                if (from < 0 || to > project.source.durationMs() || to - from < HighlightSelector.MIN_MS
                        || to - from > ClipProject.MAX_CLIP_MS) {
                    end.setError("Kaynak içinde 10–600 sn arası bir aralık seçin.");
                    return;
                }
                if (x > 1 || (x < 0 && x != -1)) { focus.setError("0–100 girin veya boş bırakın."); return; }
                if (textSize < 65 || textSize > 150) { size.setError("%65–150 arası girin."); return; }
                if (name.isEmpty()) { title.setError("Bir klip adı girin."); return; }
                boolean rangeChanged = from != clip.startMs || to != clip.endMs;
                ClipProject.Style style = new ClipProject.Style(textSize, placement.getSelectedItemPosition(),
                        backdrop.isChecked(), font.getSelectedItemPosition(), highlight.isChecked());
                if (rangeChanged) {
                    List<ClipProject.Caption> combined = new ArrayList<>();
                    combined.addAll(ClipProject.captions(project.words, from, Math.min(to, clip.startMs)));
                    for (ClipProject.Caption cue : clip.captions) {
                        ClipProject.Caption cropped = cue.within(from, to);
                        if (cropped != null) combined.add(cropped);
                    }
                    combined.addAll(ClipProject.captions(project.words, Math.max(from, clip.endMs), to));
                    clip.captions = combined;
                    clip.track.clear();
                }
                if (rangeChanged || x != clip.manualX || !style.equals(clip.style)) clip.ready = false;
                clip.title = name;
                clip.startMs = from;
                clip.endMs = to;
                clip.manualX = x;
                clip.style = style;
                if (save()) dialog.dismiss();
            } catch (NumberFormatException error) {
                end.setError("Süreleri ve ölçüleri sayı olarak girin.");
            }
        }));
        dialog.show();
    }

    private void captions(ClipProject.Clip clip) {
        if (clip.captions.isEmpty()) { status.setText("Bu klipte düzenlenecek altyazı yok."); return; }
        String[] cues = new String[clip.captions.size()];
        for (int i = 0; i < cues.length; i++) {
            var cue = clip.captions.get(i);
            cues[i] = String.format(Locale.forLanguageTag("tr"), "%.2f sn · %s",
                    (Math.max(clip.startMs, cue.startMs()) - clip.startMs) / 1000d, cue.text());
        }
        new AlertDialog.Builder(this).setTitle("Altyazı satırı seçin").setItems(cues, (dialog, i) -> {
            ClipProject.Caption original = clip.captions.get(i);
            EditText input = field("Altyazı", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            input.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(100)});
            input.setText(original.text());
            new AlertDialog.Builder(this).setTitle("Altyazıyı düzelt").setView(input).setNegativeButton("Vazgeç", null)
                    .setPositiveButton("Kaydet", (edit, which) -> {
                        if (!original.text().equals(input.getText().toString())) {
                            clip.captions.set(i, original.edit(input.getText().toString()));
                            clip.ready = false;
                            save();
                        }
                    }).show();
        }).setNegativeButton("Kapat", null).show();
    }

    private boolean save() {
        try {
            project.save(this);
            renderList();
            return true;
        } catch (Exception error) {
            status.setText("Düzenleme kaydedilemedi. " + error.getMessage());
            return false;
        }
    }

    private void play(Uri source, String title) {
        ExoPlayer playback = new ExoPlayer.Builder(this).build();
        PlayerView video = new PlayerView(this);
        video.setPlayer(playback);
        video.setMinimumHeight(dp(340));
        playback.addListener(new androidx.media3.common.Player.Listener() {
            @Override public void onPlayerError(androidx.media3.common.PlaybackException error) {
                status.setText("Video açılamadı. " + error.getErrorCodeName());
                if (player != null) player.dismiss();
            }
        });
        player = new AlertDialog.Builder(this).setTitle(title).setView(video)
                .setNegativeButton("Kapat", null).create();
        player.setOnDismissListener(dialog -> {
            video.setPlayer(null);
            playback.release();
            player = null;
        });
        player.show();
        playback.setMediaItem(MediaItem.fromUri(source));
        playback.prepare();
        playback.play();
    }

    private void toGallery(File file, String name) {
        if (Build.VERSION.SDK_INT < 29) { document(file, name, "video/mp4"); return; }
        background(() -> {
            publishFile(file, name, "video/mp4", MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    Environment.DIRECTORY_MOVIES + "/RAVNEX CLIP");
            report("MP4, Galeri › RAVNEX CLIP klasörüne kaydedildi.");
        });
    }

    private void downloadMp4(File file, String name) {
        if (Build.VERSION.SDK_INT < 29) { document(file, name, "video/mp4"); return; }
        background(() -> {
            publishFile(file, name, "video/mp4", MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    Environment.DIRECTORY_DOWNLOADS);
            report("MP4, İndirilenler klasörüne kaydedildi.");
        });
    }

    private void publishFile(File file, String name, String mime, Uri collection, String folder) throws IOException {
        ContentValues metadata = new ContentValues();
        metadata.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        metadata.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        metadata.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
        metadata.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri target = getContentResolver().insert(collection, metadata);
        if (target == null) throw new IOException("Hedef dosya oluşturulamadı.");
        try {
            write(file, target);
            metadata.clear();
            metadata.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (getContentResolver().update(target, metadata, null, null) != 1) {
                throw new IOException("Dosya kaydı tamamlanamadı.");
            }
        } catch (IOException | RuntimeException failure) {
            getContentResolver().delete(target, null, null);
            throw failure;
        }
    }

    private void document(File file, String name, String mime) {
        pending = file;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType(mime)
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, name);
        startActivityForResult(intent, SAVE);
    }

    private void share(File file, String name) {
        background(() -> {
            File folder = shareFolder();
            File output = new File(folder, name);
            try (FileOutputStream stream = new FileOutputStream(output)) { copy(file, stream); }
            Uri content = FileProvider.getUriForFile(this, getPackageName() + ".files", output);
            runOnUiThread(() -> startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("video/mp4")
                    .putExtra(Intent.EXTRA_STREAM, content).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "MP4 paylaş")));
        });
    }

    private void zip(List<File> inputs, List<String> names) {
        background(() -> {
            report("ZIP hazırlanıyor…");
            File bundle = File.createTempFile("ravnex-", ".zip", shareFolder());
            try (ZipOutputStream output = new ZipOutputStream(new FileOutputStream(bundle))) {
                output.setLevel(0);
                for (int i = 0; i < inputs.size(); i++) {
                    output.putNextEntry(new ZipEntry(names.get(i)));
                    copy(inputs.get(i), output);
                    output.closeEntry();
                }
            } catch (Exception error) {
                bundle.delete();
                throw error;
            }
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    publishFile(bundle, "RAVNEX-CLIP.zip", "application/zip", MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                            Environment.DIRECTORY_DOWNLOADS);
                    report("ZIP, İndirilenler klasörüne kaydedildi.");
                } finally {
                    bundle.delete();
                }
            } else {
                runOnUiThread(() -> { if (!isFinishing()) document(bundle, "RAVNEX-CLIP.zip", "application/zip"); });
            }
        });
    }

    private File shareFolder() throws IOException {
        File path = new File(getCacheDir(), "share");
        if (!path.isDirectory() && !path.mkdirs()) throw new IOException("Paylaşım alanı oluşturulamadı.");
        return path;
    }

    private void write(File file, Uri target) throws IOException {
        try (OutputStream output = getContentResolver().openOutputStream(target, "wt")) {
            if (output == null) throw new IOException("Hedef dosya açılamadı.");
            copy(file, output);
        }
    }

    private static void copy(File file, OutputStream output) throws IOException {
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[131072];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
    }

    private void idle(Runnable action) { if (!starting && !ClipService.busy) action.run(); }
    private interface Work { void run() throws Exception; }
    private void background(Work work) { io.execute(() -> {
        try { work.run(); } catch (Exception error) { report("Dosya işlemi başarısız. " + error.getMessage()); }
    }); }
    private void report(String value) { runOnUiThread(() -> status.setText(value)); }
    private SourceVideo.Profile profile() {
        int height = HEIGHTS[quality.getSelectedItemPosition()];
        if (height == 0 && project != null) height = project.source.portraitHeight();
        return new SourceVideo.Profile(height, FPS[fps.getSelectedItemPosition()]);
    }
    private void addProfile(Intent intent) { intent.putExtra("height", profile().height()).putExtra("fps", profile().fps()); }
    private static double decimal(EditText input) { return Double.parseDouble(input.getText().toString().trim().replace(',', '.')); }
    private static String filename(ClipProject.Clip clip) {
        String title = clip.title.replaceAll("[^\\p{L}\\p{N} _-]", "").trim();
        if (title.length() > 48) title = title.substring(0, 48);
        return (title.isEmpty() ? "RAVNEX" : title) + "-" + clip.id.substring(0, 8) + ".mp4";
    }
    private static void set(Spinner spinner, int[] items, int value) {
        for (int i = 0; i < items.length; i++) if (items[i] == value) spinner.setSelection(i);
    }
    private static String[] numbers(int[] items) {
        String[] labels = new String[items.length];
        for (int i = 0; i < items.length; i++) labels[i] = Integer.toString(items[i]);
        return labels;
    }
    private LinearLayout section(LinearLayout root, String title) {
        LinearLayout panel = layout();
        panel.setPadding(dp(14), dp(10), dp(14), dp(14));
        GradientDrawable background = new GradientDrawable();
        background.setColor(PANEL);
        background.setCornerRadius(dp(14));
        panel.setBackground(background);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(12);
        root.addView(panel, params);
        panel.addView(label(title, 19, TEXT, true));
        return panel;
    }
    private Spinner option(LinearLayout target, String name, String[] values, int selected) {
        target.addView(label(name, 14, TEXT, false));
        Spinner field = new Spinner(this, Spinner.MODE_DROPDOWN);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, values);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        field.setAdapter(adapter);
        field.setSelection(selected);
        field.setContentDescription(name);
        field.setMinimumHeight(dp(48));
        target.addView(field);
        return field;
    }
    private EditText entered(LinearLayout parent, String hint, String value, int type) {
        parent.addView(label(hint, 14, TEXT, false));
        EditText field = field(hint, type);
        field.setText(value);
        parent.addView(field);
        return field;
    }
    private EditText field(String hint, int type) {
        EditText field = new EditText(this);
        field.setSingleLine();
        field.setHint(hint);
        field.setTextColor(TEXT);
        field.setHintTextColor(0xffb1bfca);
        field.setInputType(type);
        return field;
    }
    private Button button(LinearLayout parent, String title, boolean primary, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextColor(primary ? BG : TEXT);
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(primary ? ACCENT : 0xff354254));
        button.setMinHeight(dp(48));
        parent.addView(button, new LinearLayout.LayoutParams(-1, -2));
        button.setOnClickListener(v -> action.run());
        return button;
    }
    private TextView label(String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setPadding(0, dp(4), 0, dp(4));
        if (bold) text.setTypeface(null, Typeface.BOLD);
        return text;
    }
    private LinearLayout layout() { LinearLayout result = new LinearLayout(this); result.setOrientation(1); return result; }
    private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }

    @Override protected void onStop() {
        if (player != null) player.dismiss();
        super.onStop();
    }

    @Override protected void onDestroy() {
        unregisterReceiver(updates);
        io.shutdown();
        super.onDestroy();
    }
}
