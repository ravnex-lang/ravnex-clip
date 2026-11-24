package com.ravnex.clip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.net.Uri;
import android.os.Debug;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;
import org.junit.Test;

public final class LongAudioInputTest {
    @Test public void streamsLongInputAndReleasesTheDecoderOnCancel() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        File input = File.createTempFile("long-audio-test-", ".mp4", context.getCacheDir());
        try {
            try (var source = new ParcelFileDescriptor.AutoCloseInputStream(
                    instrumentation.getUiAutomation().executeShellCommand("cat /data/local/tmp/ravnex-long.mp4"));
                 var output = new FileOutputStream(input)) {
                byte[] buffer = new byte[131072];
                int bytes;
                while ((bytes = source.read(buffer)) != -1) output.write(buffer, 0, bytes);
            }
            Uri uri = Uri.fromFile(input);
            SourceVideo video = SourceVideo.read(context, uri);
            int seconds = Integer.parseInt(InstrumentationRegistry.getArguments().getString("sourceSeconds", "1800"));
            assertTrue(video.durationMs() >= seconds * 1000L - 1000);
            assertTrue(video.audio());
            assertEquals(null, video.analysisBlock());

            long started = SystemClock.elapsedRealtime();
            long[] observed = { -1, 0, 0, samplePss() };
            PcmAudio.read(context, uri, new AtomicBoolean(), (stampUs, samples) -> {
                assertTrue(stampUs > observed[0]);
                assertTrue(samples.length > 0 && samples.length <= 26 * PcmAudio.RATE);
                observed[0] = stampUs;
                observed[1]++;
                observed[2] = Math.max(observed[2], samples.length);
                observed[3] = Math.max(observed[3], samplePss());
            });
            long elapsed = SystemClock.elapsedRealtime() - started;
            assertTrue(observed[0] >= Math.max(0, seconds - 50) * 1_000_000L);
            assertTrue(observed[1] >= Math.max(1, (seconds - 4) / 26));

            AtomicBoolean cancel = new AtomicBoolean();
            int[] callbacks = { 0 };
            try {
                PcmAudio.read(context, uri, cancel, (stampUs, samples) -> {
                    callbacks[0]++;
                    cancel.set(true);
                });
                fail("The active decoder must stop after cancellation");
            } catch (CancellationException expected) {
                assertEquals(1, callbacks[0]);
            }
            JSONObject result = new JSONObject().put("sourceDurationMs", video.durationMs())
                    .put("sourceBytes", video.sizeBytes()).put("analysisStage", "pcm-decode")
                    .put("decodeMs", elapsed).put("windows", observed[1])
                    .put("largestWindowSamples", observed[2]).put("sampledPeakProcessPssKb", observed[3]);
            try (var output = context.openFileOutput("long-audio-test.json", 0)) {
                output.write(result.toString().getBytes(StandardCharsets.UTF_8));
            }
        } finally {
            input.delete();
        }
    }

    private static int samplePss() {
        Debug.MemoryInfo memory = new Debug.MemoryInfo();
        Debug.getMemoryInfo(memory);
        return memory.getTotalPss();
    }
}
