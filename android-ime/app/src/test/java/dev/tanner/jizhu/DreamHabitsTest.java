package dev.tanner.jizhu;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class DreamHabitsTest {
    private static JSONObject snapshot(int count) throws JSONException {
        var habits = new JSONArray();
        for (int i = 0; i < count; i++) {
            habits.put(new JSONObject().put("text", "机杼").put("kind", "pinyin").put("spelling", "jizhu"));
        }
        return new JSONObject().put("version", 0).put("habits", habits);
    }

    @Test public void validatesWholeSnapshotBeforeReplacement() throws Exception {
        var result = DreamHabits.parse(snapshot(32));
        assertEquals(0, result.version);
        assertEquals(96, result.triples.length);
        assertEquals("机杼", new String(result.triples[0], StandardCharsets.UTF_8));
        assertEquals("pinyin", new String(result.triples[1], StandardCharsets.UTF_8));
        assertEquals("jizhu", new String(result.triples[2], StandardCharsets.UTF_8));
        assertThrows(JSONException.class, () -> DreamHabits.parse(snapshot(33)));
        for (Object invalid : new Object[]{-1, "0", 1.5}) {
            assertThrows(JSONException.class, () -> DreamHabits.parse(snapshot(1).put("version", invalid)));
        }
        var bad = snapshot(2);
        bad.getJSONArray("habits").getJSONObject(1).put("text", "中文123");
        assertThrows(JSONException.class, () -> DreamHabits.parse(bad));
    }

    @Test public void boundsUseHanCodePointsAndAsciiSpellings() {
        assertTrue(DreamHabits.valid("𠮷".repeat(16), "pinyin", "a".repeat(64)));
        assertFalse(DreamHabits.valid("杼".repeat(17), "pinyin", "a"));
        assertFalse(DreamHabits.valid("", "pinyin", "a"));
        assertTrue(DreamHabits.valid("Hi", "english", "hi"));
        assertTrue(DreamHabits.valid("a".repeat(32), "english", "x"));
        assertFalse(DreamHabits.valid("a".repeat(33), "english", "x"));
        assertFalse(DreamHabits.valid("i", "english", "i"));
        assertFalse(DreamHabits.valid("x1", "english", "x"));
        assertFalse(DreamHabits.valid("ok", "other", "ok"));
        for (String spelling : new String[]{"", "a".repeat(65), "UP", "a1", "a'b"}) {
            assertFalse(DreamHabits.valid("ok", "english", spelling));
        }
    }

    @Test public void throttlesBothEntryPointsAndAcceptsEmptySameVersion() throws Exception {
        var refresh = new DreamHabits.Refresh();
        assertTrue(refresh.start(0));
        assertFalse(refresh.start(1));
        refresh.finish(2, DreamHabits.parse(snapshot(1)));
        assertFalse(refresh.start(300001));
        assertTrue(refresh.start(300002));
        refresh.finish(300003, null);
        assertEquals(3, refresh.snapshot.triples.length);
        assertFalse(refresh.start(300004));
        assertTrue(refresh.start(360003));
        refresh.finish(360004, DreamHabits.parse(snapshot(0)));
        assertEquals(0, refresh.snapshot.triples.length);
    }

    @Test public void downloadUsesSelectionDeviceAndBearer() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var request = new FutureTask<>(() -> {
                try (var socket = server.accept()) {
                    socket.setSoTimeout(4000);
                    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    var headers = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) headers.append(line).append('\n');
                    String response = "HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n" + snapshot(1);
                    socket.getOutputStream().write(response.getBytes(StandardCharsets.UTF_8));
                    return headers.toString();
                }
            });
            new Thread(request).start();
            var settings = new JizhuEventReporter.Settings("http://127.0.0.1:" + server.getLocalPort(),
                    "test-token", false, false, false, true);
            var choice = new Rime.State("", "", "Hello", new String[0], false, false, "", "english", "hello");
            var event = JizhuEventReporter.selectionEvent("test-android", "Hel", choice);
            assertEquals("android", event.getString("platform"));
            assertEquals(3, DreamHabits.fetch(settings, event.getString("device_id")).triples.length);
            String headers = request.get(5, TimeUnit.SECONDS);
            assertTrue(headers.startsWith("GET /v1/input/habits?device_id=test-android&platform=android HTTP/"));
            assertTrue(headers.contains("Authorization: Bearer " + settings.token()));
        }
    }

    @Test public void transientFailuresUseSteppedBackoffAndResetOnSuccessOrManualRetry() throws Exception {
        var refresh = new DreamHabits.Refresh();
        long now = 0;
        assertTrue(refresh.start(now));
        var initial = DreamHabits.parse(snapshot(1));
        refresh.finishResult(now, DreamHabits.FetchResult.ok(initial));
        now += TimeUnit.MINUTES.toMillis(5);

        int[] expectedMinutes = {1, 5, 15, 60, 60};
        for (int minutes : expectedMinutes) {
            assertTrue(refresh.start(now));
            refresh.finishResult(now, DreamHabits.FetchResult.transientError(503));
            assertFalse(refresh.isPaused());
            assertEquals(3, refresh.snapshot.triples.length);
            assertEquals(503, refresh.lastFailure().httpCode());
            assertFalse(refresh.start(now + TimeUnit.MINUTES.toMillis(minutes) - 1));
            now += TimeUnit.MINUTES.toMillis(minutes);
        }

        // Success resets backoff step back to 1 minute.
        assertTrue(refresh.start(now));
        refresh.finishResult(now, DreamHabits.FetchResult.ok(DreamHabits.parse(snapshot(2))));
        assertEquals(6, refresh.snapshot.triples.length);
        assertNull(refresh.lastFailure());
        now += TimeUnit.MINUTES.toMillis(5);

        assertTrue(refresh.start(now));
        refresh.finishResult(now, DreamHabits.FetchResult.transientError(0));
        assertFalse(refresh.start(now + TimeUnit.MINUTES.toMillis(1) - 1));

        // Manual retry clears backoff immediately while keeping snapshot.
        refresh.resetRetry();
        assertNull(refresh.lastFailure());
        assertEquals(6, refresh.snapshot.triples.length);
        assertTrue(refresh.start(now + 10));
        refresh.finishResult(now + 10, DreamHabits.FetchResult.transientError(429));
        assertFalse(refresh.start(now + 10 + TimeUnit.MINUTES.toMillis(1) - 1));
        assertTrue(refresh.start(now + 10 + TimeUnit.MINUTES.toMillis(1)));
    }

    @Test public void authAndPermanentErrorsPauseImmediatelyUntilManualRetry() throws Exception {
        for (DreamHabits.FetchResult failure : new DreamHabits.FetchResult[]{
                DreamHabits.FetchResult.authError(401),
                DreamHabits.FetchResult.authError(403),
                DreamHabits.FetchResult.permanentError(404),
                DreamHabits.FetchResult.permanentError(200)
        }) {
            var refresh = new DreamHabits.Refresh();
            assertTrue(refresh.start(0));
            refresh.finishResult(10, DreamHabits.FetchResult.ok(DreamHabits.parse(snapshot(1))));
            long next = 10 + TimeUnit.MINUTES.toMillis(5);
            assertTrue(refresh.start(next));
            refresh.finishResult(next, failure);
            assertTrue(refresh.isPaused());
            assertEquals(3, refresh.snapshot.triples.length);
            assertEquals(failure, refresh.lastFailure());
            assertFalse(refresh.start(next + TimeUnit.HOURS.toMillis(24)));

            refresh.resetRetry();
            assertFalse(refresh.isPaused());
            assertNull(refresh.lastFailure());
            assertEquals(3, refresh.snapshot.triples.length);
            assertTrue(refresh.start(next + 1));
        }
    }

    private static DreamHabits.FetchResult fetchWithStatus(int status, String body) throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var responder = new Thread(() -> {
                try (var socket = server.accept()) {
                    socket.setSoTimeout(4000);
                    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) {
                        // Drain request headers.
                    }
                    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                    String headers = "HTTP/1.1 " + status + " Status\r\n"
                            + "Content-Type: application/json; charset=utf-8\r\n"
                            + "Content-Length: " + payload.length + "\r\n"
                            + "Connection: close\r\n\r\n";
                    socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().write(payload);
                } catch (Exception ignored) {
                }
            });
            responder.start();
            var settings = new JizhuEventReporter.Settings("http://127.0.0.1:" + server.getLocalPort(),
                    "secret-token", false, false, false, true);
            var result = DreamHabits.fetchResult(settings, "test-device");
            responder.join(4000);
            return result;
        }
    }

    @Test public void fetchResultClassifiesHttpAndPayloadResponses() throws Exception {
        var ok = fetchWithStatus(200, snapshot(1).toString());
        assertTrue(ok.ok());
        assertEquals(DreamHabits.Failure.NONE, ok.failure());
        assertEquals(200, ok.httpCode());
        assertEquals(3, ok.habits().triples.length);

        for (int authCode : new int[]{401, 403}) {
            var auth = fetchWithStatus(authCode, "{\"error\":\"unauthorized\"}");
            assertFalse(auth.ok());
            assertEquals(DreamHabits.Failure.AUTH, auth.failure());
            assertEquals(authCode, auth.httpCode());
        }

        for (int transientCode : new int[]{408, 429, 500, 503}) {
            var transientErr = fetchWithStatus(transientCode, "{\"error\":\"busy\"}");
            assertFalse(transientErr.ok());
            assertEquals(DreamHabits.Failure.TRANSIENT, transientErr.failure());
            assertEquals(transientCode, transientErr.httpCode());
        }

        for (int permanentCode : new int[]{400, 404}) {
            var permanent = fetchWithStatus(permanentCode, "{\"error\":\"not found\"}");
            assertFalse(permanent.ok());
            assertEquals(DreamHabits.Failure.PERMANENT, permanent.failure());
            assertEquals(permanentCode, permanent.httpCode());
        }

        var malformed = fetchWithStatus(200, "{not-valid-json");
        assertFalse(malformed.ok());
        assertEquals(DreamHabits.Failure.PERMANENT, malformed.failure());
        assertEquals(200, malformed.httpCode());

        var invalidPayload = fetchWithStatus(200, "{\"version\":-1,\"habits\":[]}");
        assertFalse(invalidPayload.ok());
        assertEquals(DreamHabits.Failure.PERMANENT, invalidPayload.failure());
        assertEquals(200, invalidPayload.httpCode());

        int closedPort;
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            closedPort = server.getLocalPort();
        }
        var offline = DreamHabits.fetchResult(
                new JizhuEventReporter.Settings("http://127.0.0.1:" + closedPort, "token", false, false, false, true),
                "test-device");
        assertFalse(offline.ok());
        assertEquals(DreamHabits.Failure.TRANSIENT, offline.failure());
        assertEquals(0, offline.httpCode());
    }
}
