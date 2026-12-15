package app.lingxi.assistant.sharjeck;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import app.lingxi.assistant.safety.CommandSafety;

/**
 * Single bridge to Sharjeck. Every command goes through {@link CommandSafety} first; there is
 * deliberately no raw send method, so neither the model nor an MCP tool can bypass the filter.
 *
 * <p>All sends report whether Android actually resolved and accepted the Intent
 * ({@code startService} returned a component), never whether Sharjeck performed the action.
 * An unresolved target counts as "not delivered" so callers can give honest feedback.
 * Command text and spoken answers are never written to logs.
 */
public final class SharjeckClient {
    private static final String TAG = "LingxiSharjeck";

    private final Context context;

    public SharjeckClient(Context context) {
        this.context = context.getApplicationContext();
    }

    /**
     * Sends one natural-language command to Sharjeck for semantic execution.
     *
     * @throws CommandSafety.BlockedCommandException when the command is forbidden
     */
    public boolean execute(String text) {
        CommandSafety.check(text);
        try {
            Intent intent = new Intent();
            intent.setComponent(ComponentName.unflattenFromString(
                    SharjeckCapabilities.COMPONENT_ASR_RESULT));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra(SharjeckCapabilities.EXTRA_ASR_RESULT, text);
            ComponentName started = context.startService(intent);
            if (started == null) {
                Log.w(TAG, "sharjeck command not delivered: service unresolved");
                return false;
            }
            Log.i(TAG, "sharjeck command sent");
            return true;
        } catch (CommandSafety.BlockedCommandException e) {
            throw e;
        } catch (RuntimeException e) {
            Log.w(TAG, "failed to send sharjeck command", e);
            return false;
        }
    }

    /** Speaks one sentence through Sharjeck's public TTS entry. */
    public boolean speak(String text) {
        String sentence = text == null ? "" : text.trim();
        if (sentence.isEmpty()) {
            return false;
        }
        try {
            Intent intent = new Intent(SharjeckCapabilities.SHARJECK_PACKAGE + ".action.play_speech");
            intent.setPackage(SharjeckCapabilities.SHARJECK_PACKAGE);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra(SharjeckCapabilities.EXTRA_SPEECH_TEXT, sentence);
            ComponentName started = context.startService(intent);
            if (started == null) {
                Log.w(TAG, "sharjeck speech not delivered: service unresolved");
                return false;
            }
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "failed to send sharjeck speech", e);
            return false;
        }
    }

    /** Stops Sharjeck's current speech immediately (used when a new wake preempts a task). */
    public boolean stopSpeech() {
        try {
            Intent intent = new Intent();
            intent.setComponent(ComponentName.unflattenFromString(
                    SharjeckCapabilities.COMPONENT_SPEECH));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.putExtra("asr.audio", SharjeckCapabilities.EXTRA_SPEECH_CANCEL);
            ComponentName started = context.startService(intent);
            if (started == null) {
                Log.w(TAG, "sharjeck stop-speech not delivered: service unresolved");
                return false;
            }
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "failed to stop sharjeck speech", e);
            return false;
        }
    }
}
