package dev.tanner.jizhu;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Test;

import static dev.tanner.jizhu.UploadRetry.Result.*;
import static org.junit.Assert.*;

public class UploadRetryTest {
    // Advance one scheduled task at a time without sleeping or using the network.
    private static final class Clock extends ScheduledThreadPoolExecutor {
        long seconds;

        Clock() { super(1); }

        @Override public void execute(Runnable task) { task.run(); }

        @Override public ScheduledFuture<?> schedule(Runnable task, long delay, TimeUnit unit) {
            seconds = unit.toSeconds(delay);
            return super.schedule(task, 1, TimeUnit.DAYS);
        }

        void advance(long expected) {
            assertEquals(expected, seconds);
            assertEquals(1, getQueue().size());
            Runnable task = getQueue().element();
            assertTrue(remove(task));
            task.run();
        }
    }

    private final Clock clock = new Clock();
    private final ArrayDeque<UploadRetry.Result> results = new ArrayDeque<>();
    private final UploadRetry uploads = new UploadRetry(clock, results::remove);

    @After public void close() { clock.shutdownNow(); }

    @Test public void transientFailuresBackOffAndSuccessResetsTheNextDelay() {
        results.addAll(List.of(RETRY, RETRY, RETRY, RETRY, RETRY, SENT, RETRY, SENT, IDLE));
        uploads.request();
        for (int seconds : new int[]{2, 6, 30, 120, 120, 2}) {
            int before = results.size();
            uploads.request();
            assertEquals(before, results.size());
            clock.advance(seconds);
        }
        assertTrue(results.isEmpty());
        assertTrue(clock.getQueue().isEmpty());
    }

    @Test public void disablingCancelsTheTimerAndNewSettingsStartFresh() {
        results.addAll(List.of(RETRY, IDLE, RETRY, SENT, IDLE));
        uploads.request();
        var old = (ScheduledFuture<?>) clock.getQueue().element();
        uploads.reconfigure();
        assertTrue(old.isCancelled());
        clock.purge();
        assertTrue(clock.getQueue().isEmpty());
        uploads.reconfigure();
        clock.advance(2);
        assertTrue(results.isEmpty());
    }

    @Test public void rejectionPausesUntilSettingsAreSaved() {
        results.addAll(List.of(STOP, SENT, IDLE));
        uploads.request();
        uploads.request();
        assertEquals(2, results.size());
        assertTrue(clock.getQueue().isEmpty());
        uploads.reconfigure();
        assertTrue(results.isEmpty());
    }

    @Test public void onlyTemporaryHttpFailuresAreRetried() {
        for (int status : new int[]{408, 429, 500, 502, 503, 599})
            assertTrue(UploadRetry.transientStatus(status));
        for (int status : new int[]{200, 201, 301, 400, 401, 403, 404, 409, 422})
            assertFalse(UploadRetry.transientStatus(status));
    }

    @Test public void reconfigureInvokesOnSettledCallbackAfterDrainSettles() {
        int[] settled = {0};
        results.addAll(List.of(SENT, IDLE, RETRY, STOP));

        uploads.reconfigure(() -> settled[0]++);
        assertEquals(1, settled[0]);
        assertEquals(2, results.size());

        uploads.reconfigure(() -> settled[0]++);
        assertEquals(2, settled[0]);
        assertEquals(1, results.size());

        uploads.reconfigure(() -> settled[0]++);
        assertEquals(3, settled[0]);
        assertTrue(results.isEmpty());
    }
}
