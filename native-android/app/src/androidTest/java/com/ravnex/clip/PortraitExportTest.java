package com.ravnex.clip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import androidx.media3.effect.DebugTraceUtil;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

/** Checks the production renderer independently of model inference. */
public final class PortraitExportTest {
    @Test public void exportsSourceSizedPortraitWithOriginalAudio() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        File input = File.createTempFile("renderer-source-", ".mp4", context.getCacheDir());
        try {
            try (var source = new ParcelFileDescriptor.AutoCloseInputStream(
                    instrumentation.getUiAutomation().executeShellCommand("cat /data/local/tmp/ravnex-source.mp4"));
                 var stream = new FileOutputStream(input)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = source.read(buffer)) != -1) stream.write(buffer, 0, n);
            }
            assertTrue("Install a real MP4 test source in /data/local/tmp", input.length() > 1000);
            Uri uri = Uri.fromFile(input);
            SourceVideo video = SourceVideo.read(context, uri);
            ClipProject project = new ClipProject(uri, input.getName(), video);
            int fps = Integer.parseInt(InstrumentationRegistry.getArguments().getString("fps", "24"));
            project.profile = new SourceVideo.Profile(video.portraitHeight(), fps);
            assertNull(video.unsupported(project.profile));
            ClipProject.Clip clip = new ClipProject.Clip(UUID.randomUUID().toString(), "Codec check",
                    1000, Math.min(11_000, video.durationMs()), Collections.emptyList());
            assertTrue(project.directory(context).mkdir());
            File output = project.output(context, clip);
            boolean tracing = DebugTraceUtil.enableTracing;
            DebugTraceUtil.enableTracing = true;
            try {
                LocalClipExporter.render(context, project, clip, new AtomicBoolean(), value -> {});
                SourceVideo rendered = SourceVideo.read(context, Uri.fromFile(output));
                assertEquals(project.profile.width(), rendered.width());
                assertEquals(project.profile.height(), rendered.height());
                assertEquals(fps, rendered.fps(), 0.35);
                assertTrue(rendered.audio());
                String filename = "renderer-check-" + fps + "fps.mp4";
                Os.rename(output.getPath(), new File(context.getFilesDir(), filename).getPath());
            } finally {
                DebugTraceUtil.enableTracing = tracing;
                output.delete();
                project.directory(context).delete();
            }
        } finally {
            input.delete();
        }
    }
}
