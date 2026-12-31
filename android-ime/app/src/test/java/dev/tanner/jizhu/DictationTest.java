package dev.tanner.jizhu;

import android.content.ComponentCallbacks2;
import android.media.AudioManager;

import org.json.JSONException;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipException;

import static org.junit.Assert.*;

public class DictationTest {
    private static final class FakeModel implements AutoCloseable {
        final int id;
        final Runnable onClose;
        int closeCount;

        FakeModel(int id) {
            this(id, null);
        }

        FakeModel(int id, Runnable onClose) {
            this.id = id;
            this.onClose = onClose;
        }

        @Override public void close() {
            closeCount++;
            if (onClose != null) onClose.run();
        }
    }

    private static final class ScheduledTask {
        final Runnable task;
        final long delayMs;
        boolean cancelled;

        ScheduledTask(Runnable task, long delayMs) {
            this.task = task;
            this.delayMs = delayMs;
        }
    }

    private static final class FakeScheduler implements Dictation.IdleScheduler {
        final List<ScheduledTask> scheduled = new ArrayList<>();

        @Override public void execute(Runnable task) {
            task.run();
        }

        @Override public Runnable schedule(Runnable task, long delayMs) {
            var entry = new ScheduledTask(task, delayMs);
            scheduled.add(entry);
            return () -> entry.cancelled = true;
        }
    }

    private static final class FakeAudioFocusClient implements Dictation.AudioFocusClient {
        int requestResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        RuntimeException requestError;
        RuntimeException abandonError;
        java.util.function.Consumer<AudioManager.OnAudioFocusChangeListener> onRequest;
        int requestCount;
        int abandonCount;
        AudioManager.OnAudioFocusChangeListener listener;

        @Override public int request(AudioManager.OnAudioFocusChangeListener listener) {
            requestCount++;
            this.listener = listener;
            if (onRequest != null) onRequest.accept(listener);
            if (requestError != null) throw requestError;
            return requestResult;
        }

        @Override public void abandon() {
            abandonCount++;
            if (abandonError != null) throw abandonError;
        }
    }

    @Test public void cachesLoadedModelAcrossRepeatedSessions() throws Exception {
        var loads = new AtomicInteger();
        var cache = new Dictation.ModelCache<FakeModel>(new FakeScheduler(), Dictation.IDLE_RELEASE_MS,
                error -> fail("Unexpected close error: " + error));

        FakeModel first = cache.getOrLoad(() -> new FakeModel(loads.incrementAndGet()));
        FakeModel second = cache.getOrLoad(() -> new FakeModel(loads.incrementAndGet()));
        FakeModel third = cache.getOrLoad(() -> new FakeModel(loads.incrementAndGet()));

        assertEquals(1, loads.get());
        assertSame(first, second);
        assertSame(first, third);
        assertEquals(0, first.closeCount);
    }

    @Test public void releaseClosesCachedModelAndSubsequentSessionReloads() throws Exception {
        var loads = new AtomicInteger();
        var cache = new Dictation.ModelCache<FakeModel>(new FakeScheduler(), Dictation.IDLE_RELEASE_MS,
                error -> fail("Unexpected close error: " + error));

        // Releasing before any load is a safe no-op.
        cache.release();

        FakeModel first = cache.getOrLoad(() -> new FakeModel(loads.incrementAndGet()));
        assertEquals(1, loads.get());
        assertEquals(0, first.closeCount);

        cache.release();
        assertEquals(1, first.closeCount);

        // Repeated release does not double-close.
        cache.release();
        assertEquals(1, first.closeCount);

        FakeModel second = cache.getOrLoad(() -> new FakeModel(loads.incrementAndGet()));
        assertEquals(2, loads.get());
        assertNotSame(first, second);
        assertEquals(0, second.closeCount);
    }

    @Test public void loadFailuresLeaveCacheEmptyForRetry() throws Exception {
        var attempts = new AtomicInteger();
        var cache = new Dictation.ModelCache<FakeModel>(new FakeScheduler(), Dictation.IDLE_RELEASE_MS,
                error -> fail("Unexpected close error: " + error));

        try {
            cache.getOrLoad(() -> {
                attempts.incrementAndGet();
                throw new IOException("corrupt zip");
            });
            fail("Expected IOException");
        } catch (IOException expected) {
            assertEquals("corrupt zip", expected.getMessage());
        }

        try {
            cache.getOrLoad(() -> {
                attempts.incrementAndGet();
                throw new RuntimeException("native init failed");
            });
            fail("Expected RuntimeException");
        } catch (RuntimeException expected) {
            assertEquals("native init failed", expected.getMessage());
        }

        try {
            cache.getOrLoad(() -> {
                attempts.incrementAndGet();
                throw new UnsatisfiedLinkError("missing libvosk");
            });
            fail("Expected UnsatisfiedLinkError");
        } catch (LinkageError expected) {
            assertEquals("missing libvosk", expected.getMessage());
        }

        FakeModel recovered = cache.getOrLoad(() -> new FakeModel(attempts.incrementAndGet()));
        assertEquals(4, attempts.get());
        assertEquals(4, recovered.id);
        assertSame(recovered, cache.getOrLoad(() -> new FakeModel(attempts.incrementAndGet())));
        assertEquals(4, attempts.get());
    }

    @Test public void releaseRunsAfterActiveSessionClosesRecognizer() throws Exception {
        ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
        try {
            var events = new ArrayList<String>();
            var sessionRunning = new CountDownLatch(1);
            var allowFinish = new CountDownLatch(1);
            var released = new CountDownLatch(1);
            var cache = new Dictation.ModelCache<FakeModel>(worker, Dictation.IDLE_RELEASE_MS,
                    error -> fail("Unexpected close error: " + error));

            Future<?> session = worker.submit(() -> {
                try {
                    FakeModel model = cache.getOrLoad(() -> {
                        events.add("model-load");
                        return new FakeModel(1, () -> {
                            events.add("model-close");
                            released.countDown();
                        });
                    });
                    assertEquals(1, model.id);
                    events.add("recognizer-open");
                    sessionRunning.countDown();
                    assertTrue(allowFinish.await(5, TimeUnit.SECONDS));
                    events.add("recognizer-close");
                } catch (Exception e) {
                    throw new AssertionError(e);
                } finally {
                    cache.scheduleIdleRelease();
                }
            });

            assertTrue(sessionRunning.await(5, TimeUnit.SECONDS));
            // Simulate onTrimMemory firing mid-dictation.
            cache.release();
            assertFalse("Model must not close while active session holds recognizer",
                    released.await(50, TimeUnit.MILLISECONDS));

            allowFinish.countDown();
            session.get(5, TimeUnit.SECONDS);
            assertTrue(released.await(5, TimeUnit.SECONDS));

            assertEquals(List.of("model-load", "recognizer-open", "recognizer-close", "model-close"), events);
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void closeFailureStillClearsCacheForReload() throws Exception {
        var errors = new ArrayList<Throwable>();
        var loads = new AtomicInteger();
        var cache = new Dictation.ModelCache<FakeModel>(new FakeScheduler(), Dictation.IDLE_RELEASE_MS, errors::add);

        FakeModel broken = cache.getOrLoad(() -> new FakeModel(loads.incrementAndGet(), () -> {
            throw new RuntimeException("close boom");
        }));
        cache.release();

        assertEquals(1, broken.closeCount);
        assertEquals(1, errors.size());
        assertEquals("close boom", errors.get(0).getMessage());

        FakeModel fresh = cache.getOrLoad(() -> new FakeModel(loads.incrementAndGet()));
        assertEquals(2, loads.get());
        assertNotSame(broken, fresh);
    }

    @Test public void idleTimeoutReleasesCachedModelAndNextSessionReloads() throws Exception {
        var scheduler = new FakeScheduler();
        var loads = new AtomicInteger();
        var cache = new Dictation.ModelCache<FakeModel>(scheduler, Dictation.IDLE_RELEASE_MS,
                error -> fail("Unexpected close error: " + error));

        FakeModel first = cache.getOrLoad(() -> new FakeModel(loads.incrementAndGet()));
        cache.scheduleIdleRelease();

        assertEquals(1, scheduler.scheduled.size());
        assertEquals(Dictation.IDLE_RELEASE_MS, scheduler.scheduled.get(0).delayMs);
        assertFalse(scheduler.scheduled.get(0).cancelled);
        assertEquals(0, first.closeCount);

        scheduler.scheduled.get(0).task.run();
        assertEquals(1, first.closeCount);

        FakeModel second = cache.getOrLoad(() -> new FakeModel(loads.incrementAndGet()));
        assertEquals(2, loads.get());
        assertNotSame(first, second);
        assertEquals(0, second.closeCount);
    }

    @Test public void startingNewSessionCancelsPendingIdleRelease() throws Exception {
        var scheduler = new FakeScheduler();
        var loads = new AtomicInteger();
        var cache = new Dictation.ModelCache<FakeModel>(scheduler, Dictation.IDLE_RELEASE_MS,
                error -> fail("Unexpected close error: " + error));

        FakeModel first = cache.getOrLoad(() -> new FakeModel(loads.incrementAndGet()));
        cache.scheduleIdleRelease();
        assertEquals(1, scheduler.scheduled.size());

        // Next dictation starts before idle timeout elapses.
        FakeModel reused = cache.getOrLoad(() -> new FakeModel(loads.incrementAndGet()));
        assertSame(first, reused);
        assertEquals(1, loads.get());
        assertTrue(scheduler.scheduled.get(0).cancelled);

        // Even if the stale timer callback had already been queued before cancel, generation guard ignores it.
        scheduler.scheduled.get(0).task.run();
        assertEquals(0, first.closeCount);

        // When the second session finishes, a fresh idle timer is scheduled and releases the model when fired.
        cache.scheduleIdleRelease();
        assertEquals(2, scheduler.scheduled.size());
        scheduler.scheduled.get(1).task.run();
        assertEquals(1, first.closeCount);
    }

    @Test public void explicitReleaseCancelsPendingIdleReleaseAndEmptyScheduleIsNoOp() throws Exception {
        var scheduler = new FakeScheduler();
        var loads = new AtomicInteger();
        var cache = new Dictation.ModelCache<FakeModel>(scheduler, Dictation.IDLE_RELEASE_MS,
                error -> fail("Unexpected close error: " + error));

        // Scheduling when nothing is cached does not enqueue a timer.
        cache.scheduleIdleRelease();
        assertTrue(scheduler.scheduled.isEmpty());

        FakeModel first = cache.getOrLoad(() -> new FakeModel(loads.incrementAndGet()));
        cache.scheduleIdleRelease();
        assertEquals(1, scheduler.scheduled.size());

        cache.release();
        assertEquals(1, first.closeCount);
        assertTrue(scheduler.scheduled.get(0).cancelled);

        // Stale callback after explicit release is a no-op and does not double-close.
        scheduler.scheduled.get(0).task.run();
        assertEquals(1, first.closeCount);
    }

    @Test public void scheduledExecutorReleasesModelAfterIdleTimeout() throws Exception {
        ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
        try {
            var released = new CountDownLatch(1);
            var loads = new AtomicInteger();
            var cache = new Dictation.ModelCache<FakeModel>(worker, 60L,
                    error -> fail("Unexpected close error: " + error));

            worker.submit(() -> {
                try {
                    cache.getOrLoad(() -> new FakeModel(loads.incrementAndGet(), released::countDown));
                } catch (IOException e) {
                    throw new AssertionError(e);
                } finally {
                    cache.scheduleIdleRelease();
                }
            }).get(5, TimeUnit.SECONDS);

            assertTrue("Cached model should auto-release after idle TTL", released.await(2, TimeUnit.SECONDS));
            assertEquals(1, loads.get());
        } finally {
            worker.shutdownNow();
        }
    }

    @SuppressWarnings("deprecation")
    @Test public void trimMemoryThresholdMatchesExpectedLevels() {
        assertFalse(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE));
        assertTrue(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW));
        assertTrue(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL));
        assertFalse(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN));
        assertTrue(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND));
        assertTrue(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_MODERATE));
        assertTrue(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_COMPLETE));
    }

    @Test public void classifyFailureMapsTypedAndPlatformExceptions() {
        assertEquals(Dictation.FailureReason.PERMISSION_DENIED,
                Dictation.classifyFailure(new Dictation.FailureException(
                        Dictation.FailureReason.PERMISSION_DENIED, "Microphone permission revoked")));
        assertEquals(Dictation.FailureReason.PERMISSION_DENIED,
                Dictation.classifyFailure(new SecurityException("RECORD_AUDIO denied")));

        assertEquals(Dictation.FailureReason.MICROPHONE_UNAVAILABLE,
                Dictation.classifyFailure(new Dictation.FailureException(
                        Dictation.FailureReason.MICROPHONE_UNAVAILABLE, "Unsupported microphone format")));
        assertEquals(Dictation.FailureReason.MICROPHONE_UNAVAILABLE,
                Dictation.classifyFailure(new Dictation.FailureException(
                        Dictation.FailureReason.MICROPHONE_UNAVAILABLE, "Microphone unavailable")));

        assertEquals(Dictation.FailureReason.AUDIO_READ_FAILED,
                Dictation.classifyFailure(new Dictation.FailureException(
                        Dictation.FailureReason.AUDIO_READ_FAILED, "Failed to read PCM")));

        assertEquals(Dictation.FailureReason.MODEL_LOAD_FAILED,
                Dictation.classifyFailure(new Dictation.FailureException(
                        Dictation.FailureReason.MODEL_LOAD_FAILED, "Invalid model archive")));
        assertEquals(Dictation.FailureReason.MODEL_LOAD_FAILED,
                Dictation.classifyFailure(new ZipException("corrupt zip")));
        assertEquals(Dictation.FailureReason.MODEL_LOAD_FAILED,
                Dictation.classifyFailure(new UnsatisfiedLinkError("missing libvosk")));

        assertEquals(Dictation.FailureReason.STORAGE_FAILED,
                Dictation.classifyFailure(new Dictation.FailureException(
                        Dictation.FailureReason.STORAGE_FAILED, "No space left on device")));
        assertEquals(Dictation.FailureReason.STORAGE_FAILED,
                Dictation.classifyFailure(new IOException("disk full")));

        assertEquals(Dictation.FailureReason.DECODING_FAILED,
                Dictation.classifyFailure(new JSONException("malformed json")));
        assertEquals(Dictation.FailureReason.DECODING_FAILED,
                Dictation.classifyFailure(new Dictation.FailureException(
                        Dictation.FailureReason.DECODING_FAILED, "Cannot create recognizer")));

        assertEquals(Dictation.FailureReason.EMPTY_SPEECH,
                Dictation.classifyFailure(new Dictation.FailureException(
                        Dictation.FailureReason.EMPTY_SPEECH, "empty")));

        assertEquals(Dictation.FailureReason.UNKNOWN,
                Dictation.classifyFailure(new IllegalStateException("unexpected")));
        assertEquals(Dictation.FailureReason.UNKNOWN,
                Dictation.classifyFailure(null));
    }

    @Test public void audioFocusSessionAcquiresAndAbandonsOnceOnClose() {
        var client = new FakeAudioFocusClient();
        var warnings = new ArrayList<String>();
        var lost = new AtomicInteger();

        var session = Dictation.AudioFocusSession.acquire(client, lost::incrementAndGet,
                (message, error) -> warnings.add(message));

        assertTrue(session.isGranted());
        assertEquals(1, client.requestCount);
        assertEquals(0, client.abandonCount);
        assertTrue(warnings.isEmpty());

        session.close();
        assertEquals(1, client.abandonCount);

        // Repeated close is idempotent and does not double-abandon.
        session.close();
        assertEquals(1, client.abandonCount);
        assertEquals(0, lost.get());
        assertTrue(warnings.isEmpty());
    }

    @Test public void audioFocusSessionAbandonsOnErrorPath() {
        var client = new FakeAudioFocusClient();
        var warnings = new ArrayList<String>();

        try (var session = Dictation.AudioFocusSession.acquire(client, () -> {},
                (message, error) -> warnings.add(message))) {
            assertTrue(session.isGranted());
            throw new IllegalStateException("recording failed");
        } catch (IllegalStateException expected) {
            assertEquals("recording failed", expected.getMessage());
        }

        assertEquals(1, client.requestCount);
        assertEquals(1, client.abandonCount);
        assertTrue(warnings.isEmpty());
    }

    @Test public void audioFocusSessionSkipsAbandonWhenDeniedOrUnavailable() {
        var deniedClient = new FakeAudioFocusClient();
        deniedClient.requestResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED;
        var warnings = new ArrayList<String>();

        try (var session = Dictation.AudioFocusSession.acquire(deniedClient, () -> {},
                (message, error) -> warnings.add(message))) {
            assertFalse(session.isGranted());
        }
        assertEquals(1, deniedClient.requestCount);
        assertEquals(0, deniedClient.abandonCount);
        assertEquals(1, warnings.size());

        // Null client (e.g. AudioManager unavailable) also proceeds best-effort without abandoning.
        try (var session = Dictation.AudioFocusSession.acquire((Dictation.AudioFocusClient) null, () -> {},
                (message, error) -> warnings.add(message))) {
            assertFalse(session.isGranted());
        }
        assertEquals(2, warnings.size());

        // RuntimeException during request is caught and does not trigger abandon.
        var failingClient = new FakeAudioFocusClient();
        failingClient.requestError = new RuntimeException("audio service unavailable");
        try (var session = Dictation.AudioFocusSession.acquire(failingClient, () -> {},
                (message, error) -> warnings.add(message + ":" + (error == null ? "" : error.getMessage())))) {
            assertFalse(session.isGranted());
        }
        assertEquals(1, failingClient.requestCount);
        assertEquals(0, failingClient.abandonCount);
        assertEquals(3, warnings.size());
        assertTrue(warnings.get(2).contains("audio service unavailable"));
    }

    @Test public void audioFocusSessionSwallowsAbandonRuntimeException() {
        var client = new FakeAudioFocusClient();
        client.abandonError = new RuntimeException("abandon boom");
        var errors = new ArrayList<Throwable>();

        var session = Dictation.AudioFocusSession.acquire(client, () -> {},
                (message, error) -> {
                    if (error != null) errors.add(error);
                });

        assertTrue(session.isGranted());
        session.close();
        session.close();

        assertEquals(1, client.abandonCount);
        assertEquals(1, errors.size());
        assertEquals("abandon boom", errors.get(0).getMessage());
    }

    @Test public void audioFocusSessionStopsOnLossAndTransientLossOnlyWhileOpen() {
        var client = new FakeAudioFocusClient();
        var lost = new AtomicInteger();

        var session = Dictation.AudioFocusSession.acquire(client, lost::incrementAndGet, (message, error) -> {});
        assertNotNull(client.listener);

        client.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        client.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK);
        assertEquals(0, lost.get());

        client.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        assertEquals(1, lost.get());

        client.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
        assertEquals(2, lost.get());

        session.close();
        client.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
        assertEquals(2, lost.get());
    }

    @Test public void synchronousFocusLossDuringAcquireNotifiesTerminalCallbackAndAllowsRestart() throws Exception {
        for (int lossEvent : new int[]{AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT}) {
            var client = new FakeAudioFocusClient();
            client.onRequest = listener -> listener.onAudioFocusChange(lossEvent);
            client.requestResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED;

            var recordingStarted = new AtomicInteger();
            var micReleased = new AtomicInteger();
            var completed = new ArrayList<Dictation.Result>();
            var failures = new ArrayList<Dictation.FailureReason>();

            // Mirror JizhuInputMethodService's recording/listening/error UI gate.
            var uiState = new DictationState();
            final Dictation[] activeRecording = {null};
            final boolean[] listening = {false};

            Dictation first = new Dictation(Runnable::run);
            activeRecording[0] = first;
            listening[0] = false;
            first.runWithAudioFocus(
                    client,
                    (message, error) -> {},
                    () -> {
                        recordingStarted.incrementAndGet();
                        return new Dictation.Result("should not run", 1L, 2L);
                    },
                    micReleased::incrementAndGet,
                    result -> {
                        completed.add(result);
                        activeRecording[0] = null;
                        listening[0] = false;
                    },
                    reason -> {
                        failures.add(reason);
                        activeRecording[0] = null;
                        listening[0] = false;
                        uiState.setError(reason);
                    });

            assertEquals("Recording must not start after immediate focus loss", 0, recordingStarted.get());
            assertEquals("Microphone must still be released", 1, micReleased.get());
            assertEquals(1, client.requestCount);
            assertEquals("Granted focus must be abandoned once", 1, client.abandonCount);
            assertTrue(completed.isEmpty());
            assertEquals(List.of(Dictation.FailureReason.MICROPHONE_UNAVAILABLE), failures);
            assertNull("UI must release active recording so user can start again", activeRecording[0]);
            assertFalse(listening[0]);
            assertTrue(uiState.hasError());
            assertEquals(Dictation.FailureReason.MICROPHONE_UNAVAILABLE, uiState.error());

            // UI can immediately start a new dictation session.
            var retryClient = new FakeAudioFocusClient();
            var retryStarted = new AtomicInteger();
            var retryReleased = new AtomicInteger();
            assertNull(activeRecording[0]);
            uiState.clearError();
            Dictation second = new Dictation(Runnable::run);
            activeRecording[0] = second;
            second.runWithAudioFocus(
                    retryClient,
                    (message, error) -> {},
                    () -> {
                        retryStarted.incrementAndGet();
                        listening[0] = true;
                        return new Dictation.Result("你好", 10L, 20L);
                    },
                    retryReleased::incrementAndGet,
                    result -> {
                        completed.add(result);
                        activeRecording[0] = null;
                        listening[0] = false;
                    },
                    reason -> fail("Unexpected failure on retry: " + reason));

            assertEquals(1, retryStarted.get());
            assertEquals(1, retryReleased.get());
            assertEquals(1, retryClient.requestCount);
            assertEquals(1, retryClient.abandonCount);
            assertEquals(1, completed.size());
            assertEquals("你好", completed.get(0).text());
            assertNull(activeRecording[0]);
        }
    }

    @Test public void userCancelDuringAcquireSkipsRecordingAndEmitsNoTerminalCallback() throws Exception {
        var client = new FakeAudioFocusClient();
        var dictation = new Dictation(Runnable::run);
        client.onRequest = listener -> dictation.cancel();
        client.requestResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED;

        var recordingStarted = new AtomicInteger();
        var micReleased = new AtomicInteger();
        var completed = new AtomicInteger();
        var failed = new AtomicInteger();

        dictation.runWithAudioFocus(
                client,
                (message, error) -> {},
                () -> {
                    recordingStarted.incrementAndGet();
                    return new Dictation.Result("should not run", 1L, 2L);
                },
                micReleased::incrementAndGet,
                result -> completed.incrementAndGet(),
                reason -> failed.incrementAndGet());

        assertEquals(0, recordingStarted.get());
        assertEquals(1, micReleased.get());
        assertEquals(1, client.requestCount);
        assertEquals(1, client.abandonCount);
        assertEquals(0, completed.get());
        assertEquals(0, failed.get());
    }

    private static byte[] constantPcmFrame(short amplitude, int byteCount) {
        byte[] frame = new byte[byteCount];
        for (int i = 0; i + 1 < byteCount; i += 2) {
            frame[i] = (byte) (amplitude & 0xff);
            frame[i + 1] = (byte) ((amplitude >> 8) & 0xff);
        }
        return frame;
    }

    @Test public void normalizedRmsScalesMonotonicallyAndHandlesEdgeCases() {
        assertEquals(0f, Dictation.normalizedRms(null, 3200), 0.0001f);
        assertEquals(0f, Dictation.normalizedRms(new byte[3200], 0), 0.0001f);
        assertEquals(0f, Dictation.normalizedRms(new byte[3200], 1), 0.0001f);

        // Silence stays at 0.
        assertEquals(0f, Dictation.normalizedRms(new byte[3200], 3200), 0.0001f);

        // Below noise floor (-50 dB -> amplitude ~103) stays at 0.
        assertEquals(0f, Dictation.normalizedRms(constantPcmFrame((short) 40, 3200), 3200), 0.0001f);

        // Quiet speech, normal speech, and loud speech increase monotonically within [0, 1].
        float quiet = Dictation.normalizedRms(constantPcmFrame((short) 500, 3200), 3200);
        float normal = Dictation.normalizedRms(constantPcmFrame((short) 3000, 3200), 3200);
        float loud = Dictation.normalizedRms(constantPcmFrame((short) 18000, 3200), 3200);
        float fullScale = Dictation.normalizedRms(constantPcmFrame(Short.MAX_VALUE, 3200), 3200);
        assertTrue("Quiet speech should exceed 0: " + quiet, quiet > 0f && quiet < normal);
        assertTrue("Normal speech should exceed quiet: " + normal, normal < loud);
        assertEquals(1f, loud, 0.0001f);
        assertEquals(1f, fullScale, 0.0001f);

        // Negative sample amplitude produces identical RMS to positive amplitude.
        assertEquals(normal, Dictation.normalizedRms(constantPcmFrame((short) -3000, 3200), 3200), 0.0001f);

        // Elapsed duration from PCM bytes matches 16 kHz 16-bit mono (32,000 B/s).
        assertEquals(0L, Dictation.elapsedMillisForBytes(-100));
        assertEquals(0L, Dictation.elapsedMillisForBytes(0));
        assertEquals(100L, Dictation.elapsedMillisForBytes(Dictation.FRAME_BYTES));
        assertEquals(90_000L, Dictation.elapsedMillisForBytes(Dictation.MAX_BYTES));
    }

    @Test public void decodeFramesReportsThrottledProgressAndUserFinishedStopReason() throws Exception {
        var dictation = new Dictation(Runnable::run);
        var partials = new ArrayList<String>();
        var progress = new ArrayList<Dictation.Progress>();
        byte[] speech = constantPcmFrame((short) 4000, Dictation.FRAME_BYTES);
        var reads = new AtomicInteger();

        Dictation.DecodedResult decoded = dictation.decodeFrames(
                (buffer, offset, length) -> {
                    int call = reads.incrementAndGet();
                    // Simulate two half-frames (50ms each) followed by a full 100ms frame, then user finish.
                    int chunk = call <= 2 ? Dictation.FRAME_BYTES / 2 : Dictation.FRAME_BYTES;
                    System.arraycopy(speech, 0, buffer, offset, chunk);
                    if (call == 3) dictation.finish();
                    return chunk;
                },
                new Dictation.SpeechDecoder() {
                    @Override public boolean acceptWaveForm(byte[] data, int length) { return false; }
                    @Override public String getResult() { return "{\"text\":\"\"}"; }
                    @Override public String getPartialResult() { return "{\"partial\":\"你好\"}"; }
                    @Override public String getFinalResult() { return "{\"text\":\"你好世界\"}"; }
                },
                partials::add,
                progress::add);

        assertEquals("你好世界", decoded.text());
        assertEquals(Dictation.StopReason.USER_FINISHED, decoded.stopReason());
        assertEquals(List.of("你好"), partials);
        // 50ms -> emitted (first), 100ms -> throttled (50ms delta < 100ms), 200ms -> emitted (150ms delta >= 100ms).
        assertEquals(2, progress.size());
        assertEquals(50L, progress.get(0).elapsedMs());
        assertEquals(200L, progress.get(1).elapsedMs());
        assertTrue(progress.get(0).level() > 0f);
        assertTrue(progress.get(1).level() > 0f);
    }

    @Test public void decodeFramesStopsAtNinetySecondsWithTimeLimitReason() throws Exception {
        var dictation = new Dictation(Runnable::run);
        var progress = new ArrayList<Dictation.Progress>();
        var reads = new AtomicInteger();

        Dictation.DecodedResult decoded = dictation.decodeFrames(
                (buffer, offset, length) -> {
                    reads.incrementAndGet();
                    return Dictation.FRAME_BYTES;
                },
                new Dictation.SpeechDecoder() {
                    @Override public boolean acceptWaveForm(byte[] data, int length) { return false; }
                    @Override public String getResult() { return "{\"text\":\"\"}"; }
                    @Override public String getPartialResult() { return "{\"partial\":\"\"}"; }
                    @Override public String getFinalResult() { return "{\"text\":\"长段落内容\"}"; }
                },
                partial -> {},
                progress::add);

        assertEquals(Dictation.MAX_BYTES / Dictation.FRAME_BYTES, reads.get());
        assertEquals("长段落内容", decoded.text());
        assertEquals(Dictation.StopReason.TIME_LIMIT_REACHED, decoded.stopReason());
        assertFalse(progress.isEmpty());
        assertEquals(90_000L, progress.get(progress.size() - 1).elapsedMs());
    }

    @Test public void midRecordingAudioFocusLossTagsPartialAndEmptyResultsWithAudioFocusLost() throws Exception {
        for (String capturedText : new String[]{"刚才说到这里", ""}) {
            var client = new FakeAudioFocusClient();
            var dictation = new Dictation(Runnable::run);
            var completed = new ArrayList<Dictation.Result>();
            var failures = new ArrayList<Dictation.FailureReason>();
            var micReleased = new AtomicInteger();

            dictation.runWithAudioFocus(
                    client,
                    (message, error) -> {},
                    () -> {
                        // Another app steals audio focus mid-recording.
                        client.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
                        return new Dictation.Result(capturedText, 100L, 200L);
                    },
                    micReleased::incrementAndGet,
                    completed::add,
                    failures::add);

            assertEquals(1, micReleased.get());
            assertEquals(1, client.abandonCount);
            assertTrue(failures.isEmpty());
            assertEquals(1, completed.size());
            assertEquals(capturedText, completed.get(0).text());
            assertEquals(Dictation.StopReason.AUDIO_FOCUS_LOST, completed.get(0).stopReason());
        }
    }
}
