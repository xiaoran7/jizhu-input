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
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import dev.tanner.jizhu.UploadRetry.Result;

final class JizhuEventReporter extends SQLiteOpenHelper {
    static final int SCHEMA_VERSION = 4;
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

    record SyncStatus(State state, int httpCode, String reason, int pendingCount) {
        enum State { DISABLED, IDLE, RETRYING, PAUSED_AUTH, PAUSED_ERROR }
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

    private record PendingEvent(String id, String body, boolean voice) {}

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

        int markUploadedAndCount(Settings settings, Runnable markUploaded, IntSupplier fallbackCount) {
            synchronized (dbLock) {
                markUploaded.run();
                synchronized (stateLock) {
                    if (settings != null && bound == settings && count != null) {
                        count = Math.max(0, count - 1);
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

    private final PendingCounter pendingCounter = new PendingCounter();
    private volatile Settings settings;
    private volatile SyncStatus syncStatus;
    private final Context context;
    private DreamHabits.Refresh habits = new DreamHabits.Refresh();
    private Consumer<DreamHabits> habitListener;
    private Consumer<SyncStatus> syncStatusListener;

    static synchronized JizhuEventReporter get(Context context) {
        if (instance == null) instance = new JizhuEventReporter(context.getApplicationContext());
        return instance;
    }

    private JizhuEventReporter(Context context) {
        super(context, "selection.db", null, SCHEMA_VERSION);
        this.context = context;
        preferences = context.getSharedPreferences("jizhu_input", Context.MODE_PRIVATE);
        settings = new Settings(preferences.getString("server_url", ""), preferences.getString("api_token", ""),
                preferences.getBoolean("share_selections", false), preferences.getBoolean("share_voice", false),
                preferences.getBoolean("share_english", false), preferences.getBoolean("dream", false));
        pendingCounter.reset(settings);
        syncStatus = new SyncStatus(settings.uploadsEnabled() ? SyncStatus.State.IDLE : SyncStatus.State.DISABLED, 0, "", 0);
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
        if (!updated.uploadsEnabled()) {
            publishSyncStatus(new SyncStatus(SyncStatus.State.DISABLED, 0, "", 0));
        }
        uploads.reconfigure();
        if (dream != previous.dream() || !updated.address().equals(previous.address()) || !updated.token().equals(previous.token())) {
            habits = new DreamHabits.Refresh();
            if (habitListener != null) habitListener.accept(habits.snapshot);
        }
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

    private void publishSyncStatus(SyncStatus next) {
        syncStatus = next;
        main.post(() -> {
            if (syncStatusListener != null) syncStatusListener.accept(next);
        });
    }

    static SyncStatus statusForUploadFailure(int httpCode, String fallbackReason, int pendingCount) {
        int safePending = Math.max(0, pendingCount);
        if (httpCode == 401 || httpCode == 403) {
            return new SyncStatus(SyncStatus.State.PAUSED_AUTH, httpCode, "认证失败，请检查访问令牌", safePending);
        }
        String reason = fallbackReason == null || fallbackReason.isEmpty() ? "服务端拒绝上传，请检查配置" : fallbackReason;
        return new SyncStatus(SyncStatus.State.PAUSED_ERROR, httpCode, reason, safePending);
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
        return out.toString(StandardCharsets.UTF_8);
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
        Settings current = settings;
        var request = habits;
        if (!current.dream() || !request.start(SystemClock.elapsedRealtime())) return;
        new Thread(() -> {
            try {
                var result = DreamHabits.fetch(current, deviceId);
                main.post(() -> finishHabits(request, result));
            } catch (IOException | JSONException | IllegalArgumentException error) {
                main.post(() -> finishHabits(request, null));
            }
        }, "jizhu-habits").start();
    }

    private void finishHabits(DreamHabits.Refresh request, DreamHabits result) {
        if (request != habits) return;
        request.finish(SystemClock.elapsedRealtime(), result);
        if (result == null) {
            Toast.makeText(context, "梦游拉取失败，请检查网络、服务地址和令牌", Toast.LENGTH_LONG).show();
        } else if (habitListener != null) {
            habitListener.accept(result);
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
        return new JSONObject().put("device_id", deviceId).put("language", english ? "en-US" : "zh-CN")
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
        if (settings.uploadsEnabled()) uploads.reconfigure();
    }

    void refreshSyncStatus() {
        Settings current = settings;
        if (!current.uploadsEnabled()) {
            publishSyncStatus(new SyncStatus(SyncStatus.State.DISABLED, 0, "", 0));
            return;
        }
        storage.execute(() -> {
            if (settings != current) return;
            int pending = pendingCounter.reconcile(current, () -> countPendingOrNull(current));
            SyncStatus prev = syncStatus;
            if (prev.state() == SyncStatus.State.PAUSED_AUTH || prev.state() == SyncStatus.State.PAUSED_ERROR) {
                if (pending == 0) {
                    publishSyncStatus(new SyncStatus(SyncStatus.State.IDLE, 0, "", 0));
                } else {
                    publishSyncStatus(new SyncStatus(prev.state(), prev.httpCode(), prev.reason(), pending));
                }
            } else if (prev.state() == SyncStatus.State.RETRYING) {
                if (pending == 0) {
                    publishSyncStatus(new SyncStatus(SyncStatus.State.IDLE, 0, "", 0));
                } else {
                    publishSyncStatus(new SyncStatus(SyncStatus.State.RETRYING, prev.httpCode(), prev.reason(), pending));
                }
            } else {
                publishSyncStatus(new SyncStatus(SyncStatus.State.IDLE, 0, "", pending));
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

    private Result sendNext() {
        Settings current = settings;
        if (!current.uploadsEnabled()) {
            publishSyncStatus(new SyncStatus(SyncStatus.State.DISABLED, 0, "", 0));
            return Result.IDLE;
        }
        String typeClause = pendingTypeClause(current);
        try {
            SQLiteDatabase db = getWritableDatabase();
            PendingEvent next = pendingCounter.peekOrSeedEmpty(current, () -> {
                try (var cursor = db.rawQuery("SELECT id, body, voice FROM events WHERE destination=? "
                        + typeClause + "ORDER BY occurred, rowid LIMIT 1", new String[]{current.address()})) {
                    if (!cursor.moveToFirst()) return null;
                    return new PendingEvent(cursor.getString(0), cursor.getString(1), cursor.getInt(2) != 0);
                }
            });
            if (next == null) {
                publishSyncStatus(new SyncStatus(SyncStatus.State.IDLE, 0, "", 0));
                return Result.IDLE;
            }
            if (settings != current) return Result.IDLE;
            if (next.voice()) {
                var bundle = new JSONObject(next.body());
                post(current, "/voice-sessions", bundle.getJSONObject("session"), "session_id");
                var records = bundle.getJSONArray("events");
                for (int i = 0; i < records.length(); ++i) {
                    if (settings != current) return Result.IDLE;
                    post(current, "/voice-sessions/" + next.id() + "/events", records.getJSONObject(i), "event_id");
                }
            } else post(current, "/events", new JSONObject(next.body()), "event_id");
            int pending = pendingCounter.markUploadedAndCount(current,
                    () -> db.execSQL("UPDATE events SET destination=NULL WHERE id=?", new Object[]{next.id()}),
                    () -> countPending(db, current));
            publishSyncStatus(new SyncStatus(SyncStatus.State.IDLE, 0, "", pending));
            return Result.SENT;
        } catch (TransientHttpException error) {
            Log.w("Jizhu", "Retrying upload: HTTP " + error.code);
            int pending = pendingCounter.reconcile(current, () -> countPendingOrNull(current));
            publishSyncStatus(new SyncStatus(SyncStatus.State.RETRYING, error.code, "服务端暂时不可用，将自动重试",
                    pending));
            return Result.RETRY;
        } catch (IOException error) {
            Log.w("Jizhu", "Retrying upload: " + error.getClass().getSimpleName());
            int pending = pendingCounter.reconcile(current, () -> countPendingOrNull(current));
            publishSyncStatus(new SyncStatus(SyncStatus.State.RETRYING, 0, "网络连接异常，将自动重试",
                    pending));
            return Result.RETRY;
        } catch (HttpStatusException error) {
            Log.w("Jizhu", "Upload paused: HTTP " + error.code);
            int pending = pendingCounter.reconcile(current, () -> countPendingOrNull(current));
            publishSyncStatus(statusForUploadFailure(error.code, "服务端拒绝上传，请检查配置", pending));
            return Result.STOP;
        } catch (JSONException | SQLiteException | IllegalArgumentException error) {
            Log.w("Jizhu", "Upload paused: " + error.getClass().getSimpleName());
            int pending = pendingCounter.reconcile(current, () -> countPendingOrNull(current));
            publishSyncStatus(statusForUploadFailure(0, "本地数据或服务回执异常", pending));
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

    private static void post(Settings current, String path, JSONObject body, String key)
            throws IOException, JSONException {
        var connection = connect(current, path);
        try {
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (var stream = connection.getOutputStream()) {
                stream.write(bytes);
            }
            int code = connection.getResponseCode();
            if (UploadRetry.transientStatus(code)) throw new TransientHttpException(code);
            if (code != 200 && code != 201) throw new HttpStatusException(code);
            try (var reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                String result = reader.readLine();
                if (result == null || !body.getString(key).equals(new JSONObject(result).optString(key))) {
                    throw new JSONException("Missing acknowledgment");
                }
            }
        } finally {
            connection.disconnect();
        }
    }
}
