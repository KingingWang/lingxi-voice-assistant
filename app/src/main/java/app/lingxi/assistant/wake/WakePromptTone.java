package app.lingxi.assistant.wake;

/** Generates a short, gentle two-note wake acknowledgement without bundled media. */
public final class WakePromptTone {
    static final int SAMPLE_RATE = 48_000;
    static final int DURATION_MS = 480;

    private WakePromptTone() {
    }

    public static byte[] createPcm16Le() {
        short[] samples = new short[SAMPLE_RATE * DURATION_MS / 1_000];
        addNote(samples, 0, 150, 1_046.50, 0.42);
        addNote(samples, 180, 280, 784.00, 0.46);

        byte[] pcm = new byte[samples.length * 2];
        for (int i = 0; i < samples.length; i++) {
            pcm[i * 2] = (byte) (samples[i] & 0xff);
            pcm[i * 2 + 1] = (byte) ((samples[i] >> 8) & 0xff);
        }
        return pcm;
    }

    private static void addNote(
            short[] output, int startMs, int durationMs, double frequency, double amplitude) {
        int start = startMs * SAMPLE_RATE / 1_000;
        int duration = durationMs * SAMPLE_RATE / 1_000;
        for (int i = 0; i < duration && start + i < output.length; i++) {
            double position = (double) i / duration;
            double attack = Math.min(1.0, i / (SAMPLE_RATE * 0.012));
            double release = Math.min(1.0, (duration - i) / (SAMPLE_RATE * 0.045));
            double envelope = attack * release * Math.exp(-2.2 * position);
            double phase = 2.0 * Math.PI * frequency * i / SAMPLE_RATE;
            double tone = (Math.sin(phase) + 0.2 * Math.sin(2.0 * phase)) / 1.2;
            double mixed = output[start + i] + amplitude * envelope * tone * Short.MAX_VALUE;
            output[start + i] = (short) Math.round(
                    Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, mixed)));
        }
    }
}
