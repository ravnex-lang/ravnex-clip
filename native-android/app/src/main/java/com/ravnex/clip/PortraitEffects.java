package com.ravnex.clip;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.SpannableString;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.ForegroundColorSpan;
import androidx.media3.common.Effect;
import androidx.media3.common.GlObjectsProvider;
import androidx.media3.common.GlTextureInfo;
import androidx.media3.common.OverlaySettings;
import androidx.media3.common.util.Size;
import androidx.media3.effect.CanvasOverlay;
import androidx.media3.effect.GlEffect;
import androidx.media3.effect.MatrixTransformation;
import androidx.media3.effect.OverlayEffect;
import androidx.media3.effect.PassthroughShaderProgram;
import androidx.media3.effect.Presentation;
import androidx.media3.effect.StaticOverlaySettings;
import com.google.common.collect.ImmutableList;
import java.util.List;

final class PortraitEffects {
    static List<Effect> forClip(SourceVideo source, SourceVideo.Profile profile, ClipProject.Clip clip) {
        float horizontal = Math.min(1, source.height() * (9f / 16f) / source.width());
        float vertical = Math.min(1, source.width() * (16f / 9f) / source.height());
        MatrixTransformation focus = pts -> {
            SpeakerTrack.Point point = interpolate(clip.track, clip.startMs + pts / 1000);
            float centerX = clip.manualX >= 0 ? clip.manualX : point.x();
            float x = Math.max(horizontal / 2, Math.min(1 - horizontal / 2, centerX));
            float y = Math.max(vertical / 2, Math.min(1 - vertical / 2, point.y()));
            Matrix transform = new Matrix();
            transform.setTranslate(1 - 2 * x, 2 * y - 1);
            return transform;
        };
        GlEffect cadence = (context, hdr) -> new Cadence(profile.fps());
        return ImmutableList.of(cadence, focus,
                Presentation.createForWidthAndHeight(profile.width(), profile.height(), Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP),
                new OverlayEffect(ImmutableList.of(new Captions(clip))));
    }

    private static final class Cadence extends PassthroughShaderProgram {
        private final int fps;
        private long origin = Long.MIN_VALUE;
        private long previous;

        Cadence(int fps) { this.fps = fps; }

        @Override public void queueInputFrame(GlObjectsProvider gl, GlTextureInfo frame, long pts) {
            if (origin == Long.MIN_VALUE) {
                origin = pts;
                previous = -1;
            }
            long slot = Math.round((pts - origin) * (fps / 1_000_000d));
            if (slot <= previous) {
                getInputListener().onInputFrameProcessed(frame);
                getInputListener().onReadyToAcceptInputFrame();
                return;
            }
            previous = slot;
            super.queueInputFrame(gl, frame, origin + Math.round(slot * (1_000_000d / fps)));
        }

        @Override public void flush() {
            origin = Long.MIN_VALUE;
            super.flush();
        }
    }

    private static SpeakerTrack.Point interpolate(List<SpeakerTrack.Point> path, long time) {
        if (path.isEmpty()) return new SpeakerTrack.Point(time, 0.5f, 0.5f, false);
        int lo = 0, hi = path.size() - 1;
        while (lo < hi) {
            int mid = (lo + hi) / 2;
            if (path.get(mid).timeMs() < time) lo = mid + 1;
            else hi = mid;
        }
        SpeakerTrack.Point next = path.get(lo);
        if (lo == 0 || time >= next.timeMs()) return next;
        SpeakerTrack.Point before = path.get(lo - 1);
        float mix = (float)(time - before.timeMs()) / (next.timeMs() - before.timeMs());
        return new SpeakerTrack.Point(time, before.x() + mix * (next.x() - before.x()),
                before.y() + mix * (next.y() - before.y()), next.face() || before.face());
    }

    private static final class Captions extends CanvasOverlay {
        private final ClipProject.Clip clip;
        private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Paint backing = new Paint(Paint.ANTI_ALIAS_FLAG);
        private OverlaySettings settings;
        private ClipProject.Caption drawn;
        private int drawnWord = -2;

        Captions(ClipProject.Clip clip) {
            super(false);
            setCanvasSize(540, 960);
            this.clip = clip;
            paint.setTypeface(switch (clip.style.font()) {
                case 1 -> Typeface.create("sans-serif", Typeface.NORMAL);
                case 2 -> Typeface.create("sans-serif-condensed", Typeface.BOLD);
                default -> Typeface.create("sans-serif", Typeface.BOLD);
            });
            paint.setColor(Color.WHITE);
            backing.setColor(0xaa121722);
        }

        @Override public void configure(Size size) {
            super.configure(size);
            settings = new StaticOverlaySettings.Builder()
                    .setScale(size.getWidth() / 540f, size.getHeight() / 960f).build();
        }

        @Override public OverlaySettings getOverlaySettings(long presentationTimeUs) {
            return settings;
        }

        @Override public void onDraw(Canvas canvas, long timestampUs) {
            long time = clip.startMs + timestampUs / 1000;
            ClipProject.Caption cue = find(time);
            int active = -1;
            if (cue != null && clip.style.highlight()) {
                for (int i = 0; i < cue.words().size(); i++) {
                    ClipProject.TimedWord word = cue.words().get(i);
                    if (time >= word.startMs() && time < word.endMs()) {
                        active = i;
                        break;
                    }
                }
            }
            if (cue == drawn && active == drawnWord) return;
            drawn = cue;
            drawnWord = active;
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
            if (cue == null || cue.words().isEmpty()) return;
            String value = cue.text();
            SpannableString caption = new SpannableString(value);
            if (active >= 0) {
                int offset = 0;
                for (int i = 0; i < active; i++) offset += cue.words().get(i).text().length() + 1;
                int end = offset + cue.words().get(active).text().length();
                caption.setSpan(new ForegroundColorSpan(0xffffd55f), offset, end, 0);
            }
            int width = Math.round(canvas.getWidth() * 0.84f);
            paint.setTextSize(canvas.getWidth() * 0.063f * clip.style.size() / 100f);
            paint.setShadowLayer(2f, 0, 2f, Color.BLACK);
            StaticLayout layout = layout(caption, width);
            while (layout.getLineCount() > 3 && paint.getTextSize() > 16) {
                paint.setTextSize(paint.getTextSize() - 2);
                layout = layout(caption, width);
            }
            float pos = switch (clip.style.position()) {
                case 1 -> 0.53f;
                case 2 -> 0.22f;
                default -> 0.80f;
            };
            SpeakerTrack.Point face = interpolate(clip.track, time);
            if (face.face() && Math.abs(face.y() - pos) < 0.14f) pos = face.y() > 0.55f ? 0.26f : 0.80f;
            float left = (canvas.getWidth() - width) / 2f;
            float top = canvas.getHeight() * pos - layout.getHeight() / 2f;
            if (clip.style.box()) {
                canvas.drawRoundRect(left - 10, top - 5, left + width + 10, top + layout.getHeight() + 5, 14, 14, backing);
            }
            canvas.save();
            canvas.translate(left, top);
            layout.draw(canvas);
            canvas.restore();
        }

        private StaticLayout layout(SpannableString text, int width) {
            return StaticLayout.Builder.obtain(text, 0, text.length(), paint, width)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build();
        }

        private ClipProject.Caption find(long time) {
            int lo = 0, hi = clip.captions.size() - 1;
            while (lo <= hi) {
                int mid = (lo + hi) / 2;
                ClipProject.Caption cue = clip.captions.get(mid);
                if (time < cue.startMs()) hi = mid - 1;
                else if (time >= cue.endMs()) lo = mid + 1;
                else return cue;
            }
            return null;
        }
    }
}
