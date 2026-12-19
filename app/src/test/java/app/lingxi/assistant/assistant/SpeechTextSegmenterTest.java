package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class SpeechTextSegmenterTest {
    @Test public void emitsOnlyCompleteShortUnitsAcrossDeltas() {
        SpeechTextSegmenter segmenter = new SpeechTextSegmenter();
        assertTrue(segmenter.append("第一句").isEmpty());
        List<String> first = segmenter.append("。第二");
        assertEquals(1, first.size());
        assertEquals("第一句。", first.get(0));
        List<String> second = segmenter.append("句。");
        assertEquals("第二句。", second.get(0));
        assertEquals("第一句。第二句。", segmenter.emittedText());
    }

    @Test public void longUnpunctuatedTextStillStartsEarly() {
        SpeechTextSegmenter segmenter = new SpeechTextSegmenter();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 60; i++) text.append("话");
        List<String> units = segmenter.append(text.toString());
        assertEquals(1, units.size());
        assertEquals(48, units.get(0).length());
    }

    @Test public void stopsQueueingBeyondTheWholeAnswerSpeechLimit() {
        SpeechTextSegmenter segmenter = new SpeechTextSegmenter();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 300; i++) text.append("话");
        segmenter.append(text.toString());
        assertTrue(segmenter.overflowed());
        assertTrue(segmenter.emittedText().length() <= 240);
    }

    @Test public void providerImageEchoIsNeverQueuedForAnotherService() {
        SpeechTextSegmenter segmenter = new SpeechTextSegmenter();
        assertTrue(segmenter.append("data:image/png;base64,iVBORw0KGgoAAAABBBBCCCCDDDD").isEmpty());
        assertTrue(segmenter.overflowed());
        assertEquals("", segmenter.emittedText());
    }

}
