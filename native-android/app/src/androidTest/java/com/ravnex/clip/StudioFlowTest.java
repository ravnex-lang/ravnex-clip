package com.ravnex.clip;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.os.SystemClock;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.junit.Before;
import org.junit.Test;

public final class StudioFlowTest {
    private UiDevice phone;
    private android.content.Context context;

    @Before public void bootStudio() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        context = instrumentation.getTargetContext();
        phone = UiDevice.getInstance(instrumentation);
        phone.wakeUp();
        phone.executeShellCommand("am start -W -f 0x10008000 -n com.ravnex.clip/.StudioActivity");
        assertNotNull(phone.wait(Until.findObject(By.text("RAVNEX CLIP")), 60_000));
    }

    @Test public void galleryProductionAndOutputControls() throws Exception {
        importGalleryAndPreview();
        click("Telefonda otomatik klip üret");
        waitMessage("MP4 hazır.", 1_200_000);

        ClipProject project = ClipProject.restore(context);
        assertTrue("Multiple clips must be selected from the source", project.clips.size() >= 2);
        for (ClipProject.Clip clip : project.clips) {
            assertTrue(clip.ready);
            assertTrue(project.output(context, clip).length() > 1000);
            assertTrue(clip.captions.size() > 1);
            assertTrue(clip.track.stream().anyMatch(SpeakerTrack.Point::face));
        }

        verifyOutputControls();
    }

    @Test public void savesAndSharesTwoActualRendererOutputs() throws Exception {
        if ("true".equals(InstrumentationRegistry.getArguments().getString("reuseOutputs"))) {
            ClipProject project = ClipProject.restore(context);
            assertNotNull(project);
            assertTrue(project.clips.size() >= 2 && project.clips.stream()
                    .allMatch(clip -> clip.ready && project.output(context, clip).length() > 1000));
            verifyOutputControls();
            return;
        }
        importGalleryAndPreview();
        ClipProject project = ClipProject.restore(context);
        project.profile = new SourceVideo.Profile(project.source.portraitHeight(), 24);
        for (long start : new long[] {1000, 18_000}) {
            var clip = new ClipProject.Clip(UUID.randomUUID().toString(), "Kodlayıcı " + start / 1000,
                    start, start + 10_000, java.util.Collections.emptyList());
            LocalClipExporter.render(context, project, clip, new AtomicBoolean(), ignored -> {});
            clip.ready = true;
            project.clips.add(clip);
        }
        project.save(context);
        phone.executeShellCommand("am start -W -f 0x10008000 -n com.ravnex.clip/.StudioActivity");
        assertNotNull(phone.wait(Until.findObject(By.text("RAVNEX CLIP")), 60_000));
        verifyOutputControls();
    }

    private void verifyOutputControls() throws Exception {
        click("MP4 önizle");
        assertNotNull(phone.wait(Until.findObject(By.descContains("Pause")), 30_000));
        click("Kapat");
        click("Galeriye kaydet");
        long limit = SystemClock.elapsedRealtime() + 30_000;
        boolean saved = false;
        while (!saved && SystemClock.elapsedRealtime() < limit) {
            var media = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            try (var rows = context.getContentResolver().query(media, new String[] {"_id"},
                    "relative_path LIKE ? AND is_pending=0", new String[] {"%RAVNEX CLIP%"}, null)) {
                saved = rows != null && rows.getCount() > 0;
            }
            if (!saved) SystemClock.sleep(250);
        }
        assertTrue("Export must be saved through the Android media store", saved);
        click("Paylaş");
        assertTrue("Android must display the share chooser",
                phone.wait(Until.hasObject(By.pkg("android").depth(0)), 30_000));
        phone.pressBack();
        ClipProject project = ClipProject.restore(context);
        click("MP4 indir");
        long videoBytes = project.output(context, project.clips.get(0)).length();
        awaitDownload("video/mp4", videoBytes, true);
        click("Hazır klipleri ZIP indir");
        long total = 0;
        for (ClipProject.Clip clip : project.clips) total += project.output(context, clip).length();
        awaitDownload("application/zip", total, false);
    }

    private void awaitDownload(String mime, long size, boolean exact) {
        long deadline = SystemClock.elapsedRealtime() + 60_000;
        var downloads = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        while (SystemClock.elapsedRealtime() < deadline) {
            try (var rows = context.getContentResolver().query(downloads, new String[] {"_size"},
                    "mime_type=? AND is_pending=0", new String[] {mime}, null)) {
                while (rows != null && rows.moveToNext()) {
                    long bytes = rows.getLong(0);
                    if (exact ? bytes == size : bytes > size) return;
                }
            }
            SystemClock.sleep(250);
        }
        throw new AssertionError("Android Downloads did not receive a complete " + mime + " file");
    }

    @Test public void galleryPreviewAndSourceCapability() throws Exception {
        importGalleryAndPreview();
        ClipProject project = ClipProject.restore(context);
        assertTrue(project.source.durationMs() >= 10_000);
        assertTrue(project.source.audio());
        assertTrue("Source file size is available from the gallery", project.source.sizeBytes() > 1000);
        assertNotNull(phone.wait(Until.findObject(By.textContains("Ses var")), 5000));
        assertNotNull(project.source.unsupported(new SourceVideo.Profile(3840, 120)));
    }

    private void importGalleryAndPreview() throws Exception {
        publishGalleryFixture();
        click("Galeriden video seç");
        UiObject2 video = phone.wait(Until.findObject(By.text("ravnex-source.mp4")), 15_000);
        if (video == null) {
            UiObject2 roots = phone.findObject(By.descContains("Show roots"));
            if (roots == null) roots = phone.wait(Until.findObject(By.descContains("Open navigation drawer")), 5000);
            assertNotNull("Gallery picker must offer storage locations", roots);
            roots.click();
            UiObject2 downloads = phone.wait(Until.findObject(By.text("Downloads")), 8000);
            if (downloads != null) {
                downloads.click();
                video = phone.wait(Until.findObject(By.text("ravnex-source.mp4")), 15_000);
            }
            UiObject2 videos = video == null ? phone.findObject(By.text("Videos")) : null;
            if (videos != null) {
                videos.click();
                UiObject2 folder = phone.wait(Until.findObject(By.text("RAVNEX-QA")), 8000);
                if (folder != null) folder.click();
            }
            if (video == null) video = phone.wait(Until.findObject(By.text("ravnex-source.mp4")), 15_000);
        }
        assertNotNull("Video must be imported using DocumentsUI", video);
        video.click();
        waitMessage("Kaynak video hazır.", 30_000);
        click("Kaynağı önizle");
        assertNotNull(phone.wait(Until.findObject(By.descContains("Pause")), 30_000));
        click("Kapat");
    }

    private void publishGalleryFixture() throws Exception {
        android.net.Uri media = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        var resolver = context.getContentResolver();
        try (var rows = resolver.query(media, new String[] {"_id"}, "_display_name=? AND is_pending=0",
                new String[] {"ravnex-source.mp4"}, null)) {
            if (rows != null && rows.getCount() > 0) return;
        }
        var values = new android.content.ContentValues();
        values.put("_display_name", "ravnex-source.mp4");
        values.put("mime_type", "video/mp4");
        values.put("relative_path", "Movies/RAVNEX-QA");
        values.put("is_pending", 1);
        android.net.Uri item = resolver.insert(media, values);
        assertNotNull(item);
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        try (var input = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                automation.executeShellCommand("cat /data/local/tmp/ravnex-source.mp4"));
             var output = resolver.openOutputStream(item)) {
            assertNotNull(output);
            byte[] buffer = new byte[65536];
            long transferred = 0;
            for (int bytes; (bytes = input.read(buffer)) >= 0;) {
                output.write(buffer, 0, bytes);
                transferred += bytes;
            }
            assertTrue("Host must install the test source in /data/local/tmp", transferred > 1000);
        } catch (Throwable failure) {
            resolver.delete(item, null, null);
            throw failure;
        }
        values.clear();
        values.put("is_pending", 0);
        assertTrue(resolver.update(item, values, null, null) == 1);
    }

    @Test public void httpsImportAndResolutionRejection() throws Exception {
        UiObject2 field = phone.findObject(By.clazz("android.widget.EditText"));
        assertNotNull(field);
        field.setText("https://raw.githubusercontent.com/mediaelement/mediaelement-files/master/big_buck_bunny.mp4");
        click("Bağlantıyı içe aktar");
        waitMessage("Kaynak video hazır.", 60_000);
        ClipProject project = ClipProject.restore(context);
        assertTrue(project.input.getPath().contains("/imports/"));
        assertTrue(project.source.width() < 1080);
        assertTrue(project.source.unsupported(new SourceVideo.Profile(1920, 24)).contains("piksel sağlamıyor."));
    }

    private void waitMessage(String part, long timeout) {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (ClipService.message.contains(part) && !ClipService.busy) return;
            if (phone.hasObject(By.textContains(part)) && !ClipService.busy) return;
            if (ClipService.message.startsWith("İşlem hatası.")) throw new AssertionError(ClipService.message);
            SystemClock.sleep(250);
        }
        throw new AssertionError("Expected " + part + ", got " + ClipService.message);
    }

    private void click(String title) {
        var selector = By.text(Pattern.compile(Pattern.quote(title), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE))
                .enabled(true);
        UiObject2 target = phone.findObject(selector);
        int x = phone.getDisplayWidth() / 2;
        int h = phone.getDisplayHeight();
        for (int direction : new int[] {1, -1}) {
            for (int i = 0; target == null && i < 12; i++) {
                phone.swipe(x, direction > 0 ? h * 4 / 5 : h / 4, x,
                        direction > 0 ? h / 4 : h * 4 / 5, 18);
                target = phone.findObject(selector);
            }
        }
        assertNotNull("Missing control: " + title, target);
        target.click();
    }
}
