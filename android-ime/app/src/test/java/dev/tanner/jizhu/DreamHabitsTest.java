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
            assertEquals(3, DreamHabits.fetch(settings, event.getString("device_id")).triples.length);
            String headers = request.get(5, TimeUnit.SECONDS);
            assertTrue(headers.startsWith("GET /v1/input/habits?device_id=test-android HTTP/"));
            assertTrue(headers.contains("Authorization: Bearer " + settings.token()));
        }
    }
}
