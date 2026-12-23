package dev.tanner.jizhu;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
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
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.zip.ZipInputStream;

final class Dictation {
    static final String MODEL = BuildConfig.VOICE_MODEL;
    static final String VERSION = BuildConfig.VOICE_VERSION;
    private static final int RATE = 16_000;
    private static final int MAX_BYTES = RATE * 2 * 90;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final ModelCache<Model> modelCache = new ModelCache<>(worker,
            error -> Log.e("Jizhu", "Failed to close cached dictation model", error));
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean stopping;
    private boolean cancelled;

    record Result(String text, long started, long finished) {}

    @FunctionalInterface
    interface ModelLoader<T> {
        T load() throws IOException;
    }

    static final class ModelCache<T extends AutoCloseable> {
        private final Executor executor;
        private final Consumer<Throwable> onCloseError;
        private T cached;

        ModelCache(Executor executor, Consumer<Throwable> onCloseError) {
            this.executor = executor;
            this.onCloseError = onCloseError;
        }

        T getOrLoad(ModelLoader<T> loader) throws IOException {
            if (cached == null) cached = loader.load();
            return cached;
        }

        void release() {
            executor.execute(this::closeCached);
        }

        private void closeCached() {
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

    static void releaseModel() {
        modelCache.release();
    }

    void start(Context context, Consumer<String> preview, Consumer<Result> complete, Runnable failed) {
        worker.execute(() -> {
            if (stopping) return;
            try {
                Model model = load(context);
                if (stopping) return;
                try (Recognizer recognizer = new Recognizer(model, RATE)) {
                    if (stopping) return;
                    if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        throw new IOException("Microphone permission revoked");
                    }
                    int channel = AudioFormat.CHANNEL_IN_MONO;
                    int encoding = AudioFormat.ENCODING_PCM_16BIT;
                    int size = AudioRecord.getMinBufferSize(RATE, channel, encoding);
                    if (size <= 0) throw new IOException("Unsupported microphone format");
                    AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
                            RATE, channel, encoding, Math.max(size * 2, RATE));
                    try {
                        if (stopping) return;
                        mic.startRecording();
                        if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                            throw new IOException("Microphone unavailable");
                        }
                        long started = System.currentTimeMillis();
                        post(() -> preview.accept("正在听…"));
                        String text = decode(recognizer, mic, partial -> post(() -> preview.accept(partial)));
                        var result = new Result(text, started, System.currentTimeMillis());
                        post(() -> complete.accept(result));
                    } finally {
                        mic.release();
                    }
                }
            } catch (IOException | RuntimeException | JSONException | LinkageError error) {
                Log.e("Jizhu", "Dictation failed", error);
                post(failed);
            }
        });
    }

    void finish() { stopping = true; }

    void cancel() {
        cancelled = true;
        stopping = true;
    }

    private void post(Runnable action) {
        main.post(() -> {
            if (!cancelled) action.run();
        });
    }

    private String decode(Recognizer recognizer, AudioRecord mic, Consumer<String> onPartial)
            throws IOException, JSONException {
        byte[] frame = new byte[3200];
        StringBuilder confirmed = new StringBuilder();
        String last = "";
        for (int total = 0; !stopping && total < MAX_BYTES;) {
            int count = mic.read(frame, 0, frame.length);
            if (count <= 0) throw new IOException("Failed to read PCM");
            total += count;
            String partial;
            if (recognizer.acceptWaveForm(frame, count)) {
                confirmed.append(transcript(recognizer.getResult(), "text"));
                partial = confirmed.toString();
            } else {
                partial = confirmed + transcript(recognizer.getPartialResult(), "partial");
            }
            if (!partial.isEmpty() && !partial.equals(last)) onPartial.accept(partial);
            last = partial;
        }
        return confirmed + transcript(recognizer.getFinalResult(), "text");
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
                    if (!file.startsWith(folder)) throw new IOException("Invalid model archive");
                    if (entry.isDirectory()) continue;
                    Files.createDirectories(file.getParent());
                    Files.copy(zip, file, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            Files.createFile(ready);
        }
        return new Model(folder.toString());
    }
}
