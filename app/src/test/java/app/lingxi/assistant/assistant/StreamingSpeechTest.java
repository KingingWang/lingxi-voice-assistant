package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class StreamingSpeechTest {
    private final Executor direct = Runnable::run;

    @Test public void sentenceSynthesisStartsBeforeTheWholeAnswerIsReady() {
        List<String> synthesized = new ArrayList<>();
        List<List<byte[]>> played = new ArrayList<>();
        List<String> fallback = new ArrayList<>();
        StreamingSpeech speech = speech(synthesized, played, fallback, true);

        StreamingSpeech.Turn turn = speech.beginTurn();
        turn.append("第一句。");
        assertEquals(Arrays.asList("第一句。"), synthesized);
        turn.append("第二句。");
        turn.seal();
        assertTrue(speech.complete("第一句。第二句。"));
        assertEquals(Arrays.asList("第一句。", "第二句。"), synthesized);
        assertEquals(1, played.size());
        assertEquals(2, played.get(0).size());
        assertTrue(fallback.toString(), fallback.isEmpty());
    }

    @Test public void discardedToolTurnNeverReachesTheSpeaker() {
        List<String> synthesized = new ArrayList<>();
        List<List<byte[]>> played = new ArrayList<>();
        List<String> fallback = new ArrayList<>();
        StreamingSpeech speech = speech(synthesized, played, fallback, true);
        StreamingSpeech.Turn turn = speech.beginTurn();
        turn.append("我先查一下。");
        turn.discard();
        assertTrue(played.isEmpty());
        assertTrue(fallback.isEmpty());
        speech.cancel();
    }

    @Test public void synthesisFailureFallsBackWithTheWholeAnswerOnce() {
        List<String> synthesized = new ArrayList<>();
        List<List<byte[]>> played = new ArrayList<>();
        List<String> fallback = new ArrayList<>();
        StreamingSpeech speech = new StreamingSpeech("tts", (text, token) -> {
            synthesized.add(text);
            if (text.contains("第二")) throw new IOException("synthetic failure");
            return pcm(text);
        }, new RecordingPlayer(played, true), fallback::add, direct, direct);
        StreamingSpeech.Turn turn = speech.beginTurn();
        turn.append("第一句。");
        turn.append("第二句。");
        turn.seal();
        assertTrue(speech.complete("第一句。第二句。"));
        assertTrue(played.isEmpty());
        assertEquals(Arrays.asList("第一句。第二句。"), fallback);
    }

    @Test public void playbackFailureAlsoFallsBackOnce() {
        List<List<byte[]>> played = new ArrayList<>();
        List<String> fallback = new ArrayList<>();
        StreamingSpeech speech = speech(new ArrayList<>(), played, fallback, false);
        assertTrue(speech.complete("完整回答"));
        assertEquals(1, played.size());
        assertEquals(Arrays.asList("完整回答"), fallback);
    }

    @Test public void blankTtsModelUsesOnlySharjeck() {
        List<String> fallback = new ArrayList<>();
        StreamingSpeech speech = new StreamingSpeech("", null, null, fallback::add, null, null);
        assertTrue(speech.complete("夏杰回答"));
        assertEquals(Arrays.asList("夏杰回答"), fallback);
    }

    @Test public void cancellationDuringPlaybackSuppressesLateFallback() {
        List<String> fallback = new ArrayList<>();
        StreamingSpeech[] owner = new StreamingSpeech[1];
        StreamingSpeech.Player interruptingPlayer = new StreamingSpeech.Player() {
            @Override public boolean play(List<byte[]> segments, app.lingxi.assistant.llm.CancelToken token) {
                owner[0].cancel();
                return false;
            }
            @Override public void cancel() { }
        };
        owner[0] = new StreamingSpeech("tts", (text, token) -> pcm(text),
                interruptingPlayer, fallback::add, direct, direct);
        assertTrue(owner[0].complete("旧回答"));
        assertTrue(fallback.isEmpty());
    }

    private StreamingSpeech speech(List<String> synthesized, List<List<byte[]>> played,
                                   List<String> fallback, boolean playerSucceeds) {
        return new StreamingSpeech("tts", (text, token) -> {
            synthesized.add(text);
            return pcm(text);
        }, new RecordingPlayer(played, playerSucceeds), fallback::add, direct, direct);
    }

    private static byte[] pcm(String text) {
        byte[] value = text.getBytes(StandardCharsets.UTF_8);
        return value.length % 2 == 0 ? value : Arrays.copyOf(value, value.length + 1);
    }

    private static final class RecordingPlayer implements StreamingSpeech.Player {
        final List<List<byte[]>> played;
        final boolean succeeds;

        RecordingPlayer(List<List<byte[]>> played, boolean succeeds) {
            this.played = played;
            this.succeeds = succeeds;
        }

        @Override public boolean play(List<byte[]> segments, app.lingxi.assistant.llm.CancelToken token) {
            played.add(segments);
            return succeeds;
        }

        @Override public void cancel() { }
    }
}
