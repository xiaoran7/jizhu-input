package dev.tanner.jizhu;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import dev.tanner.jizhu.UploadRetry.Result;

final class JizhuEventReporter extends SQLiteOpenHelper {
    static final int SCHEMA_VERSION = 4;
    static final int MAX_BATCH_ITEMS = 50;
    static final int MAX_BATCH_BYTES = 512 * 1024;
    private static final int MAX_RESPONSE_BODY_BYTES = 1024 * 1024;
    private static final int MAX_ERROR_BODY_BYTES = 64 * 1024;
    static final String CREATE_EVENTS_TABLE_SQL =
            "CREATE TABLE events(id TEXT PRIMARY KEY, occurred INTEGER NOT NULL, " +
                    "destination TEXT, body TEXT NOT NULL, voice INTEGER NOT NULL DEFAULT 0, english INTEGER NOT NULL DEFAULT 0)";
    static final String CREATE_PENDING_INDEX_SQL =
            "CREATE INDEX pending ON events(destination, occurred)";
    static final String CREATE_VOICE_INDEX_SQL =
            "CREATE INDEX IF NOT EXISTS idx_events_voice ON events(voice) WHERE voice = 1";
    static final String SUGGEST_QUERY =
            "SELECT occurred, body FROM events WHERE voice=1 ORDER BY rowid DESC LIMIT 200";

    private static JizhuEventReporter instance;
    private final SharedPreferences preferences;
    private final java.util.concurrent.ExecutorService storage = Executors.newSingleThreadExecutor();
    private final UploadRetry uploads = new UploadRetry(Executors.newSingleThreadScheduledExecutor(), this::sendNext);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final String deviceId;
    static final class ConfigException extends IllegalArgumentException {
        enum Field { ADDRESS, TOKEN }
        final Field field;

        ConfigException(Field field, String message) {
            super(message);
            this.field = field;
        }
    }

    record SyncStatus(State state, int httpCode, String reason, int pendingCount, Scope scope,
                      SyncStatus uploadDetail, SyncStatus dreamDetail, boolean manualRetrying) {
        enum State { DISABLED, IDLE, RETRYING, PAUSED_AUTH, PAUSED_ERROR }
        enum Scope { NONE, UPLOAD, DREAM, BOTH }

        SyncStatus(State state, int httpCode, String reason, int pendingCount) {
            this(state, httpCode, reason, pendingCount, Scope.NONE, null, null, false);
        }

        SyncStatus(State state, int httpCode, String reason, int pendingCount, Scope scope) {
            this(state, httpCode, reason, pendingCount, scope, null, null, false);
        }

        SyncStatus(State state, int httpCode, String reason, int pendingCount, Scope scope,
                   SyncStatus uploadDetail, SyncStatus dreamDetail) {
            this(state, httpCode, reason, pendingCount, scope, uploadDetail, dreamDetail, false);
        }
    }

    record VerificationResult(State state, int httpCode) {
        enum State { VERIFIED, AUTH_ERROR, REQUEST_ERROR, UNREACHABLE }
    }

    private static final class HttpStatusException extends IllegalArgumentException {
        final int code;

        HttpStatusException(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }

    private static final class TransientHttpException extends IOException {
        final int code;

        TransientHttpException(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }

    record Settings(String address, String token, boolean enabled, boolean voice, boolean english, boolean dream) {
        boolean uploadsEnabled() { return enabled || voice || english; }

        boolean shares(boolean dictation, boolean englishChoice) {
            return dictation ? voice : englishChoice ? english : enabled;
        }
    }

    record PendingEvent(String id, String body, boolean voice) {}

    interface BatchStore {
        List<PendingEvent> peekPending(int limit);
        void markUploaded(List<String> ids);
        int countPending();
    }

    static final class BatchFallbackState {
        private volatile Settings unsupportedSettings;

        boolean isBatchSupported(Settings current) {
            return current != null && unsupportedSettings != current;
        }

        void markUnsupported(Settings current) {
            unsupportedSettings = current;
        }
    }

    private final BatchFallbackState batchFallback = new BatchFallbackState();

    static final class PendingCounter {
        private final Object dbLock = new Object();
        private final Object stateLock = new Object();
        private Settings bound;
        private Integer count;

        void reset(Settings settings) {
            synchronized (stateLock) {
                bound = settings;
                count = null;
            }
        }

        int seed(Settings settings, int value) {
            int clamped = Math.max(0, value);
            synchronized (stateLock) {
                if (settings != null && (bound == null || bound == settings)) {
                    bound = settings;
                    count = clamped;
                }
            }
            return clamped;
        }

        Integer incrementIfSeeded(Settings settings) {
            synchronized (stateLock) {
                if (settings == null || bound != settings || count == null) return null;
                count = count + 1;
                return count;
            }
        }

        Integer decrementIfSeeded(Settings settings) {
            synchronized (stateLock) {
                if (settings == null || bound != settings || count == null) return null;
                count = Math.max(0, count - 1);
                return count;
            }
        }

        void recordInsert(Settings settings, boolean share, Runnable insertAction) {
            if (!share) {
                insertAction.run();
                return;
            }
            synchronized (dbLock) {
                insertAction.run();
                synchronized (stateLock) {
                    if (settings == null) return;
                    if (bound == settings && count != null) {
                        count = count + 1;
                    } else if (bound != null && bound != settings) {
                        count = null;
                    }
                }
            }
        }

        <T> T peekOrSeedEmpty(Settings settings, Supplier<T> queryNext) {
            synchronized (dbLock) {
                T next = queryNext.get();
                if (next == null) {
                    seed(settings, 0);
                }
                return next;
            }
        }

        <T> List<T> peekBatchOrSeedEmpty(Settings settings, Supplier<List<T>> queryBatch) {
            synchronized (dbLock) {
                List<T> next = queryBatch.get();
                if (next == null || next.isEmpty()) {
                    seed(settings, 0);
                    return List.of();
                }
                return next;
            }
        }

        int markUploadedAndCount(Settings settings, Runnable markUploaded, IntSupplier fallbackCount) {
            return markUploadedAndCount(settings, 1, markUploaded, fallbackCount);
        }

        int markUploadedAndCount(Settings settings, int uploadedCount, Runnable markUploaded, IntSupplier fallbackCount) {
            int delta = Math.max(0, uploadedCount);
            synchronized (dbLock) {
                markUploaded.run();
                synchronized (stateLock) {
                    if (settings != null && bound == settings && count != null) {
                        count = Math.max(0, count - delta);
                        return count;
                    }
                    if (settings != null && bound != null && bound != settings) {
                        count = null;
                    }
                }
                return seed(settings, fallbackCount.getAsInt());
            }
        }

        int reconcile(Settings settings, Supplier<Integer> countQuery) {
            synchronized (dbLock) {
                Integer value = countQuery.get();
                if (value == null) {
                    synchronized (stateLock) {
                        if (settings != null && bound == settings) {
                            count = null;
                        }
                    }
                    return 0;
                }
                return seed(settings, value);
            }
        }
    }

    static final class ManualRetryTracker {
        private int generation;
        private boolean uploadPending;
        private boolean dreamPending;

        synchronized int begin(boolean waitUpload, boolean waitDream) {
            generation++;
            uploadPending = waitUpload;
            dreamPending = waitDream;
            return generation;
        }

        synchronized boolean isActive() {
            return uploadPending || dreamPending;
        }

        synchronized boolean onUploadSettled(int completedGeneration) {
            if (completedGeneration != generation || !uploadPending) return false;
            uploadPending = false;
            return true;
        }

        synchronized boolean onDreamSettled(int completedGeneration) {
            if (completedGeneration != generation || !dreamPending) return false;
            dreamPending = false;
            return true;
        }

        synchronized boolean onDreamSettled() {
            if (!dreamPending) return false;
            dreamPending = false;
            return true;
        }

        synchronized boolean cancel() {
            boolean wasActive = isActive();
            generation++;
            uploadPending = false;
            dreamPending = false;
            return wasActive;
        }
    }

    private final PendingCounter pendingCounter = new PendingCounter();
    private final ManualRetryTracker manualRetry = new ManualRetryTracker();
    private final Object syncStatusLock = new Object();
    private volatile Settings settings;
    private SyncStatus uploadSyncStatus;
    private SyncStatus dreamSyncStatus;
    private volatile SyncStatus syncStatus;
    private DreamHabits.Refresh habits = new DreamHabits.Refresh();
    private Consumer<DreamHabits> habitListener;
    private Consumer<SyncStatus> syncStatusListener;

    static synchronized JizhuEventReporter get(Context context) {
        if (instance == null) instance = new JizhuEventReporter(context.getApplicationContext());
        return instance;
    }

    private JizhuEventReporter(Context context) {
        super(context, "selection.db", null, SCHEMA_VERSION);
        preferences = context.getSharedPreferences("jizhu_input", Context.MODE_PRIVATE);
        settings = new Settings(preferences.getString("server_url", ""), preferences.getString("api_token", ""),
                preferences.getBoolean("share_selections", false), preferences.getBoolean("share_voice", false),
                preferences.getBoolean("share_english", false), preferences.getBoolean("dream", false));
        pendingCounter.reset(settings);
        uploadSyncStatus = new SyncStatus(settings.uploadsEnabled() ? SyncStatus.State.IDLE : SyncStatus.State.DISABLED,
                0, "", 0, SyncStatus.Scope.NONE);
        dreamSyncStatus = new SyncStatus(settings.dream() ? SyncStatus.State.IDLE : SyncStatus.State.DISABLED,
                0, "", 0, SyncStatus.Scope.NONE);
        syncStatus = combineSyncStatus(settings, uploadSyncStatus, dreamSyncStatus);
        deviceId = preferences.getString("device_id", UUID.randomUUID().toString());
        preferences.edit().putString("device_id", deviceId).apply();
    }

    static void createSchema(Consumer<String> execSql) {
        execSql.accept(CREATE_EVENTS_TABLE_SQL);
        execSql.accept(CREATE_PENDING_INDEX_SQL);
        execSql.accept(CREATE_VOICE_INDEX_SQL);
    }

    static void upgradeSchema(int oldVersion, Consumer<String> execSql) {
        if (oldVersion == 1) execSql.accept("ALTER TABLE events ADD COLUMN voice INTEGER NOT NULL DEFAULT 0");
        if (oldVersion < 3) execSql.accept("ALTER TABLE events ADD COLUMN english INTEGER NOT NULL DEFAULT 0");
        if (oldVersion < 4) execSql.accept(CREATE_VOICE_INDEX_SQL);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        createSchema(db::execSQL);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        upgradeSchema(oldVersion, db::execSQL);
    }

    Settings settings() { return settings; }

    String deviceId() { return deviceId; }

    static boolean isLoopbackHost(String host) {
        return "127.0.0.1".equals(host)
                || "localhost".equalsIgnoreCase(host)
                || "[::1]".equals(host)
                || "::1".equals(host);
    }

    static String normalize(String address) {
        String value = address == null ? "" : address.trim();
        if (value.isEmpty()) return "";
        final URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException error) {
            throw new ConfigException(ConfigException.Field.ADDRESS, "Invalid service address");
        }
        boolean local = isLoopbackHost(uri.getHost());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || uri.getPort() == 0 || uri.getPort() > 65535
                || !("https".equalsIgnoreCase(uri.getScheme())
                || (local && "http".equalsIgnoreCase(uri.getScheme())))) {
            throw new ConfigException(ConfigException.Field.ADDRESS, "Invalid service address");
        }
        return value.replaceFirst("/+$", "");
    }

    static Settings validate(String address, String token, boolean enable, boolean voice, boolean english, boolean dream) {
        String normalized = normalize(address);
        String trimmedToken = token == null ? "" : token.trim();
        var updated = new Settings(normalized, trimmedToken, enable, voice, english, dream);
        if (updated.uploadsEnabled() || dream) {
            if (normalized.isEmpty()) {
                throw new ConfigException(ConfigException.Field.ADDRESS, "Missing service address");
            }
            if (!isLoopbackHost(URI.create(normalized).getHost()) && trimmedToken.isEmpty()) {
                throw new ConfigException(ConfigException.Field.TOKEN, "API token required for remote service");
            }
        }
        return updated;
    }

    void configure(String address, String token, boolean enable, boolean voice, boolean english, boolean dream) {
        var previous = settings;
        var updated = validate(address, token, enable, voice, english, dream);
        settings = updated;
        pendingCounter.reset(updated);
        preferences.edit().putString("server_url", updated.address()).putString("api_token", updated.token())
                .putBoolean("share_selections", enable).putBoolean("share_voice", voice)
                .putBoolean("share_english", english).putBoolean("dream", dream).apply();
        boolean dreamChanged = dream != previous.dream()
                || !updated.address().equals(previous.address())
                || !updated.token().equals(previous.token());
        if (dreamChanged) {
            habits = new DreamHabits.Refresh();
            if (habitListener != null) habitListener.accept(habits.snapshot);
        } else if (updated.dream()) {
            habits.resetRetry();
        }
        SyncStatus combined;
        synchronized (syncStatusLock) {
            manualRetry.cancel();
            if (!updated.uploadsEnabled()) {
                uploadSyncStatus = new SyncStatus(SyncStatus.State.DISABLED, 0, "", 0, SyncStatus.Scope.NONE);
            }
            dreamSyncStatus = new SyncStatus(updated.dream() ? SyncStatus.State.IDLE : SyncStatus.State.DISABLED,
                    0, "", 0, SyncStatus.Scope.NONE);
            combined = combineSyncStatus(updated, uploadSyncStatus, dreamSyncStatus, false);
            syncStatus = combined;
        }
        notifySyncStatus(combined);
        uploads.reconfigure();
        refreshHabits();
    }

    void setHabitListener(Consumer<DreamHabits> listener) {
        habitListener = listener;
        if (listener != null) listener.accept(habits.snapshot);
    }

    SyncStatus syncStatus() { return syncStatus; }

    void setSyncStatusListener(Consumer<SyncStatus> listener) {
        syncStatusListener = listener;
        if (listener != null) listener.accept(syncStatus);
    }

    private void notifySyncStatus(SyncStatus next) {
        main.post(() -> {
            if (syncStatusListener != null) syncStatusListener.accept(next);
        });
    }

    private void updateUploadStatus(SyncStatus next) {
        SyncStatus combined;
        synchronized (syncStatusLock) {
            uploadSyncStatus = next;
            combined = combineSyncStatus(settings, uploadSyncStatus, dreamSyncStatus, manualRetry.isActive());
            syncStatus = combined;
        }
        notifySyncStatus(combined);
    }

    private void updateDreamStatusAndSettle(SyncStatus next) {
        SyncStatus combined;
        synchronized (syncStatusLock) {
            dreamSyncStatus = next;
            manualRetry.onDreamSettled();
            combined = combineSyncStatus(settings, uploadSyncStatus, dreamSyncStatus, manualRetry.isActive());
            syncStatus = combined;
        }
        notifySyncStatus(combined);
    }

    static SyncStatus statusForUploadFailure(int httpCode, String fallbackReason, int pendingCount) {
        int safePending = Math.max(0, pendingCount);
        if (httpCode == 401 || httpCode == 403) {
            return new SyncStatus(SyncStatus.State.PAUSED_AUTH, httpCode, "认证失败，请检查访问令牌",
                    safePending, SyncStatus.Scope.UPLOAD);
        }
        String reason = fallbackReason == null || fallbackReason.isEmpty() ? "服务端拒绝上传，请检查配置" : fallbackReason;
        return new SyncStatus(SyncStatus.State.PAUSED_ERROR, httpCode, reason, safePending, SyncStatus.Scope.UPLOAD);
    }

    static SyncStatus statusForDreamFailure(DreamHabits.FetchResult result) {
        if (result == null || result.ok()) {
            return new SyncStatus(SyncStatus.State.IDLE, 0, "", 0, SyncStatus.Scope.NONE);
        }
        return switch (result.failure()) {
            case NONE -> new SyncStatus(SyncStatus.State.IDLE, 0, "", 0, SyncStatus.Scope.NONE);
            case AUTH -> new SyncStatus(SyncStatus.State.PAUSED_AUTH, result.httpCode(), "认证失败，请检查访问令牌",
                    0, SyncStatus.Scope.DREAM);
            case PERMANENT -> {
                String reason = result.httpCode() == 200
                        ? "响应格式异常，请检查服务地址"
                        : result.httpCode() > 0 ? "服务端拒绝请求，请检查配置" : "配置或响应异常，请检查服务地址";
                yield new SyncStatus(SyncStatus.State.PAUSED_ERROR, result.httpCode(), reason, 0, SyncStatus.Scope.DREAM);
            }
            case TRANSIENT -> {
                String reason = result.httpCode() > 0 ? "服务端暂时不可用，将自动重试" : "网络连接异常，将自动重试";
                yield new SyncStatus(SyncStatus.State.RETRYING, result.httpCode(), reason, 0, SyncStatus.Scope.DREAM);
            }
        };
    }

    private static int stateSeverity(SyncStatus.State state) {
        return switch (state) {
            case PAUSED_AUTH -> 3;
            case PAUSED_ERROR -> 2;
            case RETRYING -> 1;
            case IDLE, DISABLED -> 0;
        };
    }

    static SyncStatus combineSyncStatus(Settings current, SyncStatus upload, SyncStatus dream) {
        return combineSyncStatus(current, upload, dream, false);
    }

    static SyncStatus combineSyncStatus(Settings current, SyncStatus upload, SyncStatus dream, boolean manualRetrying) {
        if (current == null || (!current.uploadsEnabled() && !current.dream())) {
            return new SyncStatus(SyncStatus.State.DISABLED, 0, "", 0, SyncStatus.Scope.NONE);
        }
        SyncStatus effectiveUpload = (!current.uploadsEnabled() || upload == null || upload.state() == SyncStatus.State.DISABLED)
                ? new SyncStatus(SyncStatus.State.IDLE, 0, "", 0, SyncStatus.Scope.NONE)
                : upload;
        SyncStatus effectiveDream = (!current.dream() || dream == null || dream.state() == SyncStatus.State.DISABLED)
                ? new SyncStatus(SyncStatus.State.IDLE, 0, "", 0, SyncStatus.Scope.NONE)
                : dream;
        int uploadSeverity = stateSeverity(effectiveUpload.state());
        int dreamSeverity = stateSeverity(effectiveDream.state());
        int pending = Math.max(0, effectiveUpload.pendingCount());
        if (uploadSeverity == 0 && dreamSeverity == 0) {
            return new SyncStatus(SyncStatus.State.IDLE, 0, "", pending,
                    pending > 0 ? SyncStatus.Scope.UPLOAD : SyncStatus.Scope.NONE, null, null, manualRetrying);
        }
        if (uploadSeverity > 0 && dreamSeverity == 0) {
            return new SyncStatus(effectiveUpload.state(), effectiveUpload.httpCode(), effectiveUpload.reason(),
                    pending, SyncStatus.Scope.UPLOAD, null, null, manualRetrying);
        }
        if (uploadSeverity == 0) {
            return new SyncStatus(effectiveDream.state(), effectiveDream.httpCode(), effectiveDream.reason(),
                    pending, SyncStatus.Scope.DREAM, null, null, manualRetrying);
        }
        SyncStatus uploadSnapshot = new SyncStatus(effectiveUpload.state(), effectiveUpload.httpCode(),
                effectiveUpload.reason(), pending, SyncStatus.Scope.UPLOAD);
        SyncStatus dreamSnapshot = new SyncStatus(effectiveDream.state(), effectiveDream.httpCode(),
                effectiveDream.reason(), 0, SyncStatus.Scope.DREAM);
        SyncStatus primary = uploadSeverity > dreamSeverity
                ? uploadSnapshot
                : dreamSeverity > uploadSeverity
                ? dreamSnapshot
                : (uploadSnapshot.httpCode() > 0 ? uploadSnapshot : dreamSnapshot);
        return new SyncStatus(primary.state(), primary.httpCode(), primary.reason(), pending,
                SyncStatus.Scope.BOTH, uploadSnapshot, dreamSnapshot, manualRetrying);
    }

    private static String formatBranchBanner(SyncStatus status, boolean combined) {
        int pending = Math.max(0, status.pendingCount());
        String code = status.httpCode() > 0 ? "（HTTP " + status.httpCode() + "）" : "";
        SyncStatus.Scope scope = status.scope() == null ? SyncStatus.Scope.NONE : status.scope();
        if (scope == SyncStatus.Scope.DREAM) {
            return switch (status.state()) {
                case PAUSED_AUTH -> "梦游拉取已暂停：认证失败" + code + "。请更新访问令牌后保存或重试。";
                case PAUSED_ERROR -> "梦游拉取已暂停：" + status.reason() + code + "。";
                case RETRYING -> "梦游拉取失败：" + status.reason() + code + "。";
                case IDLE, DISABLED -> "";
            };
        }
        return switch (status.state()) {
            case PAUSED_AUTH -> "上传已暂停：认证失败" + code + "，待上传 " + pending + " 条。请更新访问令牌后保存或重试。";
            case PAUSED_ERROR -> "上传已暂停：" + status.reason() + code + "，待上传 " + pending + " 条。";
            case RETRYING -> (combined ? "上传失败：" : "") + status.reason() + code + "，待上传 " + pending + " 条。";
            case IDLE -> pending > 0 ? "待上传 " + pending + " 条记录" : "";
            case DISABLED -> "";
        };
    }

    static String formatSyncBanner(SyncStatus status) {
        if (status == null || status.state() == SyncStatus.State.DISABLED) return "";
        int pending = Math.max(0, status.pendingCount());
        String code = status.httpCode() > 0 ? "（HTTP " + status.httpCode() + "）" : "";
        SyncStatus.Scope scope = status.scope() == null ? SyncStatus.Scope.NONE : status.scope();
        if (scope == SyncStatus.Scope.BOTH) {
            SyncStatus upload = status.uploadDetail();
            SyncStatus dream = status.dreamDetail();
            if (upload != null && dream != null) {
                if (upload.state() == SyncStatus.State.PAUSED_AUTH
                        && dream.state() == SyncStatus.State.PAUSED_AUTH
                        && upload.httpCode() == dream.httpCode()) {
                    return "同步与梦游拉取已暂停：认证失败" + code
                            + (pending > 0 ? "，待上传 " + pending + " 条" : "") + "。请更新访问令牌后保存或重试。";
                }
                int uploadSeverity = stateSeverity(upload.state());
                int dreamSeverity = stateSeverity(dream.state());
                boolean uploadFirst = uploadSeverity > dreamSeverity
                        || (uploadSeverity == dreamSeverity && (upload.httpCode() > 0 || dream.httpCode() == 0));
                SyncStatus first = uploadFirst ? upload : dream;
                SyncStatus second = uploadFirst ? dream : upload;
                return formatBranchBanner(first, true) + "\n" + formatBranchBanner(second, true);
            }
            return switch (status.state()) {
                case PAUSED_AUTH -> "同步与梦游拉取异常：认证失败" + code
                        + (pending > 0 ? "，待上传 " + pending + " 条" : "") + "。请更新访问令牌后保存或重试。";
                case PAUSED_ERROR, RETRYING -> "同步与梦游拉取异常：" + status.reason() + code
                        + (pending > 0 ? "，待上传 " + pending + " 条" : "") + "。";
                case IDLE -> pending > 0 ? "待上传 " + pending + " 条记录" : "";
                case DISABLED -> "";
            };
        }
        return formatBranchBanner(status, false);
    }

    static String retryButtonLabel(SyncStatus status) {
        if (status == null) return "立即重试";
        if (status.manualRetrying()) return "正在重试…";
        if (status.state() == SyncStatus.State.RETRYING) return "立即重试";
        SyncStatus.Scope scope = status.scope() == null ? SyncStatus.Scope.NONE : status.scope();
        return switch (scope) {
            case DREAM -> "重试拉取";
            case BOTH -> "立即重试";
            case UPLOAD, NONE -> "重试上传";
        };
    }

    private static final int MAX_PROBE_BODY_BYTES = 16384;

    static boolean isJsonContentType(String contentType) {
        if (contentType == null) return false;
        int semicolon = contentType.indexOf(';');
        String essence = (semicolon >= 0 ? contentType.substring(0, semicolon) : contentType).trim();
        return "application/json".equalsIgnoreCase(essence);
    }

    static boolean isValidManifestPayload(String body) {
        if (body == null || body.isEmpty()) return false;
        try {
            JSONObject payload = new JSONObject(body);
            Object protocol = payload.opt("protocol");
            Object service = payload.opt("service");
            Object version = payload.opt("version");
            Object endpoints = payload.opt("endpoints");
            return protocol instanceof String protocolStr && "jizhu-input.osmat.v1".equals(protocolStr)
                    && service instanceof String serviceStr && "jizhu-input".equals(serviceStr)
                    && version instanceof String versionStr && !versionStr.trim().isEmpty()
                    && endpoints instanceof JSONObject;
        } catch (JSONException error) {
            return false;
        }
    }

    private static String readBoundedBody(InputStream stream, int maxBytes) throws IOException {
        var out = new ByteArrayOutputStream();
        byte[] buffer = new byte[2048];
        int read;
        while ((read = stream.read(buffer)) != -1) {
            if (out.size() + read > maxBytes) return null;
            out.write(buffer, 0, read);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static VerificationResult probeConnection(Settings current) {
        HttpURLConnection connection = null;
        try {
            connection = connectApi(current, "/v1/osmat/manifest");
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "application/json");
            int code = connection.getResponseCode();
            if (code == 401 || code == 403) return new VerificationResult(VerificationResult.State.AUTH_ERROR, code);
            if (UploadRetry.transientStatus(code)) return new VerificationResult(VerificationResult.State.UNREACHABLE, code);
            if (code != 200) return new VerificationResult(VerificationResult.State.REQUEST_ERROR, code);
            if (!isJsonContentType(connection.getContentType())) {
                return new VerificationResult(VerificationResult.State.REQUEST_ERROR, 200);
            }
            String body;
            try (InputStream stream = connection.getInputStream()) {
                body = readBoundedBody(stream, MAX_PROBE_BODY_BYTES);
            }
            if (!isValidManifestPayload(body)) {
                return new VerificationResult(VerificationResult.State.REQUEST_ERROR, 200);
            }
            return new VerificationResult(VerificationResult.State.VERIFIED, 200);
        } catch (IOException | IllegalArgumentException error) {
            return new VerificationResult(VerificationResult.State.UNREACHABLE, 0);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    void verifyConnection(Settings target, Consumer<VerificationResult> callback) {
        new Thread(() -> {
            var result = probeConnection(target);
            main.post(() -> {
                if (settings == target && callback != null) callback.accept(result);
            });
        }, "jizhu-verify").start();
    }

    void refreshHabits() {
        startHabitsRefresh();
    }

    private boolean startHabitsRefresh() {
        Settings current = settings;
        var request = habits;
        if (!current.dream()) return false;
        if (!request.start(SystemClock.elapsedRealtime())) {
            return request.isFetching();
        }
        new Thread(() -> {
            var result = DreamHabits.fetchResult(current, deviceId);
            main.post(() -> finishHabits(request, result));
        }, "jizhu-habits").start();
        return true;
    }

    private void finishHabits(DreamHabits.Refresh request, DreamHabits.FetchResult result) {
        if (request != habits) return;
        request.finishResult(SystemClock.elapsedRealtime(), result);
        if (result.ok()) {
            updateDreamStatusAndSettle(new SyncStatus(SyncStatus.State.IDLE, 0, "", 0, SyncStatus.Scope.NONE));
            if (habitListener != null) habitListener.accept(result.habits());
        } else {
            if (result.httpCode() > 0) {
                Log.w("Jizhu", "Dream habits " + result.failure() + ": HTTP " + result.httpCode());
            } else {
                Log.w("Jizhu", "Dream habits " + result.failure());
            }
            updateDreamStatusAndSettle(statusForDreamFailure(result));
        }
    }

    void restoreSelections() {
        try (var rows = getReadableDatabase().rawQuery(
                "SELECT body FROM (SELECT rowid AS seq, body FROM events WHERE voice=0 AND english=0 ORDER BY rowid DESC LIMIT 200) ORDER BY seq", null)) {
            while (rows.moveToNext()) {
                try {
                    JSONObject payload = new JSONObject(rows.getString(0)).getJSONObject("payload");
                    Rime.remember(payload.optString("spelling", payload.optString("input")),
                            payload.getString("candidate").getBytes(StandardCharsets.UTF_8));
                } catch (JSONException error) {
                    Log.w("Jizhu", "Skipping invalid selection");
                }
            }
        } catch (SQLiteException error) {
            Log.w("Jizhu", "Cannot read selections");
        }
    }

    static JSONObject selectionEvent(String deviceId, String input, Rime.State selection) throws JSONException {
        if (!selection.recordable(input)) return null;
        boolean english = selection.kind().equals("english");
        String spelling = english ? selection.commit().toLowerCase(Locale.ROOT) : selection.spelling();
        return new JSONObject().put("device_id", deviceId).put("platform", "android")
                .put("language", english ? "en-US" : "zh-CN")
                .put("event_type", "candidate_accepted")
                .put("payload", new JSONObject().put("input", input).put("candidate", selection.commit())
                        .put("kind", selection.kind()).put("spelling", spelling).put("ranker_version", 4));
    }

    void accepted(String session, String app, String input, Rime.State selection, String version) {
        String candidate = selection.commit();
        String eventId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        try {
            var event = selectionEvent(deviceId, input, selection);
            if (event == null) return;
            boolean english = selection.kind().equals("english");
            if (!english) Rime.remember(selection.spelling(), candidate.getBytes(StandardCharsets.UTF_8));
            event.put("event_id", eventId).put("session_id", session).put("app_id", app)
                    .put("occurred_at", Instant.ofEpochMilli(now).toString())
                    .put("timezone", TimeZone.getDefault().getID())
                    .put("model_id", "librime").put("model_version", version);
            // A mixed phrase can later be accepted as a completion or correction.
            boolean mixed = candidate.chars().anyMatch(c -> c < 128 && Character.isLetter(c))
                    && candidate.chars().anyMatch(c -> c > 127);
            store(eventId, now, false, english, event, !mixed);
        } catch (JSONException error) {
            Log.e("Jizhu", "Invalid selection event", error);
        }
    }

    void dictated(String app, Dictation.Result result, String edited) {
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        try {
            JSONObject session = new JSONObject().put("session_id", id).put("device_id", deviceId)
                    .put("platform", "android")
                    .put("app_id", app).put("language", "zh-CN")
                    .put("started_at", Instant.ofEpochMilli(result.started()).toString())
                    .put("model_id", Dictation.MODEL).put("model_version", Dictation.VERSION);
            var records = new org.json.JSONArray();
            records.put(voiceEvent("final_transcript", result.finished()).put("final_text", result.text()));
            if (!edited.equals(result.text())) {
                records.put(voiceEvent("user_correction", now)
                        .put("final_text", result.text()).put("corrected_text", edited));
            }
            records.put(voiceEvent("session_completed", now));
            store(id, now, true, false, new JSONObject().put("session", session).put("events", records), true);
        } catch (JSONException error) {
            Log.e("Jizhu", "Invalid dictation event", error);
        }
    }

    private static JSONObject voiceEvent(String type, long time) throws JSONException {
        return new JSONObject().put("event_id", UUID.randomUUID().toString())
                .put("event_type", type).put("occurred_at", Instant.ofEpochMilli(time).toString());
    }

    // Only suggest a previously confirmed edit in the same app. Retain the
    // original transcript until the user explicitly chooses the suggestion.
    void suggest(String app, String text, Consumer<String> callback) {
        if (app == null) return;
        storage.execute(() -> {
            var history = new CorrectionHistory(text, System.currentTimeMillis());
            try (var rows = getReadableDatabase().rawQuery(SUGGEST_QUERY, null)) {
                while (rows.moveToNext()) {
                    JSONObject bundle = new JSONObject(rows.getString(1));
                    if (!app.equals(bundle.getJSONObject("session").optString("app_id"))) continue;
                    JSONObject edit = bundle.getJSONArray("events").getJSONObject(1);
                    history.add(edit.optString("final_text"), edit.optString("corrected_text"), rows.getLong(0));
                }
            } catch (JSONException | SQLiteException error) {
                Log.w("Jizhu", "Cannot read corrections");
                return;
            }
            String best = history.best();
            if (best != null) main.post(() -> callback.accept(best));
        });
    }

    private void store(String id, long now, boolean voice, boolean english, JSONObject body, boolean eligible) {
        Settings current = settings;
        boolean share = eligible && current.shares(voice, english);
        ContentValues row = new ContentValues();
        row.put("id", id);
        row.put("occurred", now);
        row.put("voice", voice);
        row.put("english", english);
        row.put("destination", share ? current.address() : null);
        row.put("body", body.toString());
        storage.execute(() -> {
            try {
                pendingCounter.recordInsert(current, share,
                        () -> getWritableDatabase().insertOrThrow("events", null, row));
                if (share) retry();
            } catch (SQLiteException error) {
                Log.e("Jizhu", "Cannot save input event: " + error.getClass().getSimpleName());
            }
        });
    }

    void retry() {
        if (settings.uploadsEnabled()) uploads.request();
    }

    void retryNow() {
        Settings current = settings;
        boolean waitUpload = current.uploadsEnabled();
        boolean waitDream = current.dream();
        if (!waitUpload && !waitDream) return;
        final int generation;
        SyncStatus combined;
        synchronized (syncStatusLock) {
            if (manualRetry.isActive()) return;
            generation = manualRetry.begin(waitUpload, waitDream);
            combined = combineSyncStatus(current, uploadSyncStatus, dreamSyncStatus, true);
            syncStatus = combined;
        }
        notifySyncStatus(combined);
        if (waitUpload) {
            uploads.reconfigure(() -> onManualUploadSettled(generation));
        }
        if (waitDream) {
            habits.resetRetry();
            if (!startHabitsRefresh()) {
                onManualDreamSettled(generation);
            }
        }
    }

    private void onManualUploadSettled(int generation) {
        SyncStatus combined;
        synchronized (syncStatusLock) {
            if (!manualRetry.onUploadSettled(generation)) return;
            combined = combineSyncStatus(settings, uploadSyncStatus, dreamSyncStatus, manualRetry.isActive());
            syncStatus = combined;
        }
        notifySyncStatus(combined);
    }

    private void onManualDreamSettled(int generation) {
        SyncStatus combined;
        synchronized (syncStatusLock) {
            if (!manualRetry.onDreamSettled(generation)) return;
            combined = combineSyncStatus(settings, uploadSyncStatus, dreamSyncStatus, manualRetry.isActive());
            syncStatus = combined;
        }
        notifySyncStatus(combined);
    }

    void refreshSyncStatus() {
        Settings current = settings;
        if (!current.uploadsEnabled()) {
            updateUploadStatus(new SyncStatus(SyncStatus.State.DISABLED, 0, "", 0, SyncStatus.Scope.NONE));
            return;
        }
        storage.execute(() -> {
            if (settings != current) return;
            int pending = pendingCounter.reconcile(current, () -> countPendingOrNull(current));
            SyncStatus prev;
            synchronized (syncStatusLock) {
                prev = uploadSyncStatus;
            }
            if (prev.state() == SyncStatus.State.PAUSED_AUTH || prev.state() == SyncStatus.State.PAUSED_ERROR) {
                if (pending == 0) {
                    updateUploadStatus(new SyncStatus(SyncStatus.State.IDLE, 0, "", 0, SyncStatus.Scope.NONE));
                } else {
                    updateUploadStatus(new SyncStatus(prev.state(), prev.httpCode(), prev.reason(), pending, SyncStatus.Scope.UPLOAD));
                }
            } else if (prev.state() == SyncStatus.State.RETRYING) {
                if (pending == 0) {
                    updateUploadStatus(new SyncStatus(SyncStatus.State.IDLE, 0, "", 0, SyncStatus.Scope.NONE));
                } else {
                    updateUploadStatus(new SyncStatus(SyncStatus.State.RETRYING, prev.httpCode(), prev.reason(), pending, SyncStatus.Scope.UPLOAD));
                }
            } else {
                updateUploadStatus(new SyncStatus(SyncStatus.State.IDLE, 0, "", pending,
                        pending > 0 ? SyncStatus.Scope.UPLOAD : SyncStatus.Scope.NONE));
            }
        });
    }

    static String pendingTypeClause(Settings current) {
        String typeClause = "";
        if (!current.enabled()) typeClause += "AND (voice=1 OR english=1) ";
        if (!current.voice()) typeClause += "AND voice=0 ";
        if (!current.english()) typeClause += "AND english=0 ";
        return typeClause;
    }

    private int countPending(SQLiteDatabase db, Settings current) {
        if (!current.uploadsEnabled() || current.address().isEmpty()) return 0;
        try (var cursor = db.rawQuery("SELECT COUNT(*) FROM events WHERE destination=? "
                + pendingTypeClause(current), new String[]{current.address()})) {
            return cursor.moveToFirst() ? cursor.getInt(0) : 0;
        }
    }

    private Integer countPendingOrNull(Settings current) {
        try {
            return countPending(getReadableDatabase(), current);
        } catch (SQLiteException error) {
            return null;
        }
    }

    static List<PendingEvent> selectBatch(List<PendingEvent> candidates, int maxItems, int maxBytes) {
        if (candidates == null || candidates.isEmpty()) return List.of();
        boolean voice = candidates.get(0).voice();
        int itemLimit = Math.max(1, maxItems);
        int byteLimit = Math.max(1, maxBytes);
        List<PendingEvent> selected = new ArrayList<>(Math.min(candidates.size(), itemLimit));
        int totalBytes = 32;
        for (PendingEvent item : candidates) {
            if (selected.size() >= itemLimit) break;
            if (item.voice() != voice) break;
            int itemBytes = item.body().getBytes(StandardCharsets.UTF_8).length + 1;
            if (!selected.isEmpty() && totalBytes + itemBytes > byteLimit) break;
            selected.add(item);
            totalBytes += itemBytes;
        }
        return selected;
    }

    record DrainStep(boolean empty, boolean aborted, int remaining) {}

    static DrainStep drainBatchStep(Settings current, PendingCounter counter, BatchFallbackState fallbackState,
                                    BooleanSupplier stillCurrent, BatchStore store)
            throws IOException, JSONException {
        boolean useBatch = fallbackState.isBatchSupported(current);
        int limit = useBatch ? MAX_BATCH_ITEMS : 1;
        List<PendingEvent> candidates = counter.peekBatchOrSeedEmpty(current, () -> store.peekPending(limit));
        if (candidates.isEmpty()) {
            return new DrainStep(true, false, 0);
        }
        if (!stillCurrent.getAsBoolean()) {
            return new DrainStep(false, true, 0);
        }
        List<PendingEvent> batch = useBatch
                ? selectBatch(candidates, MAX_BATCH_ITEMS, MAX_BATCH_BYTES)
                : List.of(candidates.get(0));
        List<String> ackedIds;
        if (useBatch) {
            if (sendBatch(current, batch)) {
                ackedIds = new ArrayList<>(batch.size());
                for (PendingEvent item : batch) ackedIds.add(item.id());
            } else {
                fallbackState.markUnsupported(current);
                if (!sendSingle(current, batch.get(0), stillCurrent)) {
                    return new DrainStep(false, true, 0);
                }
                ackedIds = List.of(batch.get(0).id());
            }
        } else {
            if (!sendSingle(current, batch.get(0), stillCurrent)) {
                return new DrainStep(false, true, 0);
            }
            ackedIds = List.of(batch.get(0).id());
        }
        int pending = counter.markUploadedAndCount(current, ackedIds.size(),
                () -> store.markUploaded(ackedIds), store::countPending);
        return new DrainStep(false, false, pending);
    }

    private Result sendNext() {
        Settings current = settings;
        if (!current.uploadsEnabled()) {
            updateUploadStatus(new SyncStatus(SyncStatus.State.DISABLED, 0, "", 0, SyncStatus.Scope.NONE));
            return Result.IDLE;
        }
        String typeClause = pendingTypeClause(current);
        try {
            SQLiteDatabase db = getWritableDatabase();
            DrainStep step = drainBatchStep(current, pendingCounter, batchFallback, () -> settings == current,
                    new BatchStore() {
                        @Override public List<PendingEvent> peekPending(int limit) {
                            List<PendingEvent> rows = new ArrayList<>();
                            try (var cursor = db.rawQuery("SELECT id, body, voice FROM events WHERE destination=? "
                                    + typeClause + "ORDER BY occurred, rowid LIMIT " + limit,
                                    new String[]{current.address()})) {
                                while (cursor.moveToNext()) {
                                    rows.add(new PendingEvent(
                                            cursor.getString(0), cursor.getString(1), cursor.getInt(2) != 0));
                                }
                            }
                            return rows;
                        }

                        @Override public void markUploaded(List<String> ids) {
                            db.beginTransaction();
                            try {
                                try (var stmt = db.compileStatement("UPDATE events SET destination=NULL WHERE id=?")) {
                                    for (String id : ids) {
                                        stmt.bindString(1, id);
                                        stmt.executeUpdateDelete();
                                    }
                                }
                                db.setTransactionSuccessful();
                            } finally {
                                db.endTransaction();
                            }
                        }

                        @Override public int countPending() {
                            return JizhuEventReporter.this.countPending(db, current);
                        }
                    });
            if (step.empty()) {
                updateUploadStatus(new SyncStatus(SyncStatus.State.IDLE, 0, "", 0, SyncStatus.Scope.NONE));
                return Result.IDLE;
            }
            if (step.aborted()) return Result.IDLE;
            int pending = step.remaining();
            updateUploadStatus(new SyncStatus(SyncStatus.State.IDLE, 0, "", pending,
                    pending > 0 ? SyncStatus.Scope.UPLOAD : SyncStatus.Scope.NONE));
            return Result.SENT;
        } catch (TransientHttpException error) {
            Log.w("Jizhu", "Retrying upload: HTTP " + error.code);
            int pending = pendingCounter.reconcile(current, () -> countPendingOrNull(current));
            updateUploadStatus(new SyncStatus(SyncStatus.State.RETRYING, error.code, "服务端暂时不可用，将自动重试",
                    pending, SyncStatus.Scope.UPLOAD));
            return Result.RETRY;
        } catch (IOException error) {
            Log.w("Jizhu", "Retrying upload: " + error.getClass().getSimpleName());
            int pending = pendingCounter.reconcile(current, () -> countPendingOrNull(current));
            updateUploadStatus(new SyncStatus(SyncStatus.State.RETRYING, 0, "网络连接异常，将自动重试",
                    pending, SyncStatus.Scope.UPLOAD));
            return Result.RETRY;
        } catch (HttpStatusException error) {
            Log.w("Jizhu", "Upload paused: HTTP " + error.code);
            int pending = pendingCounter.reconcile(current, () -> countPendingOrNull(current));
            updateUploadStatus(statusForUploadFailure(error.code, "服务端拒绝上传，请检查配置", pending));
            return Result.STOP;
        } catch (JSONException | SQLiteException | IllegalArgumentException error) {
            Log.w("Jizhu", "Upload paused: " + error.getClass().getSimpleName());
            int pending = pendingCounter.reconcile(current, () -> countPendingOrNull(current));
            updateUploadStatus(statusForUploadFailure(0, "本地数据或服务回执异常", pending));
            return Result.STOP;
        }
    }

    static HttpURLConnection connect(Settings current, String path) throws IOException {
        return connectApi(current, "/v1/input" + path);
    }

    private static HttpURLConnection connectApi(Settings current, String apiPath) throws IOException {
        var connection = (HttpURLConnection) URI.create(current.address() + apiPath).toURL().openConnection();
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(4000);
        connection.setInstanceFollowRedirects(false);
        if (!current.token().isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + current.token());
        return connection;
    }

    private static boolean drainAndCloseErrorStream(HttpURLConnection connection) {
        InputStream errorStream = connection.getErrorStream();
        if (errorStream == null) return true;
        try (InputStream stream = errorStream) {
            byte[] buffer = new byte[2048];
            int total = 0;
            int read;
            while ((read = stream.read(buffer)) != -1) {
                total += read;
                if (total > MAX_ERROR_BODY_BYTES) return false;
            }
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static JSONObject postJson(Settings current, String path, byte[] bytes)
            throws IOException, JSONException {
        var connection = connect(current, path);
        boolean keepAlive = false;
        try {
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setFixedLengthStreamingMode(bytes.length);
            try (var stream = connection.getOutputStream()) {
                stream.write(bytes);
            }
            int code = connection.getResponseCode();
            if (UploadRetry.transientStatus(code)) {
                keepAlive = drainAndCloseErrorStream(connection);
                throw new TransientHttpException(code);
            }
            if (code != 200 && code != 201) {
                keepAlive = drainAndCloseErrorStream(connection);
                throw new HttpStatusException(code);
            }
            String body;
            try (InputStream stream = connection.getInputStream()) {
                body = readBoundedBody(stream, MAX_RESPONSE_BODY_BYTES);
            }
            if (body == null) {
                throw new JSONException("Response body too large");
            }
            keepAlive = true;
            return new JSONObject(body);
        } finally {
            if (!keepAlive) connection.disconnect();
        }
    }

    static boolean sendSingle(Settings current, PendingEvent event, BooleanSupplier stillCurrent)
            throws IOException, JSONException {
        if (!stillCurrent.getAsBoolean()) return false;
        if (event.voice()) {
            var bundle = new JSONObject(event.body());
            post(current, "/voice-sessions", bundle.getJSONObject("session"), "session_id");
            var records = bundle.getJSONArray("events");
            for (int i = 0; i < records.length(); ++i) {
                if (!stillCurrent.getAsBoolean()) return false;
                post(current, "/voice-sessions/" + event.id() + "/events", records.getJSONObject(i), "event_id");
            }
        } else {
            post(current, "/events", new JSONObject(event.body()), "event_id");
        }
        return true;
    }

    static boolean sendBatch(Settings current, List<PendingEvent> batch)
            throws IOException, JSONException {
        if (batch.isEmpty()) return true;
        boolean voice = batch.get(0).voice();
        var items = new org.json.JSONArray();
        for (PendingEvent item : batch) {
            items.put(new JSONObject(item.body()));
        }
        JSONObject payload = new JSONObject().put(voice ? "sessions" : "events", items);
        String path = voice ? "/voice-sessions/batch" : "/events/batch";
        String idsKey = voice ? "session_ids" : "event_ids";
        try {
            JSONObject response = postJson(current, path, payload.toString().getBytes(StandardCharsets.UTF_8));
            org.json.JSONArray ackIds = response.optJSONArray(idsKey);
            if (ackIds == null || ackIds.length() != batch.size()) {
                throw new JSONException("Missing batch acknowledgment");
            }
            for (int i = 0; i < batch.size(); ++i) {
                if (!batch.get(i).id().equals(ackIds.optString(i))) {
                    throw new JSONException("Mismatched batch acknowledgment");
                }
            }
            return true;
        } catch (HttpStatusException error) {
            if (error.code == 404) return false;
            throw error;
        }
    }

    private static void post(Settings current, String path, JSONObject body, String key)
            throws IOException, JSONException {
        JSONObject response = postJson(current, path, body.toString().getBytes(StandardCharsets.UTF_8));
        if (!body.getString(key).equals(response.optString(key))) {
            throw new JSONException("Missing acknowledgment");
        }
    }
}
