package com.ravnex.clip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

public class HighlightSelectorTest {
    @Test public void avoidsRepeatTopicsAndAlreadySelectedSections() throws Exception {
        List<OfflineSpeech.Word> input = new ArrayList<>();
        append(input, 1000, "Bahçede toprağı hazırlayıp domates fidelerini güneşli bir yere dikmelisiniz.");
        append(input, 18_000, "Domates fidelerini bahçede toprağı hazırlayıp güneşli bir yere dikmelisiniz.");
        append(input, 35_000, "Otobüs kartına telefon üzerinden bakiye yükleyip kalan miktarı öğrenebilirsiniz.");
        var existing = new HighlightSelector.Span(250, 12_000, "Bahçe");
        var clips = HighlightSelector.select(input, 50_000, 15_000, 3, List.of(existing),
                new AtomicBoolean(), text -> text.contains("domates") || text.contains("Domates")
                        ? new float[] {1, 0} : new float[] {0, 1});
        assertEquals(1, clips.size());
        assertTrue(clips.get(0).title().startsWith("Otobüs"));
        assertTrue(clips.get(0).endMs() - clips.get(0).startMs() >= 10_000);
    }

    @Test public void neverInventsClipsFromSilence() throws Exception {
        var clips = HighlightSelector.select(List.of(), 120_000, 30_000, 3, List.of(), new AtomicBoolean(),
                text -> { throw new AssertionError("No candidates to embed"); });
        assertTrue(clips.isEmpty());
    }

    @Test public void captionCorrectionsStayInsideTheSourceTimeline() {
        var cue = new ClipProject.Caption(9000, 10_500, List.of(
                new ClipProject.TimedWord("Özel", 9000, 9400),
                new ClipProject.TimedWord("konuşma", 9550, 10_500)));
        var sameCount = cue.edit("Güzel konuşma");
        assertEquals(9550, sameCount.words().get(1).startMs());
        var extraWord = cue.edit("Türkçe güzel konuşma");
        assertEquals(9000, extraWord.words().get(0).startMs());
        assertEquals(10_500, extraWord.words().get(2).endMs());
        assertFalse(extraWord.words().stream().anyMatch(word -> word.endMs() <= word.startMs()));
    }

    @Test public void interruptedBatchResumesOnlyUnfinishedClipsWithinRequestedDuration() {
        var project = new ClipProject(null, "Video", new SourceVideo(1920, 1080, 120_000, 30, true, 4096));
        var saved = new ClipProject.Clip("saved", "Hazır", 0, 15_000, List.of());
        saved.ready = true;
        saved.pendingGeneration = true;
        var shortPending = new ClipProject.Clip("pending", "Yarım", 16_000, 31_000, List.of());
        shortPending.pendingGeneration = true;
        var longPending = new ClipProject.Clip("long", "Uzun", 32_000, 62_000, List.of());
        longPending.pendingGeneration = true;
        var edited = new ClipProject.Clip("edited", "Düzenlendi", 63_000, 76_000, List.of());
        project.clips.addAll(List.of(saved, shortPending, longPending, edited));

        assertEquals(List.of(shortPending), project.pendingClips(15_000, 3));
        assertEquals(List.of(shortPending), project.pendingClips(45_000, 1));
        assertEquals(List.of(shortPending, longPending), project.pendingClips(45_000, 4));
    }

    @Test public void silentSourceIsImportableButCannotStartSpeechAnalysis() {
        var silent = new SourceVideo(1920, 1080, 60_000, 30, false, 4096);
        var withAudio = new SourceVideo(1920, 1080, 60_000, 30, true, 4096);
        assertTrue(silent.analysisBlock().contains("ses izi"));
        assertEquals(null, withAudio.analysisBlock());
    }

    private static void append(List<OfflineSpeech.Word> words, long start, String sample) {
        for (String value : sample.split(" ")) {
            words.add(new OfflineSpeech.Word(start, start + 550, value, 0.88f));
            start += 700;
        }
    }
}
