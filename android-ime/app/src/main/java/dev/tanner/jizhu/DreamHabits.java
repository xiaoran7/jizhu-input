package dev.tanner.jizhu;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

final class DreamHabits {
    static final DreamHabits EMPTY = new DreamHabits(0, new byte[0][]);
    final long version;
    // Flat UTF-8 triples keep supplementary Han characters intact across JNI.
    final byte[][] triples;

    private DreamHabits(long version, byte[][] triples) {
        this.version = version;
        this.triples = triples;
    }

    static DreamHabits fetch(JizhuEventReporter.Settings current, String deviceId)
            throws IOException, JSONException {
        var connection = JizhuEventReporter.connect(current, "/habits?device_id=" + deviceId);
        try {
            connection.setRequestMethod("GET");
            if (connection.getResponseCode() != 200) throw new IOException("Unexpected habits response");
            try (var reader = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                var body = new StringBuilder();
                char[] buffer = new char[2048];
                int size;
                while ((size = reader.read(buffer)) != -1) {
                    if (body.length() + size > 65536) throw new IOException("Habits response too large");
                    body.append(buffer, 0, size);
                }
                return parse(new JSONObject(body.toString()));
            }
        } finally {
            connection.disconnect();
        }
    }

    static DreamHabits parse(JSONObject body) throws JSONException {
        Object version = body.get("version");
        if (!(version instanceof Integer || version instanceof Long) || ((Number) version).longValue() < 0) {
            throw new JSONException("Invalid habits version");
        }
        JSONArray habits = body.getJSONArray("habits");
        if (habits.length() > 32) throw new JSONException("Too many habits");
        byte[][] triples = new byte[habits.length() * 3][];
        for (int i = 0; i < habits.length(); i++) {
            JSONObject item = habits.getJSONObject(i);
            if (!(item.get("text") instanceof String text) || !(item.get("kind") instanceof String kind)
                    || !(item.get("spelling") instanceof String spelling) || !valid(text, kind, spelling)) {
                throw new JSONException("Invalid habit");
            }
            triples[3 * i] = text.getBytes(StandardCharsets.UTF_8);
            triples[3 * i + 1] = kind.getBytes(StandardCharsets.UTF_8);
            triples[3 * i + 2] = spelling.getBytes(StandardCharsets.UTF_8);
        }
        return new DreamHabits(((Number) version).longValue(), triples);
    }

    static boolean valid(String text, String kind, String spelling) {
        if (!spelling.matches("[a-z]{1,64}")) return false;
        return switch (kind) {
            case "english" -> text.matches("[A-Za-z]{2,32}");
            case "pinyin" -> text.codePointCount(0, text.length()) <= 16 && !text.isEmpty()
                    && text.codePoints().allMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN);
            default -> false;
        };
    }

    // Main thread only. A new site or consent change invalidates outstanding responses.
    static final class Refresh {
        private long next;
        private boolean fetching;
        DreamHabits snapshot = EMPTY;

        boolean start(long now) {
            if (fetching || now < next) return false;
            fetching = true;
            return true;
        }

        void finish(long now, DreamHabits result) {
            fetching = false;
            next = now + TimeUnit.MINUTES.toMillis(result == null ? 1 : 5);
            if (result != null) snapshot = result;
        }
    }
}
