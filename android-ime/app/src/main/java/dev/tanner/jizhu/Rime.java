package dev.tanner.jizhu;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class Rime {
    static final int BACKSPACE = 0xff08;
    static final int DELETE = 0xffff;
    static final int HOME = 0xff50;
    static final int LEFT = 0xff51;
    static final int RIGHT = 0xff53;
    static final int PREVIOUS = 0xff55;
    static final int NEXT = 0xff56;
    static final int END = 0xff57;
    static final State IDLE = new State("", "", "", new String[0], false, false, "", "", "");

    enum ErrorCategory {
        NONE,
        NATIVE_LIBRARY_LOAD,
        ASSET_COPY,
        STORAGE_IO,
        SCHEMA_DEPLOY,
        SESSION_BLOCKED
    }

    record Status(boolean ready, boolean loading, String version, ErrorCategory error, String detail) {
        Status {
            error = error == null ? ErrorCategory.NONE : error;
            detail = detail == null ? "" : detail;
        }

        static Status initial() {
            return new Status(false, false, null, ErrorCategory.NONE, "");
        }

        static Status loading(String previousVersion) {
            return new Status(false, true, previousVersion, ErrorCategory.NONE, "");
        }

        static Status ready(String version) {
            return new Status(true, false, version, ErrorCategory.NONE, "");
        }

        static Status failed(ErrorCategory error, String detail) {
            ErrorCategory effective = (error == null || error == ErrorCategory.NONE)
                    ? ErrorCategory.SCHEMA_DEPLOY
                    : error;
            return new Status(false, false, null, effective, detail);
        }

        static Status blocked(String version, String detail) {
            return new Status(false, false, version, ErrorCategory.SESSION_BLOCKED, detail);
        }

        boolean hasError() {
            return error != ErrorCategory.NONE;
        }

        boolean isBlocked() {
            return error == ErrorCategory.SESSION_BLOCKED;
        }
    }

    @FunctionalInterface
    interface Loader {
        Status load(boolean forceRedeploy);
    }

    static final class PrepareCoordinator {
        private final Executor worker;
        private final Executor callbackExecutor;
        private final Object lock = new Object();
        private final CopyOnWriteArrayList<Consumer<Status>> listeners = new CopyOnWriteArrayList<>();
        private Status current = Status.initial();
        private boolean inFlight;
        private boolean inFlightForce;
        private boolean pendingForce;
        private Loader pendingForceLoader;
        private final List<Consumer<Status>> currentWaiters = new ArrayList<>();
        private final List<Consumer<Status>> pendingForceWaiters = new ArrayList<>();

        PrepareCoordinator(Executor worker, Executor callbackExecutor) {
            this.worker = worker;
            this.callbackExecutor = callbackExecutor;
        }

        Status status() {
            synchronized (lock) {
                return current;
            }
        }

        void addListener(Consumer<Status> listener) {
            if (listener != null) listeners.addIfAbsent(listener);
        }

        void removeListener(Consumer<Status> listener) {
            if (listener != null) listeners.remove(listener);
        }

        void request(boolean forceRedeploy, Loader loader, Consumer<Status> onComplete) {
            Status immediate = null;
            Status loadingBroadcast = null;
            boolean startWorker = false;
            synchronized (lock) {
                if (!inFlight) {
                    if (!forceRedeploy && current.ready()) {
                        immediate = current;
                    } else {
                        inFlight = true;
                        inFlightForce = forceRedeploy;
                        if (onComplete != null) currentWaiters.add(onComplete);
                        current = Status.loading(current.version());
                        loadingBroadcast = current;
                        startWorker = true;
                    }
                } else if (forceRedeploy && !inFlightForce) {
                    pendingForce = true;
                    pendingForceLoader = loader;
                    if (onComplete != null) pendingForceWaiters.add(onComplete);
                } else {
                    if (onComplete != null) currentWaiters.add(onComplete);
                }
            }
            if (immediate != null) {
                if (onComplete != null) {
                    Status snapshot = immediate;
                    callbackExecutor.execute(() -> onComplete.accept(snapshot));
                }
                return;
            }
            if (loadingBroadcast != null) {
                broadcast(loadingBroadcast);
            }
            if (startWorker) {
                submitRun(forceRedeploy, loader);
            }
        }

        private void submitRun(boolean forceRedeploy, Loader loader) {
            worker.execute(() -> {
                Status result;
                try {
                    result = loader.load(forceRedeploy);
                    if (result == null) {
                        result = Status.failed(ErrorCategory.SCHEMA_DEPLOY, "SCHEMA_DEPLOY: null status");
                    }
                } catch (Throwable error) {
                    result = Status.failed(ErrorCategory.SCHEMA_DEPLOY,
                            formatDetail(ErrorCategory.SCHEMA_DEPLOY, error));
                }
                List<Consumer<Status>> completedWaiters;
                Status broadcastStatus;
                boolean runFollowUpForce = false;
                Loader followUpLoader = null;
                synchronized (lock) {
                    completedWaiters = new ArrayList<>(currentWaiters);
                    currentWaiters.clear();
                    if (pendingForce) {
                        runFollowUpForce = true;
                        followUpLoader = pendingForceLoader != null ? pendingForceLoader : loader;
                        pendingForce = false;
                        pendingForceLoader = null;
                        inFlightForce = true;
                        currentWaiters.addAll(pendingForceWaiters);
                        pendingForceWaiters.clear();
                        current = Status.loading(result.version());
                        broadcastStatus = current;
                    } else {
                        inFlight = false;
                        inFlightForce = false;
                        current = result;
                        broadcastStatus = result;
                    }
                }
                if (!completedWaiters.isEmpty()) {
                    Status finalResult = result;
                    callbackExecutor.execute(() -> {
                        for (Consumer<Status> waiter : completedWaiters) {
                            waiter.accept(finalResult);
                        }
                    });
                }
                broadcast(broadcastStatus);
                if (runFollowUpForce) {
                    submitRun(true, followUpLoader);
                }
            });
        }

        void reportSessionBlocked(String detail) {
            Status next;
            synchronized (lock) {
                if (inFlight) return;
                next = Status.blocked(current.version(), detail);
                if (next.equals(current)) return;
                current = next;
            }
            broadcast(next);
        }

        void reportSessionRecovered() {
            Status next;
            synchronized (lock) {
                if (inFlight || current.error() != ErrorCategory.SESSION_BLOCKED || current.version() == null) {
                    return;
                }
                next = Status.ready(current.version());
                current = next;
            }
            broadcast(next);
        }

        private void broadcast(Status status) {
            if (listeners.isEmpty()) return;
            callbackExecutor.execute(() -> {
                for (Consumer<Status> listener : listeners) {
                    listener.accept(status);
                }
            });
        }
    }

    record State(String input, String preedit, String commit, String[] words, boolean previous, boolean next,
                 String hint, String kind, String spelling) {
        boolean active() { return !input.isEmpty(); }

        boolean recordable(String typed) {
            if (typed.isEmpty() || commit.isEmpty() || typed.equalsIgnoreCase(commit)) return false;
            return !kind.equals("english") || commit.matches("[A-Za-z]+");
        }

        boolean spaceSelectsCandidate(boolean chinese) {
            return chinese && words.length > 0;
        }

        State editRaw(int key) {
            String raw = input;
            if (key == BACKSPACE) {
                if (!active()) return this;
                raw = input.substring(0, input.length() - 1);
            } else if ((key >= 'a' && key <= 'z') || (key >= 'A' && key <= 'Z')) {
                raw += (char) key;
            } else if (key == '\'') {
                if (input.endsWith("'")) return this;
                raw += '\'';
            } else {
                return this;
            }
            return new State(raw, raw, "", IDLE.words(), false, false, "", "", "");
        }
    }

    private static final Executor WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "jizhu-rime");
        thread.setDaemon(true);
        return thread;
    });

    private static final Executor MAIN_EXECUTOR = task -> {
        Looper mainLooper = Looper.getMainLooper();
        if (mainLooper != null) {
            new Handler(mainLooper).post(task);
        } else {
            task.run();
        }
    };

    private static final PrepareCoordinator COORDINATOR = new PrepareCoordinator(WORKER, MAIN_EXECUTOR);
    private static volatile boolean libraryLoaded;

    static Status status() {
        return COORDINATOR.status();
    }

    static void addStatusListener(Consumer<Status> listener) {
        COORDINATOR.addListener(listener);
    }

    static void removeStatusListener(Consumer<Status> listener) {
        COORDINATOR.removeListener(listener);
    }

    static void prepare(Context context, Consumer<String> onReady) {
        retryPrepare(context, false, result -> {
            if (onReady != null) onReady.accept(result.ready() ? result.version() : null);
        });
    }

    static void retryPrepare(Context context, boolean forceRedeploy, Consumer<Status> onComplete) {
        Context appContext = context.getApplicationContext();
        Context effective = appContext != null ? appContext : context;
        COORDINATOR.request(forceRedeploy, force -> initializeStatus(effective, force), onComplete);
    }

    static void reportSessionBlocked(boolean noLearning) {
        String schema = noLearning ? "jizhu_private" : "jizhu";
        COORDINATOR.reportSessionBlocked("SESSION_BLOCKED: schema=" + schema);
    }

    static void reportSessionRecovered() {
        COORDINATOR.reportSessionRecovered();
    }

    private static synchronized Status initializeStatus(Context context, boolean forceRedeploy) {
        if (!libraryLoaded) {
            try {
                System.loadLibrary("jizhu");
                libraryLoaded = true;
            } catch (LinkageError | SecurityException error) {
                Log.e("Jizhu", "Cannot load native Rime library", error);
                return Status.failed(ErrorCategory.NATIVE_LIBRARY_LOAD,
                        formatDetail(ErrorCategory.NATIVE_LIBRARY_LOAD, error));
            }
        }

        File profile = new File(context.getFilesDir(), "rime");
        File shared = new File(profile, "shared");
        File marker = new File(profile, "schema-1.2-" + BuildConfig.VERSION_CODE);
        try {
            if (forceRedeploy) {
                cleanRedeployArtifacts(profile, marker);
            }
            Files.createDirectories(shared.toPath());
        } catch (IOException | SecurityException error) {
            Log.e("Jizhu", "Cannot prepare Rime storage directories", error);
            return Status.failed(ErrorCategory.STORAGE_IO, formatDetail(ErrorCategory.STORAGE_IO, error));
        }

        boolean deploy = forceRedeploy
                || !marker.isFile()
                || !new File(profile, "build/jizhu.table.bin").isFile()
                || !new File(profile, "build/jizhu_private.schema.yaml").isFile();
        if (deploy) {
            try {
                String[] assets = context.getAssets().list("rime");
                if (assets == null || assets.length == 0) {
                    return Status.failed(ErrorCategory.ASSET_COPY, "ASSET_COPY: missing bundled rime assets");
                }
                for (String file : assets) {
                    try (InputStream stream = context.getAssets().open("rime/" + file)) {
                        Files.copy(stream, new File(shared, file).toPath(), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            } catch (IOException | SecurityException error) {
                Log.e("Jizhu", "Cannot copy Rime assets", error);
                return Status.failed(ErrorCategory.ASSET_COPY, formatDetail(ErrorCategory.ASSET_COPY, error));
            }
        }

        String openedVersion;
        try {
            openedVersion = open(shared.getPath(), profile.getPath(), deploy, forceRedeploy);
        } catch (LinkageError error) {
            Log.e("Jizhu", "Native Rime symbol failure", error);
            return Status.failed(ErrorCategory.NATIVE_LIBRARY_LOAD,
                    formatDetail(ErrorCategory.NATIVE_LIBRARY_LOAD, error));
        }
        if (openedVersion == null) {
            Log.e("Jizhu", "Failed to open jizhu schema (deploy=" + deploy + ", force=" + forceRedeploy + ")");
            return Status.failed(ErrorCategory.SCHEMA_DEPLOY,
                    "SCHEMA_DEPLOY: open failed (deploy=" + deploy + ")");
        }

        JizhuEventReporter.get(context).restoreSelections();
        if (deploy) {
            try {
                if (!marker.exists() && !marker.createNewFile()) {
                    Log.w("Jizhu", "Rime schema marker already exists: " + marker.getName());
                }
            } catch (IOException | SecurityException error) {
                Log.e("Jizhu", "Cannot write Rime schema marker", error);
                return Status.failed(ErrorCategory.STORAGE_IO, formatDetail(ErrorCategory.STORAGE_IO, error));
            }
        }
        return Status.ready(openedVersion);
    }

    static void cleanRedeployArtifacts(File profile, File marker) throws IOException {
        if (marker != null) {
            Files.deleteIfExists(marker.toPath());
        }
        if (profile != null) {
            deleteRecursively(new File(profile, "shared"));
            deleteRecursively(new File(profile, "build"));
        }
    }

    private static void deleteRecursively(File target) throws IOException {
        if (target == null || !target.exists()) return;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        Files.deleteIfExists(target.toPath());
    }

    static String formatDetail(ErrorCategory category, Throwable error) {
        String prefix = category == null ? ErrorCategory.SCHEMA_DEPLOY.name() : category.name();
        if (error == null) return prefix;
        String type = error.getClass().getSimpleName();
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return prefix + ": " + type;
        }
        String compact = message.replace('\n', ' ').replace('\r', ' ').trim();
        if (compact.length() > 120) {
            compact = compact.substring(0, 120) + "…";
        }
        return prefix + ": " + type + " (" + compact + ")";
    }

    private static native String open(String shared, String profile, boolean deploy, boolean forceRedeploy);
    static native boolean clear(boolean english, boolean noLearning);
    static native void setEnglishMode(boolean english);
    static native State setHabits(byte[][] triples);
    static native void remember(String spelling, byte[] text);
    static native State step(int key, int selection);
}
