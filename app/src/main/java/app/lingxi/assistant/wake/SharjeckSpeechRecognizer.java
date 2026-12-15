package app.lingxi.assistant.wake;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;

/** Thin lifecycle wrapper around the box's default Sharjeck recognition service. */
final class SharjeckSpeechRecognizer implements RecognitionListener {
    interface Callback {
        void onReady();
        void onBeginning();
        void onFinalText(String text);
        void onRecognitionError(int error, boolean retryable);
    }

    private final Callback callback;
    private SpeechRecognizer recognizer;
    private boolean active = true;

    SharjeckSpeechRecognizer(Context context, Callback callback) {
        this.callback = callback;
        recognizer = SpeechRecognizer.createSpeechRecognizer(context);
        recognizer.setRecognitionListener(this);
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        recognizer.startListening(intent);
    }

    void cancelAndDestroy() {
        active = false;
        SpeechRecognizer current = recognizer;
        recognizer = null;
        if (current != null) {
            current.setRecognitionListener(null);
            current.cancel();
            current.destroy();
        }
    }

    @Override
    public void onReadyForSpeech(Bundle params) {
        if (active) callback.onReady();
    }

    @Override
    public void onBeginningOfSpeech() {
        if (active) callback.onBeginning();
    }

    @Override
    public void onResults(Bundle results) {
        if (!active) return;
        ArrayList<String> texts = results != null
                ? results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) : null;
        String text = texts != null && !texts.isEmpty() ? texts.get(0) : "";
        callback.onFinalText(text == null ? "" : text.trim());
    }

    @Override
    public void onError(int error) {
        if (!active) return;
        boolean retryable = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                || error == SpeechRecognizer.ERROR_SERVER
                || error == SpeechRecognizer.ERROR_AUDIO;
        callback.onRecognitionError(error, retryable);
    }

    @Override public void onRmsChanged(float rmsdB) { }
    @Override public void onBufferReceived(byte[] buffer) { }
    @Override public void onEndOfSpeech() { }
    @Override public void onPartialResults(Bundle partialResults) { }
    @Override public void onEvent(int eventType, Bundle params) { }
}
