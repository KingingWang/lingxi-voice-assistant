package app.lingxi.assistant.assistant;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

import app.lingxi.assistant.llm.CancelToken;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Plays the validated PCM segments in order without attenuating the assistant audio. */
final class AudioTrackSpeechPlayer implements StreamingSpeech.Player {
    private static final int SAMPLE_RATE = 22_050;
    private final Object lock = new Object();
    private AudioTrack activeTrack;
    private CountDownLatch activeCompletion;

    @Override public boolean play(List<byte[]> segments, CancelToken token) {
        int totalBytes = 0;
        for (byte[] segment : segments) totalBytes += segment.length;
        if (totalBytes <= 0 || totalBytes % 2 != 0) return false;
        int minimum = AudioTrack.getMinBufferSize(SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) return false;
        AudioTrack track = null;
        CountDownLatch completion = new CountDownLatch(1);
        try {
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build())
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(Math.max(minimum, 8192))
                    .build();
            synchronized (lock) {
                activeTrack = track;
                activeCompletion = completion;
            }
            int totalFrames = totalBytes / 2;
            if (track.setNotificationMarkerPosition(totalFrames)
                    != AudioTrack.SUCCESS) return false;
            track.setPlaybackPositionUpdateListener(
                    new AudioTrack.OnPlaybackPositionUpdateListener() {
                        @Override public void onMarkerReached(AudioTrack ignored) {
                            completion.countDown();
                        }

                        @Override public void onPeriodicNotification(AudioTrack ignored) { }
                    });
            token.onAbort(() -> {
                stopActive();
                completion.countDown();
            });
            token.check();
            track.play();
            for (byte[] segment : segments) {
                int offset = 0;
                while (offset < segment.length) {
                    token.check();
                    int written = track.write(segment, offset, segment.length - offset);
                    if (written <= 0) return false;
                    offset += written;
                }
            }
            long playbackMs = totalFrames * 1000L / SAMPLE_RATE + 3000L;
            boolean completed = completion.await(playbackMs, TimeUnit.MILLISECONDS);
            token.check();
            return completed;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (CancelToken.CancelledException cancelled) {
            throw cancelled;
        } catch (RuntimeException unavailable) {
            return false;
        } finally {
            token.clearAbort();
            synchronized (lock) {
                if (activeTrack == track) {
                    activeTrack = null;
                    activeCompletion = null;
                }
            }
            if (track != null) {
                try {
                    track.stop();
                } catch (RuntimeException ignored) {
                }
                track.release();
            }
        }
    }

    @Override public void cancel() {
        CountDownLatch completion;
        synchronized (lock) {
            completion = activeCompletion;
        }
        stopActive();
        if (completion != null) completion.countDown();
    }

    private void stopActive() {
        AudioTrack track;
        synchronized (lock) {
            track = activeTrack;
        }
        if (track != null) {
            try {
                track.stop();
            } catch (RuntimeException ignored) {
            }
        }
    }
}
