package app.lingxi.assistant.wake;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import app.lingxi.assistant.MainActivity;
import app.lingxi.assistant.R;
import app.lingxi.assistant.assistant.AssistantController;
import app.lingxi.assistant.feedback.FeedbackEvent;
import app.lingxi.assistant.feedback.FeedbackRuntime;

import com.iflytek.far.device.IDeviceAccess;
import com.iflytek.far.device.IEventListener;
import com.iflytek.far.device.IVoiceCallBack;

/** Keeps the proven stock wake connection and replaces the old direct PCM handoff. */
public final class WakeService extends Service {
    public static final String ACTION_STATUS = "app.lingxi.assistant.action.STATUS";
    public static final String ACTION_TEST_WAKE = "app.lingxi.assistant.action.TEST_WAKE";
    public static final String ACTION_TEST_TEXT = "app.lingxi.assistant.action.TEST_TEXT";
    /** Family-facing microphone check: runs ASR only, never feeds the assistant. */
    public static final String ACTION_TRY_SPEECH = "app.lingxi.assistant.action.TRY_SPEECH";
    public static final String EXTRA_TEXT = "text";

    private static final String TAG = "LingxiAssistant";
    private static final String CHANNEL_ID = "lingxi_assistant";
    private static final int NOTIFICATION_ID = 1001;
    private static final Uri STOCK_WAKE_URI = Uri.parse("content://com.iflytek.smart.voice.far");
    private static final String STOCK_BINDER_KEY = "farVoiceConnector";
    private static final long CONNECT_RETRY_MS = 3_000L;

    private static volatile String status = "原厂唤醒尚未连接";
    private static volatile int wakeCount;
    private static volatile boolean wakeConnected;
    private static volatile Runnable historyReset;

    private volatile boolean running;
    private Handler mainHandler;
    private HandlerThread stockThread;
    private Handler stockHandler;
    private IDeviceAccess stockAccess;
    private IBinder stockBinder;
    private SharjeckSpeechRecognizer recognizer;
    private long recognitionGeneration;
    private int asrRetries;
    private Runnable pendingAsrTimeout;
    private long recognitionDeadline;
    private AudioTrack wakePromptTrack;
    private PowerManager.WakeLock wakeLock;
    private AssistantController assistantController;
    private NetworkGuard networkGuard;

    private final Runnable connectRunnable = this::connectStockWake;
    private final BroadcastReceiver hideFeedback = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            FeedbackRuntime.dismiss();
        }
    };

    private final IEventListener.Stub eventListener = new IEventListener.Stub() {
        @Override public void onEvent(int event, String message, Bundle extras) {
            if (!running || event != 1) return;
            if (stockHandler != null) stockHandler.post(() -> handleStockWake(message));
        }
    };

    private final IVoiceCallBack.Stub voiceCallback = new IVoiceCallBack.Stub() {
        @Override public void onData(byte[] data, int length, int type) {
            // The stock provider must keep recording to emit wake events. Command audio
            // is intentionally left to Sharjeck's SpeechRecognizer so text is interceptable.
        }
    };

    private final IBinder.DeathRecipient stockDeathRecipient = new IBinder.DeathRecipient() {
        @Override public void binderDied() {
            if (stockHandler != null) stockHandler.post(() -> handleStockBinderDeath(stockBinder));
        }
    };

    public static void start(Context context) {
        Intent intent = new Intent(context, WakeService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static String getStatus() {
        return status;
    }

    /** Whether the stock wake provider connection is currently alive. */
    public static boolean isWakeConnected() {
        return wakeConnected;
    }

    /** Family memory reset also invalidates the short-term local read-back source. */
    public static void clearConversationHistory() {
        Runnable reset = historyReset;
        if (reset != null) reset.run();
    }

    @Override public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        startForeground(NOTIFICATION_ID, buildNotification());
        acquireWakeLock();
        mainHandler = new Handler(Looper.getMainLooper());
        FeedbackRuntime.start(this);
        IntentFilter interruptions = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        interruptions.addAction(Intent.ACTION_USER_BACKGROUND);
        registerReceiver(hideFeedback, interruptions);
        assistantController = new AssistantController(this, this::updateStatus,
                FeedbackRuntime.sink());
        historyReset = assistantController::clearHistory;
        networkGuard = new NetworkGuard(this, mainHandler);
        networkGuard.start();
        running = true;
        stockThread = new HandlerThread("stock-lingxi-wake");
        stockThread.start();
        stockHandler = new Handler(stockThread.getLooper());
        stockHandler.post(connectRunnable);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && mainHandler != null) {
            if (ACTION_TEST_WAKE.equals(intent.getAction())) {
                mainHandler.post(() -> beginAssistantWake("test wake", false));
            } else if (ACTION_TEST_TEXT.equals(intent.getAction())) {
                String text = intent.getStringExtra(EXTRA_TEXT);
                mainHandler.post(() -> handleTestText(text));
            } else if (ACTION_TRY_SPEECH.equals(intent.getAction())) {
                mainHandler.post(this::beginSpeechTest);
            }
        }
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public void onDestroy() {
        running = false;
        cancelAsrTimeout();
        destroyRecognizer();
        stopWakePrompt();
        if (assistantController != null) assistantController.close();
        historyReset = null;
        unregisterReceiver(hideFeedback);
        FeedbackRuntime.stop();
        if (networkGuard != null) networkGuard.stop();
        if (stockHandler != null) {
            stockHandler.removeCallbacks(connectRunnable);
            stockHandler.post(this::disconnectStockWake);
            stockThread.quitSafely();
            try {
                stockThread.join(2_000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        } else {
            disconnectStockWake();
        }
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        stopForeground(true);
        super.onDestroy();
    }

    private void connectStockWake() {
        if (!running || stockAccess != null) return;
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(STOCK_WAKE_URI, null, null, null, null);
            if (cursor == null) throw new IllegalStateException("Stock wake provider unavailable");
            Bundle extras = cursor.getExtras();
            IBinder binder = extras != null ? extras.getBinder(STOCK_BINDER_KEY) : null;
            if (binder == null || !binder.pingBinder()) {
                throw new IllegalStateException("Stock wake binder unavailable");
            }
            IDeviceAccess access = IDeviceAccess.Stub.asInterface(binder);
            stockBinder = binder;
            stockAccess = access;
            binder.linkToDeath(stockDeathRecipient, 0);
            access.registerEventListener(eventListener);
            access.startRecord(voiceCallback);
            wakeConnected = true;
            Log.i(TAG, "stock Lingxi provider connected");
            updateStatus("正在监听：你好灵犀 / 灵犀灵犀");
        } catch (Exception e) {
            Log.w(TAG, "failed to connect stock wake provider", e);
            disconnectStockWake();
            updateStatus("等待原厂灵犀唤醒服务");
            scheduleReconnect();
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    private void scheduleReconnect() {
        if (!running || stockHandler == null) return;
        stockHandler.removeCallbacks(connectRunnable);
        stockHandler.postDelayed(connectRunnable, CONNECT_RETRY_MS);
    }

    private void handleStockBinderDeath(IBinder deadBinder) {
        if (!running || deadBinder == null || deadBinder != stockBinder) return;
        disconnectStockWake();
        updateStatus("原厂唤醒服务已断开，正在重连");
        scheduleReconnect();
    }

    private void disconnectStockWake() {
        IDeviceAccess access = stockAccess;
        IBinder binder = stockBinder;
        stockAccess = null;
        stockBinder = null;
        wakeConnected = false;
        if (access != null) {
            try { access.unRegisterEventListener(eventListener); } catch (Exception ignored) { }
            try { access.stopRecord(); } catch (Exception ignored) { }
        }
        if (binder != null) {
            try { binder.unlinkToDeath(stockDeathRecipient, 0); } catch (Exception ignored) { }
        }
    }

    private void handleStockWake(String message) {
        if (!running || mainHandler == null) return;
        mainHandler.post(() -> beginAssistantWake(message, true));
    }

    private void beginAssistantWake(String message, boolean realWake) {
        if (!running) return;
        FeedbackRuntime.dismiss();
        wakeCount++;
        cancelAsrTimeout();
        recognitionDeadline = SystemClock.elapsedRealtime() + AsrPolicy.SESSION_TIMEOUT_MS;
        // The vendor message may contain spoken context; keep only its size in logs.
        Log.i(TAG, "wake accepted; old task preempted; count=" + wakeCount
                + "; messageChars=" + (message == null ? 0 : message.length()));
        destroyRecognizer();
        stopWakePrompt();
        long generation = assistantController.beginWake();
        recognitionGeneration = generation;
        if (realWake) {
            FeedbackRuntime.begin(generation);
            FeedbackRuntime.sink().emit(generation, FeedbackEvent.Type.WAKING, "");
        }
        // Sharjeck temporarily mutes media when listening starts. Start the acknowledgement
        // first, without delaying recognizer startup or the user's ability to speak over it.
        playWakePrompt();
        updateStatus("已唤醒，正在启动夏杰识别");
        asrRetries = 0;
        if (startRecognition(generation, false, realWake)) {
            scheduleAsrTimeout(generation, false);
            if (realWake) assistantController.prefetch(generation);
        }
    }

    /**
     * Starts one recognition attempt for a real wake. Callbacks are gated on the generation,
     * so a newer wake (or a speech test) blocks every late result from this session.
     *
     * @return true when the recognizer was created and the session deadline should run
     */
    private boolean startRecognition(long generation, boolean speechTest, boolean showFeedback) {
        int attempt = asrRetries;
        try {
            recognizer = new SharjeckSpeechRecognizer(this,
                    new SharjeckSpeechRecognizer.Callback() {
                        @Override public void onReady() {
                            if (generation != recognitionGeneration || attempt != asrRetries) return;
                            if (showFeedback) {
                                FeedbackRuntime.sink().emit(generation,
                                        FeedbackEvent.Type.READY, "");
                            }
                            updateStatus(speechTest
                                    ? "试说：请说“今天真好”"
                                    : "请说话（提示音播放时也可以开口）");
                        }

                        @Override public void onBeginning() {
                            // The user may speak over the short acknowledgement. Stopping the
                            // track here makes the ding disappear whenever they answer early.
                            if (generation == recognitionGeneration && attempt == asrRetries && !speechTest) {
                                Log.i(TAG, "speech started; wake prompt continues");
                                if (showFeedback) {
                                    FeedbackRuntime.sink().emit(generation,
                                            FeedbackEvent.Type.LISTENING, "");
                                }
                            }
                        }

                        @Override public void onFinalText(String text) {
                            if (generation != recognitionGeneration || attempt != asrRetries) return;
                            cancelAsrTimeout();
                            destroyRecognizer();
                            stopWakePrompt();
                            if (speechTest) {
                                // Sanitized verdict only: the spoken text stays off status/logs.
                                updateStatus("今天真好".equals(text.replaceAll("[\\s\\p{P}]", ""))
                                        ? "试说成功：语音识别正常"
                                        : "试说：没有听清，请靠近麦克风再说一次");
                                return;
                            }
                            if (text.isEmpty()) {
                                if (showFeedback) {
                                    FeedbackRuntime.sink().emit(generation,
                                            FeedbackEvent.Type.NO_SPEECH, "");
                                }
                                assistantController.recognitionFailed(generation);
                                updateStatus("没有听清，正在监听：你好灵犀 / 灵犀灵犀");
                                return;
                            }
                            Log.i(TAG, "ASR final text accepted; chars=" + text.length());
                            if (showFeedback) {
                                FeedbackRuntime.sink().emit(generation,
                                        FeedbackEvent.Type.ECHO, text);
                            }
                            updateStatus("已听到指令，正在处理");
                            assistantController.handleText(generation, text);
                        }

                        @Override public void onRecognitionError(int error, boolean retryable) {
                            if (generation != recognitionGeneration || attempt != asrRetries) return;
                            cancelAsrTimeout();
                            destroyRecognizer();
                            stopWakePrompt();
                            if (retryable && AsrPolicy.shouldRetry(error, asrRetries)
                                    && SystemClock.elapsedRealtime() < recognitionDeadline) {
                                asrRetries++;
                                Log.i(TAG, "recognition error " + error
                                        + "; controlled retry " + asrRetries);
                                if (!speechTest) {
                                    if (showFeedback) {
                                        FeedbackRuntime.sink().emit(generation,
                                                FeedbackEvent.Type.ASR_RETRY, "");
                                    }
                                    updateStatus("刚才没有听清，正在重新识别");
                                }
                                if (startRecognition(generation, speechTest, showFeedback)) {
                                    scheduleAsrTimeout(generation, speechTest);
                                }
                                return;
                            }
                            if (speechTest) {
                                updateStatus("试说失败：识别服务异常（错误码 " + error + "）");
                                return;
                            }
                            if (showFeedback) {
                                boolean noSpeech = error == AsrPolicy.ERROR_NO_MATCH
                                        || error == AsrPolicy.ERROR_SPEECH_TIMEOUT;
                                FeedbackRuntime.sink().emit(generation,
                                        noSpeech ? FeedbackEvent.Type.NO_SPEECH
                                                : FeedbackEvent.Type.ASR_FAILED, "");
                            }
                            assistantController.recognitionFailed(generation);
                            updateStatus("没有听清，请再叫我一次");
                        }
                    });
            return true;
        } catch (Exception e) {
            Log.e(TAG, "failed to start Sharjeck recognizer", e);
            destroyRecognizer();
            if (speechTest) {
                updateStatus("试说失败：无法启动识别服务");
            } else {
                if (showFeedback) {
                    FeedbackRuntime.sink().emit(generation,
                            FeedbackEvent.Type.ASR_FAILED, "");
                }
                assistantController.recognitionFailed(generation);
                updateStatus("无法启动夏杰识别，正在监听灵犀唤醒");
            }
            return false;
        }
    }

    /** Preempt existing work, but never submit the microphone test as a user command. */
    private void beginSpeechTest() {
        if (!running) return;
        FeedbackRuntime.dismiss();
        cancelAsrTimeout();
        destroyRecognizer();
        stopWakePrompt();
        // Owning a fresh generation blocks callbacks of any previous session, including a
        // half-finished assistant recognition; a later real wake preempts this test the same way.
        long generation = assistantController.beginWake();
        assistantController.finish(generation);
        recognitionGeneration = generation;
        recognitionDeadline = SystemClock.elapsedRealtime() + AsrPolicy.SESSION_TIMEOUT_MS;
        asrRetries = 0;
        updateStatus("试说：请说“今天真好”");
        if (startRecognition(generation, true, false)) {
            scheduleAsrTimeout(generation, true);
        }
    }

    /**
     * Independent application-side deadline: when the vendor service never calls back, the
     * session ends with honest feedback instead of leaving the user waiting forever.
     */
    private void scheduleAsrTimeout(long generation, boolean speechTest) {
        cancelAsrTimeout();
        pendingAsrTimeout = () -> {
            pendingAsrTimeout = null;
            if (!running || generation != recognitionGeneration) return;
            destroyRecognizer();
            stopWakePrompt();
            if (speechTest) {
                updateStatus("试说：没有听清，请靠近麦克风再说一次");
            } else {
                FeedbackRuntime.sink().emit(generation, FeedbackEvent.Type.NO_SPEECH, "");
                assistantController.recognitionFailed(generation);
                updateStatus("没有听清，正在监听：你好灵犀 / 灵犀灵犀");
            }
        };
        mainHandler.postDelayed(pendingAsrTimeout,
                Math.max(0, recognitionDeadline - SystemClock.elapsedRealtime()));
    }

    private void cancelAsrTimeout() {
        if (pendingAsrTimeout != null) {
            mainHandler.removeCallbacks(pendingAsrTimeout);
            pendingAsrTimeout = null;
        }
    }

    private void handleTestText(String text) {
        FeedbackRuntime.dismiss();
        cancelAsrTimeout();
        destroyRecognizer();
        stopWakePrompt();
        long generation = assistantController.beginWake();
        recognitionGeneration = generation;
        if (text == null || text.trim().isEmpty()) {
            assistantController.finish(generation);
            return;
        }
        updateStatus("测试指令已接收，正在处理");
        assistantController.handleText(generation, text.trim());
    }

    private void destroyRecognizer() {
        SharjeckSpeechRecognizer current = recognizer;
        recognizer = null;
        if (current != null) current.cancelAndDestroy();
    }

    private void playWakePrompt() {
        stopWakePrompt();
        try {
            byte[] pcm = WakePromptTone.createPcm16Le();
            AudioTrack track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(WakePromptTone.SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(pcm.length)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();
            track.setNotificationMarkerPosition(
                    WakePromptTone.SAMPLE_RATE * WakePromptTone.DURATION_MS / 1_000);
            track.setPlaybackPositionUpdateListener(
                    new AudioTrack.OnPlaybackPositionUpdateListener() {
                        @Override public void onMarkerReached(AudioTrack ignored) {
                            Log.i(TAG, "wake prompt completed");
                        }

                        @Override public void onPeriodicNotification(AudioTrack ignored) { }
                    }, mainHandler);
            wakePromptTrack = track;
            if (track.write(pcm, 0, pcm.length) == pcm.length) {
                track.play();
                Log.i(TAG, "wake prompt started");
            } else {
                stopWakePrompt();
            }
        } catch (Exception e) {
            Log.w(TAG, "failed to play wake prompt", e);
            stopWakePrompt();
        }
    }

    private void stopWakePrompt() {
        AudioTrack track = wakePromptTrack;
        wakePromptTrack = null;
        if (track == null) return;
        try { track.stop(); } catch (Exception ignored) { }
        track.release();
    }

    private void acquireWakeLock() {
        PowerManager powerManager = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Lingxi:Wake");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, getString(R.string.notification_channel),
                    NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
    }

    private Notification buildNotification() {
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID) : new Notification.Builder(this);
        return builder.setSmallIcon(R.drawable.ic_microphone)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(status)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setShowWhen(false)
                .build();
    }

    private void updateStatus(String newStatus) {
        status = newStatus;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.notify(NOTIFICATION_ID, buildNotification());
        Intent update = new Intent(ACTION_STATUS).setPackage(getPackageName());
        sendBroadcast(update);
        Log.i(TAG, newStatus);
    }
}
