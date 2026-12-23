package dev.tanner.jizhu;

import android.content.ComponentCallbacks2;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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

    @Test public void cachesLoadedModelAcrossRepeatedSessions() throws Exception {
        var loads = new AtomicInteger();
        var cache = new Dictation.ModelCache<FakeModel>(Runnable::run, error -> fail("Unexpected close error: " + error));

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
        var cache = new Dictation.ModelCache<FakeModel>(Runnable::run, error -> fail("Unexpected close error: " + error));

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
        var cache = new Dictation.ModelCache<FakeModel>(Runnable::run, error -> fail("Unexpected close error: " + error));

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
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            var events = new ArrayList<String>();
            var sessionRunning = new CountDownLatch(1);
            var allowFinish = new CountDownLatch(1);
            var released = new CountDownLatch(1);
            var cache = new Dictation.ModelCache<FakeModel>(worker, error -> fail("Unexpected close error: " + error));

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
        var cache = new Dictation.ModelCache<FakeModel>(Runnable::run, errors::add);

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

    @Test public void trimMemoryThresholdMatchesExpectedLevels() {
        assertFalse(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE));
        assertTrue(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW));
        assertTrue(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL));
        assertFalse(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN));
        assertTrue(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND));
        assertTrue(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_MODERATE));
        assertTrue(JizhuInputMethodService.shouldReleaseVoiceModel(ComponentCallbacks2.TRIM_MEMORY_COMPLETE));
    }
}
