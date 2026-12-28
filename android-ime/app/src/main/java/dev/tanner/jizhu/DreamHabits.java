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

    enum Failure { NONE, TRANSIENT, AUTH, PERMANENT }

    record FetchResult(Failure failure, DreamHabits habits, int httpCode) {
        static FetchResult ok(DreamHabits habits) {
            return new FetchResult(Failure.NONE, habits, 200);
        }

        static FetchResult transientError(int httpCode) {
            return new FetchResult(Failure.TRANSIENT, null, httpCode);
        }

        static FetchResult authError(int httpCode) {
            return new FetchResult(Failure.AUTH, null, httpCode);
        }

        static FetchResult permanentError(int httpCode) {
            return new FetchResult(Failure.PERMANENT, null, httpCode);
        }

        boolean ok() {
            return failure == Failure.NONE && habits != null;
        }
    }

    static final class FetchException extends IOException {
        final Failure failure;
        final int httpCode;

        FetchException(Failure failure, int httpCode, String message) {
            super(message);
            this.failure = failure;
            this.httpCode = httpCode;
        }
    }

    static DreamHabits fetch(JizhuEventReporter.Settings current, String deviceId)
            throws IOException, JSONException {
        var connection = JizhuEventReporter.connect(current, "/habits?device_id=" + deviceId + "&platform=android");
        try {
            connection.setRequestMethod("GET");
            int code = connection.getResponseCode();
            if (code == 401 || code == 403) throw new FetchException(Failure.AUTH, code, "HTTP " + code);
            if (UploadRetry.transientStatus(code)) throw new FetchException(Failure.TRANSIENT, code, "HTTP " + code);
            if (code != 200) throw new FetchException(Failure.PERMANENT, code, "HTTP " + code);
            try (var reader = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                var body = new StringBuilder();
                char[] buffer = new char[2048];
                int size;
                while ((size = reader.read(buffer)) != -1) {
                    if (body.length() + size > 65536) {
                        throw new FetchException(Failure.PERMANENT, 200, "Habits response too large");
                    }
                    body.append(buffer, 0, size);
                }
                return parse(new JSONObject(body.toString()));
            }
        } finally {
            connection.disconnect();
        }
    }

    static FetchResult fetchResult(JizhuEventReporter.Settings current, String deviceId) {
        try {
            return FetchResult.ok(fetch(current, deviceId));
        } catch (FetchException error) {
            return new FetchResult(error.failure, null, error.httpCode);
        } catch (JSONException error) {
            return FetchResult.permanentError(200);
        } catch (IOException error) {
            return FetchResult.transientError(0);
        } catch (IllegalArgumentException error) {
            return FetchResult.permanentError(0);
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
        static final int[] BACKOFF_MINUTES = {1, 5, 15, 60};
        private long next;
        private boolean fetching;
        private int failureStep;
        private boolean paused;
        private FetchResult lastFailure;
        DreamHabits snapshot = EMPTY;

        boolean start(long now) {
            if (fetching || paused || now < next) return false;
            fetching = true;
            return true;
        }

        void finish(long now, DreamHabits result) {
            finishResult(now, result == null ? FetchResult.transientError(0) : FetchResult.ok(result));
        }

        void finishResult(long now, FetchResult result) {
            fetching = false;
            if (result != null && result.ok()) {
                snapshot = result.habits();
                failureStep = 0;
                paused = false;
                lastFailure = null;
                next = now + TimeUnit.MINUTES.toMillis(5);
                return;
            }
            FetchResult failure = result == null ? FetchResult.transientError(0) : result;
            lastFailure = failure;
            if (failure.failure() == Failure.TRANSIENT) {
                int minutes = BACKOFF_MINUTES[Math.min(failureStep, BACKOFF_MINUTES.length - 1)];
                failureStep = Math.min(failureStep + 1, BACKOFF_MINUTES.length - 1);
                paused = false;
                next = now + TimeUnit.MINUTES.toMillis(minutes);
            } else {
                paused = true;
            }
        }

        void resetRetry() {
            next = 0;
            failureStep = 0;
            paused = false;
            lastFailure = null;
        }

        boolean isFetching() {
            return fetching;
        }

        boolean isPaused() {
            return paused;
        }

        FetchResult lastFailure() {
            return lastFailure;
        }
    }
}
