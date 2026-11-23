package com.ravnex.clip;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

final class SpeakerTrack implements AutoCloseable {
    record Point(long timeMs, float x, float y, boolean face) {}
    private record Face(float x, float y, float size, float mouth) {}
    private static final int STEP_MS = 220;
    private final FaceLandmarker model;
    private long sampleTimestamp;

    SpeakerTrack(Context context) {
        BaseOptions base = BaseOptions.builder().setModelAssetPath("face-landmarker.task").build();
        model = FaceLandmarker.createFromOptions(context, FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(base).setRunningMode(RunningMode.VIDEO).setNumFaces(3)
                .setMinFaceDetectionConfidence(0.55f).setMinTrackingConfidence(0.55f).build());
    }

    List<Point> track(Context context, Uri source, long start, long end, SourceVideo video,
            List<OfflineSpeech.Word> words, AtomicBoolean cancel) throws Exception {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        List<Point> path = new ArrayList<>();
        List<Face> previous = new ArrayList<>();
        int[] previousLuma = null;
        float x = 0.5f, y = 0.5f;
        long lastFace = Long.MIN_VALUE / 2;
        int w = Math.max(2, Math.min(384, Math.round(384f * video.width() / video.height())));
        int h = Math.max(2, Math.min(384, Math.round(384f * video.height() / video.width())));
        int word = 0;
        try {
            retriever.setDataSource(context, source);
            for (long ms = start; ms < end; ms += STEP_MS) {
                if (cancel.get()) throw new CancellationException();
                while (word < words.size() && words.get(word).endMs() < ms - STEP_MS) word++;
                boolean voiced = word < words.size() && words.get(word).startMs() <= ms + STEP_MS;
                Bitmap frame = Build.VERSION.SDK_INT >= 27
                        ? retriever.getScaledFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST, w, h)
                        : retriever.getFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST);
                if (frame == null) continue;
                List<Face> faces = new ArrayList<>();
                int[] luma = motionPixels(frame);
                try {
                    MPImage image = new BitmapImageBuilder(frame).build();
                    try {
                        for (List<NormalizedLandmark> marks : model.detectForVideo(image, sampleTimestamp += STEP_MS).faceLandmarks()) {
                            float centerX = (marks.get(234).x() + marks.get(454).x()) / 2;
                            float centerY = (marks.get(10).y() + marks.get(152).y()) / 2;
                            float size = Math.abs(marks.get(454).x() - marks.get(234).x());
                            float mouth = Math.abs(marks.get(13).y() - marks.get(14).y())
                                    / Math.max(0.01f, Math.abs(marks.get(10).y() - marks.get(152).y()));
                            faces.add(new Face(centerX, centerY, size, mouth));
                        }
                    } finally {
                        image.close();
                    }
                } finally {
                    if (!frame.isRecycled()) frame.recycle();
                }
                Face face = choose(faces, previous, x, voiced);
                float[] motion = motionCenter(previousLuma, luma);
                float targetX = x, targetY = y;
                if (face != null) {
                    targetX = face.x();
                    targetY = face.y() + 0.06f;
                    lastFace = ms;
                } else if (ms - lastFace > 1100) {
                    targetX = motion == null ? 0.5f : motion[0];
                    targetY = motion == null ? 0.5f : motion[1];
                }
                float factor = path.isEmpty() ? 1 : face == null ? 0.12f : 0.32f;
                if (path.isEmpty()) { x = targetX; y = targetY; }
                x += Math.max(-0.14f, Math.min(0.14f, (targetX - x) * factor));
                y += Math.max(-0.12f, Math.min(0.12f, (targetY - y) * factor));
                path.add(new Point(ms, x, y, face != null));
                previous = faces;
                previousLuma = luma;
            }
        } finally {
            retriever.release();
        }
        return path;
    }

    private static Face choose(List<Face> faces, List<Face> previous, float focusX, boolean voiced) {
        Face best = null;
        float score = Float.NEGATIVE_INFINITY;
        for (Face face : faces) {
            Face nearest = null;
            double distance = 0.12;
            for (Face before : previous) {
                double dx = Math.hypot(before.x() - face.x(), before.y() - face.y());
                if (dx < distance) {
                    distance = dx;
                    nearest = before;
                }
            }
            float activity = nearest == null || !voiced ? 0 : Math.abs(face.mouth() - nearest.mouth());
            float value = Math.min(0.35f, face.size()) + 2.9f * activity - 0.25f * Math.abs(focusX - face.x());
            if (value > score) {
                best = face;
                score = value;
            }
        }
        return best;
    }

    private static int[] motionPixels(Bitmap frame) {
        Bitmap small = Bitmap.createScaledBitmap(frame, 32, 32, true);
        int[] pixels = new int[1024];
        small.getPixels(pixels, 0, 32, 0, 0, 32, 32);
        if (small != frame) small.recycle();
        for (int i = 0; i < pixels.length; i++) {
            int color = pixels[i];
            pixels[i] = (3 * (color >> 16 & 255) + 6 * (color >> 8 & 255) + (color & 255)) / 10;
        }
        return pixels;
    }

    private static float[] motionCenter(int[] previous, int[] current) {
        if (previous == null) return null;
        float sum = 0, x = 0, y = 0;
        for (int i = 0; i < current.length; i++) {
            int weight = Math.max(0, Math.abs(previous[i] - current[i]) - 20);
            sum += weight;
            x += (i % 32 + 0.5f) * weight;
            y += (i / 32 + 0.5f) * weight;
        }
        if (sum < 400 || sum > 30_000) return null;
        return new float[] {x / (32 * sum), y / (32 * sum)};
    }

    @Override public void close() { model.close(); }
}
