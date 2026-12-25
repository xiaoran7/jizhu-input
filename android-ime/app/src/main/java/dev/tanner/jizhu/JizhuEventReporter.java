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
import java.io.IOException;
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
    record Settings(String address, String token, boolean enabled, boolean voice, boolean english, boolean dream) {
        boolean uploadsEnabled() { return enabled || voice || english; }

        boolean shares(boolean dictation, boolean englishChoice) {
            return dictation ? voice : englishChoice ? english : enabled;
        }
    }
    private volatile Settings settings;
    private final Context context;
    private DreamHabits.Refresh habits = new DreamHabits.Refresh();
    private Consumer<DreamHabits> habitListener;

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

    static String normalize(String address) {
        String value = address.trim();
        if (value.isEmpty()) return "";
        URI uri = URI.create(value);
        boolean local = "127.0.0.1".equals(uri.getHost()) || "localhost".equalsIgnoreCase(uri.getHost());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || uri.getPort() == 0 || uri.getPort() > 65535
                || !("https".equalsIgnoreCase(uri.getScheme())
                || (local && "http".equalsIgnoreCase(uri.getScheme())))) {
            throw new IllegalArgumentException("Invalid service address");
        }
        return value.replaceFirst("/+$", "");
    }

    void configure(String address, String token, boolean enable, boolean voice, boolean english, boolean dream) {
        String normalized = normalize(address);
        var previous = settings;
        var updated = new Settings(normalized, token.trim(), enable, voice, english, dream);
        if ((updated.uploadsEnabled() || dream) && normalized.isEmpty()) throw new IllegalArgumentException("Missing service address");
        settings = updated;
        preferences.edit().putString("server_url", normalized).putString("api_token", token.trim())
                .putBoolean("share_selections", enable).putBoolean("share_voice", voice)
                .putBoolean("share_english", english).putBoolean("dream", dream).apply();
        uploads.reconfigure();
        if (dream != previous.dream() || !normalized.equals(previous.address()) || !updated.token().equals(previous.token())) {
            habits = new DreamHabits.Refresh();
            if (habitListener != null) habitListener.accept(habits.snapshot);
        }
        refreshHabits();
    }

    void setHabitListener(Consumer<DreamHabits> listener) {
        habitListener = listener;
        if (listener != null) listener.accept(habits.snapshot);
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
                getWritableDatabase().insertOrThrow("events", null, row);
                if (share) retry();
            } catch (SQLiteException error) {
                Log.e("Jizhu", "Cannot save input event: " + error.getClass().getSimpleName());
            }
        });
    }

    void retry() {
        if (settings.uploadsEnabled()) uploads.request();
    }

    private Result sendNext() {
        Settings current = settings;
        if (!current.uploadsEnabled()) return Result.IDLE;
        String typeClause = "";
        if (!current.enabled()) typeClause += "AND (voice=1 OR english=1) ";
        if (!current.voice()) typeClause += "AND voice=0 ";
        if (!current.english()) typeClause += "AND english=0 ";
        try {
            SQLiteDatabase db = getWritableDatabase();
            String id;
            String body;
            boolean voice;
            try (var cursor = db.rawQuery("SELECT id, body, voice FROM events WHERE destination=? "
                    + typeClause + "ORDER BY occurred, rowid LIMIT 1", new String[]{current.address()})) {
                if (!cursor.moveToFirst()) return Result.IDLE;
                id = cursor.getString(0);
                body = cursor.getString(1);
                voice = cursor.getInt(2) != 0;
            }
            if (settings != current) return Result.IDLE;
            if (voice) {
                var bundle = new JSONObject(body);
                post(current, "/voice-sessions", bundle.getJSONObject("session"), "session_id");
                var records = bundle.getJSONArray("events");
                for (int i = 0; i < records.length(); ++i) {
                    if (settings != current) return Result.IDLE;
                    post(current, "/voice-sessions/" + id + "/events", records.getJSONObject(i), "event_id");
                }
            } else post(current, "/events", new JSONObject(body), "event_id");
            db.execSQL("UPDATE events SET destination=NULL WHERE id=?", new Object[]{id});
            return Result.SENT;
        } catch (IOException error) {
            Log.w("Jizhu", "Retrying upload: " + error.getClass().getSimpleName());
            return Result.RETRY;
        } catch (JSONException | SQLiteException | IllegalArgumentException error) {
            Log.w("Jizhu", "Upload paused: " + error.getClass().getSimpleName());
            return Result.STOP;
        }
    }

    static HttpURLConnection connect(Settings current, String path) throws IOException {
        var connection = (HttpURLConnection) URI.create(current.address() + "/v1/input" + path).toURL().openConnection();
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
            if (UploadRetry.transientStatus(code)) throw new IOException("HTTP " + code);
            if (code != 200 && code != 201) throw new IllegalArgumentException("HTTP " + code);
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
