package com.ravnex.clip;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.os.SystemClock;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import java.io.File;
import java.util.Arrays;
import java.util.Comparator;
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
        click("Hazır klipleri ZIP indir");
        var saveSelector = By.text(Pattern.compile("save", Pattern.CASE_INSENSITIVE)).enabled(true);
        assertNotNull("ZIP save picker must appear", phone.wait(Until.findObject(saveSelector), 20_000));
        UiObject2 roots = phone.findObject(By.descContains("Show roots"));
        if (roots == null) roots = phone.findObject(By.descContains("Open navigation drawer"));
        assertNotNull("ZIP save picker must offer storage locations", roots);
        roots.click();
        click("Downloads");
        UiObject2 save = phone.wait(Until.findObject(saveSelector), 10_000);
        assertNotNull(save);
        save.click();
        File[] staged = new File(context.getCacheDir(), "share").listFiles(
                (folder, name) -> name.startsWith("ravnex-") && name.endsWith(".zip"));
        assertNotNull(staged);
        long bytes = Arrays.stream(staged).max(Comparator.comparingLong(File::lastModified))
                .orElseThrow(() -> new AssertionError("The app did not stage a ZIP for download")).length();
        assertTrue(bytes > 1000);
        long zipDeadline = SystemClock.elapsedRealtime() + 60_000;
        while (SystemClock.elapsedRealtime() < zipDeadline) {
            String length = phone.executeShellCommand("stat -c %s /sdcard/Download/RAVNEX-CLIP.zip").trim();
            if (length.matches("[0-9]+") && Long.parseLong(length) == bytes) return;
            SystemClock.sleep(250);
        }
        throw new AssertionError("ZIP download did not finish writing the exported clips");
    }

    @Test public void galleryPreviewAndSourceCapability() throws Exception {
        importGalleryAndPreview();
        ClipProject project = ClipProject.restore(context);
        assertTrue(project.source.durationMs() >= 10_000);
        assertTrue(project.source.audio());
        assertNotNull(project.source.unsupported(new SourceVideo.Profile(3840, 120)));
    }

    private void importGalleryAndPreview() throws Exception {
        publishGalleryFixture();
        click("Galeriden video seç");
        UiObject2 video = phone.wait(Until.findObject(By.text("ravnex-source.mp4")), 5000);
        if (video == null) {
            UiObject2 roots = phone.findObject(By.descContains("Show roots"));
            if (roots == null) roots = phone.findObject(By.descContains("Open navigation drawer"));
            if (roots != null) roots.click();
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
