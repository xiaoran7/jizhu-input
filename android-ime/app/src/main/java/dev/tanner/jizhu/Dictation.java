package dev.tanner.jizhu;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.BufferedInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

final class Dictation {
    static final String MODEL = BuildConfig.VOICE_MODEL;
    static final String VERSION = BuildConfig.VOICE_VERSION;
    static final long IDLE_RELEASE_MS = TimeUnit.MINUTES.toMillis(3);
    private static final int RATE = 16_000;
    static final int BYTES_PER_SECOND = RATE * 2;
    static final int MAX_DURATION_SECONDS = 90;
    static final int MAX_BYTES = BYTES_PER_SECOND * MAX_DURATION_SECONDS;
    static final int FRAME_BYTES = 3200;
    static final long PROGRESS_INTERVAL_MS = 100L;
    private static final double RMS_FLOOR_DB = -50.0;
    private static final double RMS_CEIL_DB = -6.0;
    private static final ScheduledExecutorService worker = newWorker();
    private static final ModelCache<Model> modelCache = new ModelCache<>(worker, IDLE_RELEASE_MS,
            error -> Log.e("Jizhu", "Failed to close cached dictation model", error));
    private final Consumer<Runnable> uiDispatcher;
    private volatile boolean stopping;
    private volatile boolean cancelled;
    private volatile boolean focusLost;
    private volatile boolean userFinished;

    Dictation() {
        Handler main = new Handler(Looper.getMainLooper());
        this.uiDispatcher = main::post;
    }

    Dictation(Consumer<Runnable> uiDispatcher) {
        this.uiDispatcher = uiDispatcher;
    }

    enum StopReason {
        USER_FINISHED,
        TIME_LIMIT_REACHED,
        AUDIO_FOCUS_LOST
    }

    record Progress(float level, long elapsedMs) {}

    record Result(String text, long started, long finished, StopReason stopReason) {
        Result {
            if (stopReason == null) stopReason = StopReason.USER_FINISHED;
        }

        Result(String text, long started, long finished) {
            this(text, started, finished, StopReason.USER_FINISHED);
        }
    }

    enum FailureReason {
        PERMISSION_DENIED,
        MICROPHONE_UNAVAILABLE,
        AUDIO_READ_FAILED,
        AUDIO_INTERRUPTED,
        MODEL_LOAD_FAILED,
        STORAGE_FAILED,
        EMPTY_SPEECH,
        TIME_LIMIT_EMPTY,
        DECODING_FAILED,
        UNKNOWN
    }

    static final class FailureException extends IOException {
        final FailureReason reason;

        FailureException(FailureReason reason, String message) {
            super(message);
            this.reason = reason;
        }

        FailureException(FailureReason reason, String message, Throwable cause) {
            super(message, cause);
            this.reason = reason;
        }
    }

    static FailureReason classifyFailure(Throwable error) {
        if (error instanceof FailureException failure) return failure.reason;
        if (error instanceof SecurityException) return FailureReason.PERMISSION_DENIED;
        if (error instanceof JSONException) return FailureReason.DECODING_FAILED;
        if (error instanceof ZipException || error instanceof LinkageError) return FailureReason.MODEL_LOAD_FAILED;
        if (error instanceof IOException) return FailureReason.STORAGE_FAILED;
        return FailureReason.UNKNOWN;
    }

    @FunctionalInterface
    interface ModelLoader<T> {
        T load() throws IOException;
    }

    interface IdleScheduler {
        void execute(Runnable task);
        Runnable schedule(Runnable task, long delayMs);
    }

    @FunctionalInterface
    interface RecordingRunner {
        Result run() throws IOException, JSONException;
    }

    interface PcmReader {
        int read(byte[] buffer, int offset, int length);
    }

    interface SpeechDecoder {
        boolean acceptWaveForm(byte[] data, int length);
        String getResult();
        String getPartialResult();
        String getFinalResult();
    }

    record DecodedResult(String text, StopReason stopReason) {}

    interface AudioFocusClient {
        int request(AudioManager.OnAudioFocusChangeListener listener);
        void abandon();
    }

    static final class AudioFocusSession implements AutoCloseable {
        private final AudioFocusClient client;
        private final Runnable onFocusLost;
        private final BiConsumer<String, Throwable> onWarning;
        private final AtomicBoolean abandoned = new AtomicBoolean();
        private volatile boolean closed;
        private boolean granted;

        private AudioFocusSession(AudioFocusClient client, Runnable onFocusLost,
                BiConsumer<String, Throwable> onWarning) {
            this.client = client;
            this.onFocusLost = onFocusLost;
            this.onWarning = onWarning;
        }

        static AudioFocusSession acquire(Context context, Runnable onFocusLost) {
            return acquire(androidClient(context), onFocusLost, AudioFocusSession::logWarning);
        }

        static AudioFocusClient androidClient(Context context) {
            AudioManager manager = context.getSystemService(AudioManager.class);
            return manager == null ? null : androidAudioFocusClient(manager);
        }

        static void logWarning(String message, Throwable error) {
            if (error == null) Log.w("Jizhu", message);
            else Log.w("Jizhu", message, error);
        }

        static AudioFocusSession acquire(AudioFocusClient client, Runnable onFocusLost,
                BiConsumer<String, Throwable> onWarning) {
            AudioFocusSession session = new AudioFocusSession(client, onFocusLost, onWarning);
            session.request();
            return session;
        }

        boolean isGranted() {
            return granted;
        }

        private void request() {
            if (client == null) {
                warn("AudioManager unavailable; starting dictation without audio focus", null);
                return;
            }
            int result;
            try {
                result = client.request(this::onFocusChange);
            } catch (RuntimeException error) {
                warn("Failed to request dictation audio focus", error);
                return;
            }
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                granted = true;
            } else {
                warn("Dictation audio focus request denied: " + result, null);
            }
        }

        private void onFocusChange(int focusChange) {
            if (closed) return;
            if ((focusChange == AudioManager.AUDIOFOCUS_LOSS
                    || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                    && onFocusLost != null) {
                onFocusLost.run();
            }
        }

        @Override public void close() {
            closed = true;
            if (!granted || client == null || !abandoned.compareAndSet(false, true)) return;
            try {
                client.abandon();
            } catch (RuntimeException error) {
                warn("Failed to abandon dictation audio focus", error);
            }
        }

        private void warn(String message, Throwable error) {
            if (onWarning != null) onWarning.accept(message, error);
        }

        private static AudioFocusClient androidAudioFocusClient(AudioManager manager) {
            return new AudioFocusClient() {
                private AudioFocusRequest request;

                @Override public int request(AudioManager.OnAudioFocusChangeListener listener) {
                    AudioAttributes attributes = new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build();
                    request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                            .setAudioAttributes(attributes)
                            .setOnAudioFocusChangeListener(listener)
                            .build();
                    return manager.requestAudioFocus(request);
                }

                @Override public void abandon() {
                    AudioFocusRequest active = request;
                    request = null;
                    if (active != null) {
                        manager.abandonAudioFocusRequest(active);
                    }
                }
            };
        }
    }

    static final class ModelCache<T extends AutoCloseable> {
        private final IdleScheduler scheduler;
        private final long idleTimeoutMs;
        private final Consumer<Throwable> onCloseError;
        private T cached;
        private Runnable cancelIdle;
        private long idleGeneration;

        ModelCache(ScheduledExecutorService executor, long idleTimeoutMs, Consumer<Throwable> onCloseError) {
            this(new IdleScheduler() {
                @Override public void execute(Runnable task) {
                    executor.execute(task);
                }

                @Override public Runnable schedule(Runnable task, long delayMs) {
                    ScheduledFuture<?> future = executor.schedule(task, delayMs, TimeUnit.MILLISECONDS);
                    return () -> future.cancel(false);
                }
            }, idleTimeoutMs, onCloseError);
        }

        ModelCache(IdleScheduler scheduler, long idleTimeoutMs, Consumer<Throwable> onCloseError) {
            this.scheduler = scheduler;
            this.idleTimeoutMs = idleTimeoutMs;
            this.onCloseError = onCloseError;
        }

        T getOrLoad(ModelLoader<T> loader) throws IOException {
            cancelIdleRelease();
            if (cached == null) cached = loader.load();
            return cached;
        }

        void cancelIdleRelease() {
            idleGeneration++;
            if (cancelIdle != null) {
                cancelIdle.run();
                cancelIdle = null;
            }
        }

        void scheduleIdleRelease() {
            cancelIdleRelease();
            if (cached == null || idleTimeoutMs <= 0) return;
            long expected = idleGeneration;
            cancelIdle = scheduler.schedule(() -> {
                if (idleGeneration == expected) closeCached();
            }, idleTimeoutMs);
        }

        void release() {
            scheduler.execute(this::closeCached);
        }

        private void closeCached() {
            cancelIdleRelease();
            T model = cached;
            cached = null;
            if (model == null) return;
            try {
                model.close();
            } catch (Exception | LinkageError error) {
                onCloseError.accept(error);
            }
        }
    }

    private static ScheduledExecutorService newWorker() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1);
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    static void releaseModel() {
        modelCache.release();
    }

    void start(Context context, Consumer<String> preview, Consumer<Result> complete, Consumer<FailureReason> failed) {
        start(context, preview, null, complete, failed);
    }

    void start(Context context, Consumer<String> preview, Consumer<Progress> progress,
               Consumer<Result> complete, Consumer<FailureReason> failed) {
        worker.execute(() -> {
            if (stopBeforeRecording(complete, failed)) return;
            try {
                Model model = load(context);
                if (stopBeforeRecording(complete, failed)) return;
                Recognizer recognizer;
                try {
                    recognizer = new Recognizer(model, RATE);
                } catch (IOException | RuntimeException | LinkageError error) {
                    throw new FailureException(FailureReason.DECODING_FAILED, "Cannot create recognizer", error);
                }
                try (recognizer) {
                    if (stopBeforeRecording(complete, failed)) return;
                    if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        throw new FailureException(FailureReason.PERMISSION_DENIED, "Microphone permission revoked");
                    }
                    int channel = AudioFormat.CHANNEL_IN_MONO;
                    int encoding = AudioFormat.ENCODING_PCM_16BIT;
                    int size = AudioRecord.getMinBufferSize(RATE, channel, encoding);
                    if (size <= 0) {
                        throw new FailureException(FailureReason.MICROPHONE_UNAVAILABLE, "Unsupported microphone format");
                    }
                    AudioRecord mic;
                    try {
                        mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                                RATE, channel, encoding, Math.max(size * 2, RATE));
                    } catch (SecurityException error) {
                        throw new FailureException(FailureReason.PERMISSION_DENIED, "Microphone permission denied", error);
                    } catch (IllegalArgumentException error) {
                        throw new FailureException(FailureReason.MICROPHONE_UNAVAILABLE, "Unsupported microphone format", error);
                    }
                    boolean micHandled = false;
                    try {
                        if (stopBeforeRecording(complete, failed)) return;
                        if (mic.getState() != AudioRecord.STATE_INITIALIZED) {
                            throw new FailureException(FailureReason.MICROPHONE_UNAVAILABLE, "Microphone unavailable");
                        }
                        AudioFocusClient focusClient = AudioFocusSession.androidClient(context);
                        micHandled = true;
                        runWithAudioFocus(
                                focusClient,
                                AudioFocusSession::logWarning,
                                () -> {
                                    try {
                                        mic.startRecording();
                                    } catch (SecurityException error) {
                                        throw new FailureException(FailureReason.PERMISSION_DENIED, "Microphone permission denied", error);
                                    } catch (IllegalStateException error) {
                                        throw new FailureException(FailureReason.MICROPHONE_UNAVAILABLE, "Microphone unavailable", error);
                                    }
                                    if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                                        throw new FailureException(FailureReason.MICROPHONE_UNAVAILABLE, "Microphone unavailable");
                                    }
                                    long started = System.currentTimeMillis();
                                    post(() -> preview.accept("正在听…"));
                                    DecodedResult decoded = decode(
                                            recognizer,
                                            mic,
                                            partial -> post(() -> preview.accept(partial)),
                                            progress == null ? null : update -> post(() -> progress.accept(update)));
                                    return new Result(decoded.text(), started, System.currentTimeMillis(), decoded.stopReason());
                                },
                                mic::release,
                                complete,
                                failed);
                    } finally {
                        if (!micHandled) mic.release();
                    }
                }
            } catch (IOException | RuntimeException | JSONException | LinkageError error) {
                Log.e("Jizhu", "Dictation failed", error);
                FailureReason reason = classifyFailure(error);
                post(() -> failed.accept(reason));
            } finally {
                modelCache.scheduleIdleRelease();
            }
        });
    }

    void runWithAudioFocus(
            AudioFocusClient focusClient,
            BiConsumer<String, Throwable> onWarning,
            RecordingRunner record,
            Runnable releaseMic,
            Consumer<Result> complete,
            Consumer<FailureReason> failed) throws IOException, JSONException {
        AudioFocusSession focus = null;
        try {
            if (stopBeforeRecording(complete, failed)) return;
            focus = AudioFocusSession.acquire(focusClient, this::onFocusLost, onWarning);
            if (stopBeforeRecording(complete, failed)) return;
            Result result = record.run();
            if (focusLost && result.stopReason() != StopReason.AUDIO_FOCUS_LOST) {
                result = new Result(result.text(), result.started(), result.finished(), StopReason.AUDIO_FOCUS_LOST);
            }
            Result finalResult = result;
            post(() -> complete.accept(finalResult));
        } finally {
            try {
                releaseMic.run();
            } finally {
                if (focus != null) focus.close();
            }
        }
    }

    private boolean stopBeforeRecording(Consumer<Result> complete, Consumer<FailureReason> failed) {
        if (!stopping) return false;
        if (!cancelled) {
            if (focusLost) {
                post(() -> failed.accept(FailureReason.MICROPHONE_UNAVAILABLE));
            } else {
                long now = System.currentTimeMillis();
                post(() -> complete.accept(new Result("", now, now, StopReason.USER_FINISHED)));
            }
        }
        return true;
    }

    void onFocusLost() {
        focusLost = true;
        stopping = true;
    }

    void finish() {
        userFinished = true;
        stopping = true;
    }

    void cancel() {
        cancelled = true;
        stopping = true;
    }

    private void post(Runnable action) {
        uiDispatcher.accept(() -> {
            if (!cancelled) action.run();
        });
    }

    private DecodedResult decode(Recognizer recognizer, AudioRecord mic,
                                 Consumer<String> onPartial, Consumer<Progress> onProgress)
            throws IOException, JSONException {
        return decodeFrames(
                mic::read,
                new SpeechDecoder() {
                    @Override public boolean acceptWaveForm(byte[] data, int length) {
                        return recognizer.acceptWaveForm(data, length);
                    }

                    @Override public String getResult() {
                        return recognizer.getResult();
                    }

                    @Override public String getPartialResult() {
                        return recognizer.getPartialResult();
                    }

                    @Override public String getFinalResult() {
                        return recognizer.getFinalResult();
                    }
                },
                onPartial,
                onProgress);
    }

    DecodedResult decodeFrames(PcmReader reader, SpeechDecoder decoder,
                               Consumer<String> onPartial, Consumer<Progress> onProgress)
            throws IOException, JSONException {
        byte[] frame = new byte[FRAME_BYTES];
        StringBuilder confirmed = new StringBuilder();
        String last = "";
        int total = 0;
        long lastProgressMs = -PROGRESS_INTERVAL_MS;
        while (!stopping && total < MAX_BYTES) {
            int count = reader.read(frame, 0, frame.length);
            if (count <= 0) throw new FailureException(FailureReason.AUDIO_READ_FAILED, "Failed to read PCM");
            total += count;
            long elapsedMs = elapsedMillisForBytes(total);
            if (onProgress != null && (elapsedMs - lastProgressMs >= PROGRESS_INTERVAL_MS || total >= MAX_BYTES)) {
                lastProgressMs = elapsedMs;
                onProgress.accept(new Progress(normalizedRms(frame, count), elapsedMs));
            }
            String partial;
            if (decoder.acceptWaveForm(frame, count)) {
                confirmed.append(transcript(decoder.getResult(), "text"));
                partial = confirmed.toString();
            } else {
                partial = confirmed + transcript(decoder.getPartialResult(), "partial");
            }
            if (!partial.isEmpty() && !partial.equals(last) && onPartial != null) onPartial.accept(partial);
            last = partial;
        }
        StopReason stopReason;
        if (focusLost) {
            stopReason = StopReason.AUDIO_FOCUS_LOST;
        } else if (!userFinished && total >= MAX_BYTES) {
            stopReason = StopReason.TIME_LIMIT_REACHED;
        } else {
            stopReason = StopReason.USER_FINISHED;
        }
        String text = confirmed + transcript(decoder.getFinalResult(), "text");
        return new DecodedResult(text, stopReason);
    }

    static float normalizedRms(byte[] pcm16le, int byteCount) {
        if (pcm16le == null || byteCount <= 1) return 0f;
        int limit = Math.min(pcm16le.length, byteCount) & ~1;
        int samples = limit / 2;
        if (samples <= 0) return 0f;
        double sumSquares = 0.0;
        for (int i = 0; i < limit; i += 2) {
            int sample = (pcm16le[i] & 0xff) | (pcm16le[i + 1] << 8);
            sumSquares += (double) sample * sample;
        }
        double rms = Math.sqrt(sumSquares / samples) / 32768.0;
        if (rms <= 0.0) return 0f;
        double db = 20.0 * Math.log10(rms);
        if (db <= RMS_FLOOR_DB) return 0f;
        if (db >= RMS_CEIL_DB) return 1f;
        return (float) ((db - RMS_FLOOR_DB) / (RMS_CEIL_DB - RMS_FLOOR_DB));
    }

    static long elapsedMillisForBytes(long totalBytes) {
        if (totalBytes <= 0L) return 0L;
        return (totalBytes * 1000L) / BYTES_PER_SECOND;
    }

    private static String transcript(String json, String key) throws JSONException {
        return new JSONObject(json).getString(key).replace(" ", "");
    }

    private static Model load(Context context) throws IOException {
        return modelCache.getOrLoad(() -> loadFromDisk(context));
    }

    private static Model loadFromDisk(Context context) throws IOException {
        String name = MODEL + "-" + VERSION;
        Path root = context.getFilesDir().toPath();
        Path folder = root.resolve(name);
        Path ready = folder.resolve(".ready");
        if (!Files.exists(ready)) {
            try (var zip = new ZipInputStream(new BufferedInputStream(context.getAssets().open(name + ".zip")))) {
                for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                    Path file = root.resolve(entry.getName()).normalize();
                    if (!file.startsWith(folder)) {
                        throw new FailureException(FailureReason.MODEL_LOAD_FAILED, "Invalid model archive");
                    }
                    if (entry.isDirectory()) continue;
                    Files.createDirectories(file.getParent());
                    Files.copy(zip, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (FailureException error) {
                throw error;
            } catch (FileNotFoundException | ZipException error) {
                throw new FailureException(FailureReason.MODEL_LOAD_FAILED, "Invalid model archive", error);
            } catch (IOException error) {
                throw new FailureException(FailureReason.STORAGE_FAILED, "Failed to extract voice model", error);
            }
            try {
                Files.createFile(ready);
            } catch (IOException error) {
                throw new FailureException(FailureReason.STORAGE_FAILED, "Failed to mark model ready", error);
            }
        }
        try {
            return new Model(folder.toString());
        } catch (IOException | RuntimeException | LinkageError error) {
            throw new FailureException(FailureReason.MODEL_LOAD_FAILED, "Failed to initialize voice model", error);
        }
    }
}
