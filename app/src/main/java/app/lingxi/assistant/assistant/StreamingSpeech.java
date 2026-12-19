package app.lingxi.assistant.assistant;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.sharjeck.SharjeckClient;
import app.lingxi.assistant.speech.SpeechClient;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/** Coordinates sentence-ahead cloud synthesis, validated playback and whole-answer fallback. */
final class StreamingSpeech {
    interface Synthesizer {
        byte[] synthesize(String text, CancelToken token) throws IOException;
    }

    interface Player {
        boolean play(List<byte[]> segments, CancelToken token);
        void cancel();
    }

    interface Fallback {
        boolean speak(String text);
    }

    private static final long TTS_TIMEOUT_MS = 15_000L;
    private static final int MAX_TOTAL_AUDIO_BYTES = 16 * 1024 * 1024;

    private final Object lock = new Object();
    private final boolean cloudEnabled;
    private final Synthesizer synthesizer;
    private final Player player;
    private final Fallback fallback;
    private final Executor synthesisExecutor;
    private final Executor playbackExecutor;
    private final ExecutorService synthesisService;
    private final ExecutorService playbackService;
    private Turn current;
    private boolean finished;
    private boolean cancelled;

    StreamingSpeech(AppSettings.Snapshot settings, SharjeckClient nativeClient) {
        cloudEnabled = settings.speechConfigured();
        fallback = nativeClient::speak;
        if (cloudEnabled) {
            SpeechClient client = new SpeechClient(settings.speechUrl(), settings.speechKey());
            synthesizer = (text, token) -> client.synthesize(
                    settings.ttsModel, text, token, TTS_TIMEOUT_MS);
            player = new AudioTrackSpeechPlayer();
            synthesisService = Executors.newSingleThreadExecutor(
                    daemonThreads("lingxi-tts-synthesis"));
            playbackService = Executors.newSingleThreadExecutor(
                    daemonThreads("lingxi-tts-playback"));
            synthesisExecutor = synthesisService;
            playbackExecutor = playbackService;
        } else {
            synthesizer = null;
            player = null;
            synthesisExecutor = null;
            playbackExecutor = null;
            synthesisService = null;
            playbackService = null;
        }
    }

    /** Direct executors make the state machine deterministic in local JVM tests. */
    StreamingSpeech(String model, Synthesizer synthesizer, Player player, Fallback fallback,
                    Executor synthesisExecutor, Executor playbackExecutor) {
        cloudEnabled = model != null && !model.trim().isEmpty();
        this.synthesizer = cloudEnabled ? synthesizer : null;
        this.player = cloudEnabled ? player : null;
        this.fallback = fallback;
        this.synthesisExecutor = cloudEnabled ? synthesisExecutor : null;
        this.playbackExecutor = cloudEnabled ? playbackExecutor : null;
        synthesisService = null;
        playbackService = null;
    }

    Turn beginTurn() {
        synchronized (lock) {
            if (!cloudEnabled || finished || cancelled) return null;
            if (current != null) current.discard();
            current = new Turn();
            return current;
        }
    }

    boolean complete(String reply) {
        String text = reply == null ? "" : reply;
        if (!cloudEnabled) {
            synchronized (lock) {
                if (cancelled || finished) return false;
                finished = true;
                if (current != null) current.discard();
            }
            return text.isEmpty() || fallback.speak(text);
        }
        Turn turn;
        synchronized (lock) {
            if (cancelled || finished) return false;
            finished = true;
            turn = current;
            if (text.isEmpty()) {
                if (turn != null) turn.discard();
                shutdown();
                return true;
            }
            if (turn != null && (!turn.sealed || turn.discarded
                    || turn.segmenter.overflowed() || !text.startsWith(turn.segmenter.emittedText()))) {
                turn.discard();
                turn = null;
            }
            if (turn == null) {
                turn = new Turn();
                turn.sealed = true;
                current = turn;
                appendSegment(turn, text);
            } else {
                String emitted = turn.segmenter.emittedText();
                if (emitted.length() < text.length()) {
                    appendSegment(turn, text.substring(emitted.length()));
                }
            }
        }
        Turn playbackTurn = turn;
        try {
            playbackExecutor.execute(() -> finishPlayback(playbackTurn, text));
            return true;
        } catch (RuntimeException rejected) {
            turn.discard();
            shutdown();
            return fallback.speak(text);
        }
    }

    boolean isFinished() {
        synchronized (lock) {
            return finished;
        }
    }

    void cancel() {
        Turn turn;
        synchronized (lock) {
            if (cancelled) return;
            cancelled = true;
            finished = true;
            turn = current;
            current = null;
            if (turn != null) turn.discarded = true;
        }
        if (turn != null) turn.token.cancel();
        if (player != null) player.cancel();
        shutdownNow();
    }

    private void appendSegment(Turn turn, String text) {
        if (text == null || text.isEmpty()) return;
        Segment segment = new Segment(text);
        turn.segments.add(segment);
        scheduleSynthesis(turn, segment);
    }

    private void scheduleSynthesis(Turn turn, Segment segment) {
        try {
            synthesisExecutor.execute(() -> synthesize(turn, segment));
        } catch (RuntimeException rejected) {
            segment.failed = true;
            segment.ready.countDown();
        }
    }

    private void synthesize(Turn turn, Segment segment) {
        try {
            if (turn.discarded || cancelled) return;
            segment.audio = synthesizer.synthesize(segment.text, turn.token);
            if (segment.audio == null || segment.audio.length == 0) segment.failed = true;
        } catch (IOException | RuntimeException error) {
            segment.failed = true;
        } finally {
            segment.ready.countDown();
        }
    }

    private void finishPlayback(Turn turn, String reply) {
        try {
            List<byte[]> audio = new ArrayList<>();
            int totalBytes = 0;
            for (Segment segment : turn.segments) {
                if (!await(segment, turn)) return;
                if (segment.failed || segment.audio == null || segment.audio.length == 0) {
                    fallback(reply, turn);
                    return;
                }
                totalBytes += segment.audio.length;
                if (totalBytes > MAX_TOTAL_AUDIO_BYTES) {
                    fallback(reply, turn);
                    return;
                }
                audio.add(segment.audio);
            }
            if (audio.isEmpty()) {
                fallback(reply, turn);
                return;
            }
            if (!player.play(audio, turn.token)) fallback(reply, turn);
        } finally {
            synchronized (lock) {
                if (current == turn) current = null;
            }
            shutdown();
        }
    }

    private boolean await(Segment segment, Turn turn) {
        while (true) {
            if (cancelled || turn.discarded) return false;
            try {
                if (segment.ready.await(100L, TimeUnit.MILLISECONDS)) return true;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                turn.token.cancel();
                return false;
            }
        }
    }

    private void fallback(String reply, Turn turn) {
        if (!cancelled && !turn.discarded) fallback.speak(reply);
    }

    private void shutdown() {
        if (synthesisService != null) synthesisService.shutdown();
        if (playbackService != null) playbackService.shutdown();
    }

    private void shutdownNow() {
        if (synthesisService != null) synthesisService.shutdownNow();
        if (playbackService != null) playbackService.shutdownNow();
    }

    private static ThreadFactory daemonThreads(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    private static final class Segment {
        final String text;
        final CountDownLatch ready = new CountDownLatch(1);
        volatile byte[] audio;
        volatile boolean failed;

        Segment(String text) {
            this.text = text;
        }
    }

    final class Turn {
        final CancelToken token = new CancelToken();
        final SpeechTextSegmenter segmenter = new SpeechTextSegmenter();
        final List<Segment> segments = new ArrayList<>();
        volatile boolean sealed;
        volatile boolean discarded;

        void append(String delta) {
            List<Segment> added = new ArrayList<>();
            synchronized (lock) {
                if (current != this || sealed || discarded || finished || cancelled) return;
                for (String unit : segmenter.append(delta)) {
                    Segment segment = new Segment(unit);
                    segments.add(segment);
                    added.add(segment);
                }
            }
            for (Segment segment : added) scheduleSynthesis(this, segment);
        }

        void seal() {
            synchronized (lock) {
                if (current == this && !discarded && !cancelled) sealed = true;
            }
        }

        void discard() {
            synchronized (lock) {
                if (discarded) return;
                discarded = true;
                if (current == this) current = null;
            }
            token.cancel();
        }
    }
}
