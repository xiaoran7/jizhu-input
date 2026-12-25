package dev.tanner.jizhu;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class SyncHealthTest {
    @Test public void validateRejectsEmptyTokenOnRemoteHttpsWhenAnySyncOrDreamEnabled() {
        boolean[][] combos = {
                {true, false, false, false},
                {false, true, false, false},
                {false, false, true, false},
                {false, false, false, true},
        };
        for (boolean[] flags : combos) {
            JizhuEventReporter.ConfigException error = assertThrows(JizhuEventReporter.ConfigException.class,
                    () -> JizhuEventReporter.validate("https://sync.example.com", "   ",
                            flags[0], flags[1], flags[2], flags[3]));
            assertEquals(JizhuEventReporter.ConfigException.Field.TOKEN, error.field);
        }

        // Valid remote HTTPS with token passes.
        var ok = JizhuEventReporter.validate("https://sync.example.com/", " my-token ",
                true, false, false, false);
        assertEquals("https://sync.example.com", ok.address());
        assertEquals("my-token", ok.token());

        // Empty token is allowed when all sync and dream switches are off.
        var disabled = JizhuEventReporter.validate("https://sync.example.com", "",
                false, false, false, false);
        assertEquals("https://sync.example.com", disabled.address());
        assertEquals("", disabled.token());
    }

    @Test public void validateAllowsEmptyTokenForLoopbackAndRejectsInvalidAddress() {
        for (String loopback : new String[]{
                "http://127.0.0.1:4393",
                "http://localhost:4393",
                "https://localhost:4393",
                "http://[::1]:4393"
        }) {
            var settings = JizhuEventReporter.validate(loopback, "", true, false, false, true);
            assertEquals(loopback, settings.address());
            assertEquals("", settings.token());
        }

        JizhuEventReporter.ConfigException missingAddress = assertThrows(JizhuEventReporter.ConfigException.class,
                () -> JizhuEventReporter.validate("  ", "token", true, false, false, false));
        assertEquals(JizhuEventReporter.ConfigException.Field.ADDRESS, missingAddress.field);

        JizhuEventReporter.ConfigException httpRemote = assertThrows(JizhuEventReporter.ConfigException.class,
                () -> JizhuEventReporter.validate("http://sync.example.com", "token", true, false, false, false));
        assertEquals(JizhuEventReporter.ConfigException.Field.ADDRESS, httpRemote.field);
    }

    @Test public void statusForUploadFailureClassifiesAuthAndRequestErrorsWithoutLeakingSecrets() {
        var auth401 = JizhuEventReporter.statusForUploadFailure(401, "ignored", 7);
        assertEquals(JizhuEventReporter.SyncStatus.State.PAUSED_AUTH, auth401.state());
        assertEquals(401, auth401.httpCode());
        assertEquals(7, auth401.pendingCount());

        var auth403 = JizhuEventReporter.statusForUploadFailure(403, "ignored", 2);
        assertEquals(JizhuEventReporter.SyncStatus.State.PAUSED_AUTH, auth403.state());
        assertEquals(403, auth403.httpCode());
        assertEquals(2, auth403.pendingCount());

        var bad400 = JizhuEventReporter.statusForUploadFailure(400, "服务端拒绝上传，请检查配置", 3);
        assertEquals(JizhuEventReporter.SyncStatus.State.PAUSED_ERROR, bad400.state());
        assertEquals(400, bad400.httpCode());
        assertEquals(3, bad400.pendingCount());

        var negativePending = JizhuEventReporter.statusForUploadFailure(0, "", -5);
        assertEquals(JizhuEventReporter.SyncStatus.State.PAUSED_ERROR, negativePending.state());
        assertEquals(0, negativePending.pendingCount());
        assertFalse(negativePending.reason().isEmpty());
    }

    private static JizhuEventReporter.VerificationResult probeWithStatus(int httpStatus, String token,
                                                                         StringBuilder capturedHeaders) throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var request = new FutureTask<>(() -> {
                try (var socket = server.accept()) {
                    socket.setSoTimeout(4000);
                    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    var headers = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) headers.append(line).append('\n');
                    String body = httpStatus == 200 ? "{\"version\":0,\"habits\":[]}" : "{\"error\":\"fail\"}";
                    String response = "HTTP/1.1 " + httpStatus + " Status\r\n"
                            + "Content-Type: application/json\r\n"
                            + "Content-Length: " + body.length() + "\r\n"
                            + "Connection: close\r\n\r\n" + body;
                    socket.getOutputStream().write(response.getBytes(StandardCharsets.UTF_8));
                    return headers.toString();
                }
            });
            new Thread(request).start();
            var settings = new JizhuEventReporter.Settings("http://127.0.0.1:" + server.getLocalPort(),
                    token, true, false, false, false);
            var result = JizhuEventReporter.probeConnection(settings, "dev-123");
            capturedHeaders.append(request.get(5, TimeUnit.SECONDS));
            return result;
        }
    }

    @Test public void probeConnectionDistinguishesVerifiedAuthErrorRequestErrorAndUnreachable() throws Exception {
        var headers = new StringBuilder();
        var verified = probeWithStatus(200, "secret-token", headers);
        assertEquals(JizhuEventReporter.VerificationResult.State.VERIFIED, verified.state());
        assertEquals(200, verified.httpCode());
        assertTrue(headers.toString().startsWith("GET /v1/input/habits?device_id=dev-123 HTTP/"));
        assertTrue(headers.toString().contains("Authorization: Bearer secret-token"));

        var unauthorized = probeWithStatus(401, "wrong-token", new StringBuilder());
        assertEquals(JizhuEventReporter.VerificationResult.State.AUTH_ERROR, unauthorized.state());
        assertEquals(401, unauthorized.httpCode());

        var forbidden = probeWithStatus(403, "", new StringBuilder());
        assertEquals(JizhuEventReporter.VerificationResult.State.AUTH_ERROR, forbidden.state());
        assertEquals(403, forbidden.httpCode());

        var badRequest = probeWithStatus(400, "token", new StringBuilder());
        assertEquals(JizhuEventReporter.VerificationResult.State.REQUEST_ERROR, badRequest.state());
        assertEquals(400, badRequest.httpCode());

        var transientError = probeWithStatus(503, "token", new StringBuilder());
        assertEquals(JizhuEventReporter.VerificationResult.State.UNREACHABLE, transientError.state());
        assertEquals(503, transientError.httpCode());

        // Closed port reports UNREACHABLE with code 0.
        int closedPort;
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            closedPort = server.getLocalPort();
        }
        var offline = JizhuEventReporter.probeConnection(
                new JizhuEventReporter.Settings("http://127.0.0.1:" + closedPort, "token", true, false, false, false),
                "dev-123");
        assertEquals(JizhuEventReporter.VerificationResult.State.UNREACHABLE, offline.state());
        assertEquals(0, offline.httpCode());
    }
}
