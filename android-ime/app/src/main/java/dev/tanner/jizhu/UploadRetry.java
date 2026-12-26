package dev.tanner.jizhu;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

// Only the single network worker reads or updates the timer and retry state.
final class UploadRetry {
    enum Result { SENT, IDLE, RETRY, STOP }
    private static final int[] DELAYS = {2, 6, 30, 120};
    private final ScheduledExecutorService worker;
    private final Supplier<Result> sendNext;
    private final AtomicBoolean queued = new AtomicBoolean();
    private ScheduledFuture<?> timer;
    private int step;
    private boolean paused;

    UploadRetry(ScheduledExecutorService worker, Supplier<Result> sendNext) {
        this.worker = worker;
        this.sendNext = sendNext;
    }

    static boolean transientStatus(int code) {
        return code == 408 || code == 429 || (code >= 500 && code < 600);
    }

    void request() {
        if (!queued.compareAndSet(false, true)) return;
        worker.execute(() -> {
            queued.set(false);
            if (timer == null && !paused) drain();
        });
    }

    void reconfigure() {
        reconfigure(null);
    }

    void reconfigure(Runnable onSettled) {
        worker.execute(() -> {
            if (timer != null) timer.cancel(false);
            step = 0;
            paused = false;
            try {
                drain();
            } finally {
                if (onSettled != null) onSettled.run();
            }
        });
    }

    private void drain() {
        timer = null;
        Result result;
        do {
            result = sendNext.get();
            if (result == Result.SENT) step = 0;
        } while (result == Result.SENT);
        paused = result == Result.STOP;
        if (result == Result.RETRY) {
            timer = worker.schedule(this::drain, DELAYS[step], TimeUnit.SECONDS);
            step = Math.min(step + 1, DELAYS.length - 1);
        }
    }
}
