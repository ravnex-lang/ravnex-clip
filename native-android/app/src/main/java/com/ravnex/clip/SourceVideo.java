package com.ravnex.clip;

import android.content.Context;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;

record SourceVideo(int width, int height, long durationMs, double fps, boolean audio, long sizeBytes) {
    record Profile(int height, int fps) {
        int width() { return height * 9 / 16; }
        String label() { return width() + "×" + height + " · " + fps + " FPS"; }
    }

    static SourceVideo read(Context context, Uri source) throws Exception {
        MediaMetadataRetriever info = new MediaMetadataRetriever();
        MediaExtractor extractor = new MediaExtractor();
        try {
            info.setDataSource(context, source);
            int width = get(info, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            int height = get(info, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            int rotation = get(info, MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            long duration = Long.parseLong(info.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            if (width <= 0 || height <= 0 || duration <= 0) throw new IOException("Video bilgisi okunamadı.");
            if (rotation == 90 || rotation == 270) {
                int previous = width;
                width = height;
                height = previous;
            }
            extractor.setDataSource(context, source, null);
            int videoTrack = -1;
            boolean hasAudio = false;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (mime == null) continue;
                if (videoTrack == -1 && mime.startsWith("video/")) videoTrack = i;
                if (mime.startsWith("audio/")) hasAudio = true;
            }
            if (videoTrack == -1) throw new IOException("Geçerli video izi yok.");
            extractor.selectTrack(videoTrack);
            ArrayList<Long> times = new ArrayList<>();
            for (int i = 0; i < 220 && extractor.getSampleTime() >= 0; i++) {
                times.add(extractor.getSampleTime());
                extractor.advance();
            }
            Collections.sort(times);
            ArrayList<Long> deltas = new ArrayList<>();
            for (int i = 1; i < times.size(); i++) {
                long delta = times.get(i) - times.get(i - 1);
                if (delta > 0) deltas.add(delta);
            }
            Collections.sort(deltas);
            double fps = deltas.isEmpty() ? 0 : 1_000_000d / deltas.get((int)((deltas.size() - 1) * 0.85));
            return new SourceVideo(width, height, duration, fps, hasAudio, sourceSize(context, source));
        } finally {
            try { extractor.release(); } finally { info.release(); }
        }
    }

    private static long sourceSize(Context context, Uri source) {
        if ("file".equals(source.getScheme())) return new File(source.getPath()).length();
        try (var rows = context.getContentResolver().query(source, new String[] { OpenableColumns.SIZE },
                null, null, null)) {
            if (rows != null && rows.moveToFirst()) {
                int column = rows.getColumnIndex(OpenableColumns.SIZE);
                if (column >= 0 && !rows.isNull(column)) return rows.getLong(column);
            }
        } catch (RuntimeException ignored) {
            // Some document providers expose a stream without a known length.
        }
        return -1;
    }

    String analysisBlock() {
        if (!audio) return "Konuşma analizi için kaynakta ses izi gerekli.";
        if (durationMs < HighlightSelector.MIN_MS) return "Klip üretmek için en az 10 saniyelik kaynak seçin.";
        if (durationMs > ClipProject.MAX_DURATION_MS) return "Kaynak, analiz için 90 dakika sınırını aşıyor.";
        return null;
    }

    private static int get(MediaMetadataRetriever info, int key) {
        String value = info.extractMetadata(key);
        return value == null ? 0 : Integer.parseInt(value);
    }

    int portraitHeight() {
        long pixels = Math.min(height, width * 16L / 9);
        return (int)(Math.min(3840, pixels) / 32 * 32);
    }

    String unsupported(Profile profile) {
        if (profile.height() <= 0) return "Kaynak 9:16 üretim için çok küçük.";
        if (width < profile.width() || height < profile.height()) {
            return "Kaynak 9:16 kadrajda " + profile.width() + "×" + profile.height() + " piksel sağlamıyor.";
        }
        if (fps + 0.5 < profile.fps()) {
            return String.format(Locale.forLanguageTag("tr"), "Kaynak %.1f FPS. Kare eklenmeyecek.", fps);
        }
        for (MediaCodecInfo codec : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!codec.isEncoder()) continue;
            for (String type : codec.getSupportedTypes()) {
                if (!type.equalsIgnoreCase(MediaFormat.MIMETYPE_VIDEO_AVC)) continue;
                var caps = codec.getCapabilitiesForType(type).getVideoCapabilities();
                if (caps != null && (caps.areSizeAndRateSupported(profile.width(), profile.height(), profile.fps())
                        || caps.areSizeAndRateSupported(profile.height(), profile.width(), profile.fps()))) return null;
            }
        }
        return "Telefon bu boyut ve kare hızında H.264 kodlama desteği bildirmiyor.";
    }
}
