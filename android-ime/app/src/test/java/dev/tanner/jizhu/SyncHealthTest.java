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

    private static final String VALID_MANIFEST = "{\"protocol\":\"jizhu-input.osmat.v1\","
            + "\"service\":\"jizhu-input\",\"version\":\"0.9.1\",\"endpoints\":{\"overview\":\"GET /v1/osmat/overview\"}}";

    private static JizhuEventReporter.VerificationResult probeWithResponse(int httpStatus, String contentType,
                                                                           String body, String token,
                                                                           StringBuilder capturedHeaders) throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var request = new FutureTask<>(() -> {
                try (var socket = server.accept()) {
                    socket.setSoTimeout(4000);
                    var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    var headers = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) headers.append(line).append('\n');
                    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                    String response = "HTTP/1.1 " + httpStatus + " Status\r\n"
                            + (contentType != null ? "Content-Type: " + contentType + "\r\n" : "")
                            + "Content-Length: " + payload.length + "\r\n"
                            + "Connection: close\r\n\r\n";
                    socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().write(payload);
                    return headers.toString();
                }
            });
            new Thread(request).start();
            var settings = new JizhuEventReporter.Settings("http://127.0.0.1:" + server.getLocalPort(),
                    token, true, false, false, false);
            var result = JizhuEventReporter.probeConnection(settings);
            capturedHeaders.append(request.get(5, TimeUnit.SECONDS));
            return result;
        }
    }

    private static JizhuEventReporter.VerificationResult probeWithStatus(int httpStatus, String token,
                                                                         StringBuilder capturedHeaders) throws Exception {
        String body = httpStatus == 200 ? VALID_MANIFEST : "{\"error\":\"fail\"}";
        return probeWithResponse(httpStatus, "application/json; charset=utf-8", body, token, capturedHeaders);
    }

    @Test public void probeConnectionDistinguishesVerifiedAuthErrorRequestErrorAndUnreachable() throws Exception {
        var headers = new StringBuilder();
        var verified = probeWithStatus(200, "secret-token", headers);
        assertEquals(JizhuEventReporter.VerificationResult.State.VERIFIED, verified.state());
        assertEquals(200, verified.httpCode());
        assertTrue(headers.toString().startsWith("GET /v1/osmat/manifest HTTP/"));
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
                new JizhuEventReporter.Settings("http://127.0.0.1:" + closedPort, "token", true, false, false, false));
        assertEquals(JizhuEventReporter.VerificationResult.State.UNREACHABLE, offline.state());
        assertEquals(0, offline.httpCode());
    }

    @Test public void probeConnectionRejectsHttp200NonProtocolResponsesAsRequestError() throws Exception {
        // Reverse-proxy SPA fallback or login page returning HTTP 200 HTML must not verify.
        var html200 = probeWithResponse(200, "text/html; charset=utf-8",
                "<!doctype html><html><body>Login</body></html>", "invalid-token", new StringBuilder());
        assertEquals(JizhuEventReporter.VerificationResult.State.REQUEST_ERROR, html200.state());
        assertEquals(200, html200.httpCode());

        // Missing Content-Type even with valid JSON body must not verify.
        var missingType = probeWithResponse(200, null, VALID_MANIFEST, "token", new StringBuilder());
        assertEquals(JizhuEventReporter.VerificationResult.State.REQUEST_ERROR, missingType.state());
        assertEquals(200, missingType.httpCode());

        // HTTP 200 JSON from another service or wrong schema must not verify.
        var wrongJson = probeWithResponse(200, "application/json",
                "{\"ok\":true,\"service\":\"other\"}", "token", new StringBuilder());
        assertEquals(JizhuEventReporter.VerificationResult.State.REQUEST_ERROR, wrongJson.state());
        assertEquals(200, wrongJson.httpCode());

        // Wrong protocol version or non-object endpoints must not verify.
        var wrongProtocol = probeWithResponse(200, "application/json",
                "{\"protocol\":\"other.v1\",\"service\":\"jizhu-input\",\"version\":\"0.9.1\",\"endpoints\":{}}",
                "token", new StringBuilder());
        assertEquals(JizhuEventReporter.VerificationResult.State.REQUEST_ERROR, wrongProtocol.state());
        assertEquals(200, wrongProtocol.httpCode());

        var badEndpoints = probeWithResponse(200, "application/json",
                "{\"protocol\":\"jizhu-input.osmat.v1\",\"service\":\"jizhu-input\",\"version\":\"0.9.1\",\"endpoints\":[]}",
                "token", new StringBuilder());
        assertEquals(JizhuEventReporter.VerificationResult.State.REQUEST_ERROR, badEndpoints.state());
        assertEquals(200, badEndpoints.httpCode());

        // Malformed JSON or JSON array with application/json Content-Type must not verify.
        var malformedJson = probeWithResponse(200, "application/json", "{not-json", "token", new StringBuilder());
        assertEquals(JizhuEventReporter.VerificationResult.State.REQUEST_ERROR, malformedJson.state());
        assertEquals(200, malformedJson.httpCode());

        var jsonArray = probeWithResponse(200, "application/json", "[]", "token", new StringBuilder());
        assertEquals(JizhuEventReporter.VerificationResult.State.REQUEST_ERROR, jsonArray.state());
        assertEquals(200, jsonArray.httpCode());

        // Oversized HTTP 200 JSON exceeding the probe size bound must not verify.
        String oversized = "{\"protocol\":\"jizhu-input.osmat.v1\",\"service\":\"jizhu-input\",\"version\":\"0.9.1\","
                + "\"endpoints\":{},\"pad\":\"" + "a".repeat(20000) + "\"}";
        var tooLarge = probeWithResponse(200, "application/json", oversized, "token", new StringBuilder());
        assertEquals(JizhuEventReporter.VerificationResult.State.REQUEST_ERROR, tooLarge.state());
        assertEquals(200, tooLarge.httpCode());
    }

    @Test public void dreamOnlyModeReportsRetryingPausedAuthAndPausedErrorInsteadOfDisabled() {
        var dreamOnly = new JizhuEventReporter.Settings("https://sync.example.com", "secret-token",
                false, false, false, true);
        var disabledUpload = new JizhuEventReporter.SyncStatus(
                JizhuEventReporter.SyncStatus.State.DISABLED, 0, "", 0, JizhuEventReporter.SyncStatus.Scope.NONE);

        var idle = JizhuEventReporter.combineSyncStatus(dreamOnly, disabledUpload,
                JizhuEventReporter.statusForDreamFailure(DreamHabits.FetchResult.ok(DreamHabits.EMPTY)));
        assertEquals(JizhuEventReporter.SyncStatus.State.IDLE, idle.state());
        assertEquals("", JizhuEventReporter.formatSyncBanner(idle));

        var retrying503 = JizhuEventReporter.combineSyncStatus(dreamOnly, disabledUpload,
                JizhuEventReporter.statusForDreamFailure(DreamHabits.FetchResult.transientError(503)));
        assertEquals(JizhuEventReporter.SyncStatus.State.RETRYING, retrying503.state());
        assertEquals(503, retrying503.httpCode());
        assertEquals(JizhuEventReporter.SyncStatus.Scope.DREAM, retrying503.scope());
        String retryingCopy = JizhuEventReporter.formatSyncBanner(retrying503);
        assertTrue(retryingCopy.contains("梦游"));
        assertTrue(retryingCopy.contains("HTTP 503"));
        assertFalse(retryingCopy.contains("待上传"));
        assertEquals("立即重试", JizhuEventReporter.retryButtonLabel(retrying503));

        var retryingNet = JizhuEventReporter.combineSyncStatus(dreamOnly, disabledUpload,
                JizhuEventReporter.statusForDreamFailure(DreamHabits.FetchResult.transientError(0)));
        assertEquals(JizhuEventReporter.SyncStatus.State.RETRYING, retryingNet.state());
        assertEquals(0, retryingNet.httpCode());
        assertFalse(JizhuEventReporter.formatSyncBanner(retryingNet).contains("HTTP "));

        var pausedAuth = JizhuEventReporter.combineSyncStatus(dreamOnly, disabledUpload,
                JizhuEventReporter.statusForDreamFailure(DreamHabits.FetchResult.authError(401)));
        assertEquals(JizhuEventReporter.SyncStatus.State.PAUSED_AUTH, pausedAuth.state());
        assertEquals(401, pausedAuth.httpCode());
        assertEquals(JizhuEventReporter.SyncStatus.Scope.DREAM, pausedAuth.scope());
        String authCopy = JizhuEventReporter.formatSyncBanner(pausedAuth);
        assertTrue(authCopy.contains("梦游拉取已暂停"));
        assertTrue(authCopy.contains("HTTP 401"));
        assertFalse(authCopy.contains("secret-token"));
        assertEquals("重试拉取", JizhuEventReporter.retryButtonLabel(pausedAuth));

        var paused404 = JizhuEventReporter.combineSyncStatus(dreamOnly, disabledUpload,
                JizhuEventReporter.statusForDreamFailure(DreamHabits.FetchResult.permanentError(404)));
        assertEquals(JizhuEventReporter.SyncStatus.State.PAUSED_ERROR, paused404.state());
        assertEquals(404, paused404.httpCode());
        assertEquals(JizhuEventReporter.SyncStatus.Scope.DREAM, paused404.scope());
        assertTrue(JizhuEventReporter.formatSyncBanner(paused404).contains("HTTP 404"));
        assertEquals("重试拉取", JizhuEventReporter.retryButtonLabel(paused404));

        var pausedMalformed = JizhuEventReporter.combineSyncStatus(dreamOnly, disabledUpload,
                JizhuEventReporter.statusForDreamFailure(DreamHabits.FetchResult.permanentError(200)));
        assertEquals(JizhuEventReporter.SyncStatus.State.PAUSED_ERROR, pausedMalformed.state());
        assertEquals(200, pausedMalformed.httpCode());
        assertTrue(JizhuEventReporter.formatSyncBanner(pausedMalformed).contains("HTTP 200"));

        var allOff = new JizhuEventReporter.Settings("https://sync.example.com", "secret-token",
                false, false, false, false);
        var disabled = JizhuEventReporter.combineSyncStatus(allOff, disabledUpload, pausedAuth);
        assertEquals(JizhuEventReporter.SyncStatus.State.DISABLED, disabled.state());
        assertEquals("", JizhuEventReporter.formatSyncBanner(disabled));
    }

    @Test public void combineSyncStatusHandlesUploadOnlyAndCombinedFailures() {
        var bothEnabled = new JizhuEventReporter.Settings("https://sync.example.com", "secret-token",
                true, false, false, true);
        var uploadRetrying = new JizhuEventReporter.SyncStatus(
                JizhuEventReporter.SyncStatus.State.RETRYING, 503, "服务端暂时不可用，将自动重试",
                4, JizhuEventReporter.SyncStatus.Scope.UPLOAD);
        var dreamIdle = new JizhuEventReporter.SyncStatus(
                JizhuEventReporter.SyncStatus.State.IDLE, 0, "", 0, JizhuEventReporter.SyncStatus.Scope.NONE);

        var uploadOnly = JizhuEventReporter.combineSyncStatus(bothEnabled, uploadRetrying, dreamIdle);
        assertEquals(JizhuEventReporter.SyncStatus.State.RETRYING, uploadOnly.state());
        assertEquals(JizhuEventReporter.SyncStatus.Scope.UPLOAD, uploadOnly.scope());
        assertEquals(4, uploadOnly.pendingCount());
        assertTrue(JizhuEventReporter.formatSyncBanner(uploadOnly).contains("待上传 4 条"));

        // Combined failure: upload RETRYING (503) + dream PAUSED_AUTH (403) keeps each branch's state accurate.
        var dreamAuth = JizhuEventReporter.statusForDreamFailure(DreamHabits.FetchResult.authError(403));
        var combined = JizhuEventReporter.combineSyncStatus(bothEnabled, uploadRetrying, dreamAuth);
        assertEquals(JizhuEventReporter.SyncStatus.State.PAUSED_AUTH, combined.state());
        assertEquals(403, combined.httpCode());
        assertEquals(4, combined.pendingCount());
        assertEquals(JizhuEventReporter.SyncStatus.Scope.BOTH, combined.scope());
        String combinedCopy = JizhuEventReporter.formatSyncBanner(combined);
        assertFalse(combinedCopy.contains("同步与梦游拉取已暂停"));
        assertTrue(combinedCopy.contains("梦游拉取已暂停：认证失败（HTTP 403）"));
        assertTrue(combinedCopy.contains("上传失败：服务端暂时不可用，将自动重试（HTTP 503），待上传 4 条"));
        assertEquals("立即重试", JizhuEventReporter.retryButtonLabel(combined));

        // Reverse mixed severity: upload PAUSED_AUTH (401) + dream RETRYING (503) must not report dream as paused.
        var uploadAuth = JizhuEventReporter.statusForUploadFailure(401, "", 2);
        var dreamRetrying = JizhuEventReporter.statusForDreamFailure(DreamHabits.FetchResult.transientError(503));
        var reverseAuthRetry = JizhuEventReporter.combineSyncStatus(bothEnabled, uploadAuth, dreamRetrying);
        assertEquals(JizhuEventReporter.SyncStatus.State.PAUSED_AUTH, reverseAuthRetry.state());
        assertEquals(401, reverseAuthRetry.httpCode());
        assertEquals(2, reverseAuthRetry.pendingCount());
        assertEquals(JizhuEventReporter.SyncStatus.Scope.BOTH, reverseAuthRetry.scope());
        String reverseCopy = JizhuEventReporter.formatSyncBanner(reverseAuthRetry);
        assertFalse(reverseCopy.contains("同步与梦游拉取已暂停"));
        assertFalse(reverseCopy.contains("梦游拉取已暂停"));
        assertTrue(reverseCopy.contains("上传已暂停：认证失败（HTTP 401），待上传 2 条"));
        assertTrue(reverseCopy.contains("梦游拉取失败：服务端暂时不可用，将自动重试（HTTP 503）"));
        assertEquals("立即重试", JizhuEventReporter.retryButtonLabel(reverseAuthRetry));

        // Mixed PAUSED_ERROR + RETRYING in both directions.
        var uploadPausedError = JizhuEventReporter.statusForUploadFailure(400, "服务端拒绝上传，请检查配置", 3);
        var dreamNetRetry = JizhuEventReporter.statusForDreamFailure(DreamHabits.FetchResult.transientError(0));
        var uploadErrorDreamRetry = JizhuEventReporter.combineSyncStatus(bothEnabled, uploadPausedError, dreamNetRetry);
        assertEquals(JizhuEventReporter.SyncStatus.State.PAUSED_ERROR, uploadErrorDreamRetry.state());
        String uploadErrorDreamRetryCopy = JizhuEventReporter.formatSyncBanner(uploadErrorDreamRetry);
        assertFalse(uploadErrorDreamRetryCopy.contains("同步与梦游拉取已暂停"));
        assertFalse(uploadErrorDreamRetryCopy.contains("梦游拉取已暂停"));
        assertTrue(uploadErrorDreamRetryCopy.contains("上传已暂停：服务端拒绝上传，请检查配置（HTTP 400），待上传 3 条"));
        assertTrue(uploadErrorDreamRetryCopy.contains("梦游拉取失败：网络连接异常，将自动重试"));

        var dreamPausedError = JizhuEventReporter.statusForDreamFailure(DreamHabits.FetchResult.permanentError(404));
        var uploadNetRetry = new JizhuEventReporter.SyncStatus(
                JizhuEventReporter.SyncStatus.State.RETRYING, 0, "网络连接异常，将自动重试",
                5, JizhuEventReporter.SyncStatus.Scope.UPLOAD);
        var dreamErrorUploadRetry = JizhuEventReporter.combineSyncStatus(bothEnabled, uploadNetRetry, dreamPausedError);
        assertEquals(JizhuEventReporter.SyncStatus.State.PAUSED_ERROR, dreamErrorUploadRetry.state());
        String dreamErrorUploadRetryCopy = JizhuEventReporter.formatSyncBanner(dreamErrorUploadRetry);
        assertFalse(dreamErrorUploadRetryCopy.contains("同步与梦游拉取已暂停"));
        assertFalse(dreamErrorUploadRetryCopy.contains("上传已暂停"));
        assertTrue(dreamErrorUploadRetryCopy.contains("梦游拉取已暂停：服务端拒绝请求，请检查配置（HTTP 404）"));
        assertTrue(dreamErrorUploadRetryCopy.contains("上传失败：网络连接异常，将自动重试，待上传 5 条"));

        // Different paused severities: upload PAUSED_ERROR (400) + dream PAUSED_AUTH (403) keeps both reasons and codes.
        var pausedMixed = JizhuEventReporter.combineSyncStatus(bothEnabled, uploadPausedError, dreamAuth);
        assertEquals(JizhuEventReporter.SyncStatus.State.PAUSED_AUTH, pausedMixed.state());
        String pausedMixedCopy = JizhuEventReporter.formatSyncBanner(pausedMixed);
        assertTrue(pausedMixedCopy.contains("梦游拉取已暂停：认证失败（HTTP 403）"));
        assertTrue(pausedMixedCopy.contains("上传已暂停：服务端拒绝上传，请检查配置（HTTP 400），待上传 3 条"));

        // Matching PAUSED_AUTH with same HTTP code merges cleanly since both branches are paused for auth.
        var dreamAuth401 = JizhuEventReporter.statusForDreamFailure(DreamHabits.FetchResult.authError(401));
        var bothAuth401 = JizhuEventReporter.combineSyncStatus(bothEnabled, uploadAuth, dreamAuth401);
        assertEquals(JizhuEventReporter.SyncStatus.State.PAUSED_AUTH, bothAuth401.state());
        String bothAuth401Copy = JizhuEventReporter.formatSyncBanner(bothAuth401);
        assertTrue(bothAuth401Copy.contains("同步与梦游拉取已暂停：认证失败（HTTP 401），待上传 2 条"));
    }
}
