package dev.tanner.jizhu;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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

    @Test public void pendingCounterSeedsDecrementsIncrementsResetsAndClampsZero() {
        var counter = new JizhuEventReporter.PendingCounter();
        var s1 = new JizhuEventReporter.Settings("https://sync.example.com", "t1", true, false, false, false);
        var s2 = new JizhuEventReporter.Settings("https://sync.example.com", "t1", true, true, false, false);

        // Unseeded counter returns null for increment/decrement.
        assertNull(counter.incrementIfSeeded(s1));
        assertNull(counter.decrementIfSeeded(s1));

        // Initial seed and zero clamping on negative seed.
        assertEquals(0, counter.seed(s1, -5));
        assertEquals(Integer.valueOf(0), counter.decrementIfSeeded(s1));

        // Seed positive count, decrement without extra fallback, and increment on enqueue.
        assertEquals(3, counter.seed(s1, 3));
        assertEquals(Integer.valueOf(2), counter.decrementIfSeeded(s1));
        assertEquals(Integer.valueOf(3), counter.incrementIfSeeded(s1));
        assertEquals(Integer.valueOf(2), counter.decrementIfSeeded(s1));
        assertEquals(Integer.valueOf(1), counter.decrementIfSeeded(s1));
        assertEquals(Integer.valueOf(0), counter.decrementIfSeeded(s1));
        // Further decrements clamp at 0.
        assertEquals(Integer.valueOf(0), counter.decrementIfSeeded(s1));

        // Settings reset invalidates old Settings immediately and ignores stale operations.
        counter.reset(s2);
        assertNull(counter.decrementIfSeeded(s1));
        assertNull(counter.incrementIfSeeded(s1));
        assertNull(counter.decrementIfSeeded(s2));
        assertNull(counter.incrementIfSeeded(s2));

        // Stale seed for old Settings must not overwrite reset binding to s2.
        assertEquals(9, counter.seed(s1, 9));
        assertNull(counter.decrementIfSeeded(s1));
        assertNull(counter.decrementIfSeeded(s2));

        // Seeding for active Settings s2 works normally.
        assertEquals(4, counter.seed(s2, 4));
        assertEquals(Integer.valueOf(3), counter.decrementIfSeeded(s2));
    }

    @Test public void pendingCounterSupportsConcurrentEnqueueIncrementsAndReconciliation() throws Exception {
        var counter = new JizhuEventReporter.PendingCounter();
        var active = new JizhuEventReporter.Settings("https://sync.example.com", "tok", true, false, false, false);
        counter.reset(active);
        assertEquals(10, counter.seed(active, 10));

        int workers = 4;
        int incrementsPerWorker = 25;
        var start = new CountDownLatch(1);
        var done = new CountDownLatch(workers);
        for (int w = 0; w < workers; w++) {
            new Thread(() -> {
                try {
                    start.await();
                    for (int i = 0; i < incrementsPerWorker; i++) {
                        assertNotNull(counter.incrementIfSeeded(active));
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            }).start();
        }
        start.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));

        // 10 initial + 100 concurrent enqueues = 110; next decrement must yield 109.
        assertEquals(Integer.valueOf(109), counter.decrementIfSeeded(active));

        // Error reconciliation or refreshSyncStatus overwrites any drift from SQLite truth.
        assertEquals(42, counter.seed(active, 42));
        assertEquals(Integer.valueOf(41), counter.decrementIfSeeded(active));

        // Empty-queue reconciliation resets to 0.
        assertEquals(0, counter.seed(active, 0));
        assertEquals(Integer.valueOf(0), counter.decrementIfSeeded(active));
    }

    private static void execSql(Connection connection, String sql) {
        try (Statement st = connection.createStatement()) {
            st.execute(sql);
        } catch (SQLException error) {
            throw new AssertionError("Failed to execute SQL: " + sql, error);
        }
    }

    private static int countPendingSql(Connection connection, JizhuEventReporter.Settings settings) {
        String sql = "SELECT COUNT(*) FROM events WHERE destination=? "
                + JizhuEventReporter.pendingTypeClause(settings);
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, settings.address());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException error) {
            throw new AssertionError(error);
        }
    }

    @Test public void multiEventDrainInvokesCountFallbackAtMostOnceAndReconcilesBoundaries() throws Exception {
        var active = new JizhuEventReporter.Settings("https://sync.example.com", "tok", true, false, false, false);
        var counter = new JizhuEventReporter.PendingCounter();
        counter.reset(active);

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            JizhuEventReporter.createSchema(sql -> execSql(conn, sql));

            int initialEvents = 25;
            try (PreparedStatement insert = conn.prepareStatement(
                    "INSERT INTO events(id, occurred, destination, body, voice, english) VALUES(?, ?, ?, ?, ?, ?)")) {
                for (int i = 0; i < initialEvents; i++) {
                    insert.setString(1, "ev-" + i);
                    insert.setLong(2, 1000L + i);
                    insert.setString(3, active.address());
                    insert.setString(4, "{\"i\":" + i + "}");
                    insert.setInt(5, 0);
                    insert.setInt(6, 0);
                    insert.executeUpdate();
                }
                // Non-matching voice row should not be counted when share_voice=false.
                insert.setString(1, "voice-ignored");
                insert.setLong(2, 500L);
                insert.setString(3, active.address());
                insert.setString(4, "{}");
                insert.setInt(5, 1);
                insert.setInt(6, 0);
                insert.executeUpdate();
            }

            var countFallbackCalls = new AtomicInteger();
            List<Integer> publishedPending = new ArrayList<>();
            var directExecutor = new ScheduledThreadPoolExecutor(1) {
                @Override public void execute(Runnable task) { task.run(); }
            };

            try {
                var insertedDuringDrain = new AtomicInteger();
                String selectSql = "SELECT id FROM events WHERE destination=? "
                        + JizhuEventReporter.pendingTypeClause(active)
                        + "ORDER BY occurred, rowid LIMIT 1";
                var uploads = new UploadRetry(directExecutor, () -> {
                    String id = counter.peekOrSeedEmpty(active, () -> {
                        try (PreparedStatement ps = conn.prepareStatement(selectSql)) {
                            ps.setString(1, active.address());
                            try (ResultSet rs = ps.executeQuery()) {
                                return rs.next() ? rs.getString(1) : null;
                            }
                        } catch (SQLException error) {
                            throw new AssertionError(error);
                        }
                    });
                    if (id == null) {
                        publishedPending.add(0);
                        return UploadRetry.Result.IDLE;
                    }
                    int pending = counter.markUploadedAndCount(active, () -> {
                        try (PreparedStatement upd = conn.prepareStatement(
                                "UPDATE events SET destination=NULL WHERE id=?")) {
                            upd.setString(1, id);
                            upd.executeUpdate();
                        } catch (SQLException error) {
                            throw new AssertionError(error);
                        }
                    }, () -> {
                        countFallbackCalls.incrementAndGet();
                        return countPendingSql(conn, active);
                    });
                    publishedPending.add(pending);

                    // Simulate a concurrent store() inserting a new shareable event mid-drain.
                    if (insertedDuringDrain.get() == 0 && publishedPending.size() == 5) {
                        insertedDuringDrain.incrementAndGet();
                        counter.recordInsert(active, true, () -> execSql(conn,
                                "INSERT INTO events(id, occurred, destination, body, voice, english) "
                                        + "VALUES('ev-concurrent', 9999, '" + active.address() + "', '{}', 0, 0)"));
                    }
                    return UploadRetry.Result.SENT;
                });

                uploads.request();

                // Fallback COUNT(*) must run at most once for the entire 26-event drain.
                assertEquals(1, countFallbackCalls.get());
                assertEquals(0, countPendingSql(conn, active));
                // 26 SENT statuses + 1 final IDLE status = 27 published statuses.
                assertEquals(27, publishedPending.size());
                assertEquals(Integer.valueOf(24), publishedPending.get(0));
                assertEquals(Integer.valueOf(20), publishedPending.get(4));
                // After concurrent enqueue at step 5 (+1), step 6 decrements 21 -> 20.
                assertEquals(Integer.valueOf(20), publishedPending.get(5));
                assertEquals(Integer.valueOf(0), publishedPending.get(25));
                assertEquals(Integer.valueOf(0), publishedPending.get(26));

                // Subsequent drain when already seeded (e.g., after empty queue or refreshSyncStatus)
                // invokes the fallback 0 additional times.
                counter.recordInsert(active, true, () -> execSql(conn,
                        "INSERT INTO events(id, occurred, destination, body, voice, english) "
                                + "VALUES('ev-next-1', 10001, '" + active.address() + "', '{}', 0, 0)"));
                counter.recordInsert(active, true, () -> execSql(conn,
                        "INSERT INTO events(id, occurred, destination, body, voice, english) "
                                + "VALUES('ev-next-2', 10002, '" + active.address() + "', '{}', 0, 0)"));

                uploads.request();
                assertEquals(1, countFallbackCalls.get());
                assertEquals(0, countPendingSql(conn, active));
            } finally {
                directExecutor.shutdownNow();
            }
        }
    }

    @Test public void interleavedUpdateAndRefreshCannotUnderCount() throws Exception {
        for (boolean preSeeded : new boolean[]{false, true}) {
            var active = new JizhuEventReporter.Settings("https://sync.example.com", "tok", true, false, false, false);
            var counter = new JizhuEventReporter.PendingCounter();
            counter.reset(active);
            if (preSeeded) counter.seed(active, 2);

            ExecutorService uploadsExec = Executors.newSingleThreadExecutor();
            ExecutorService storageExec = Executors.newSingleThreadExecutor();
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
                JizhuEventReporter.createSchema(sql -> execSql(conn, sql));
                execSql(conn, "INSERT INTO events(id, occurred, destination, body, voice, english) "
                        + "VALUES('ev-1', 1001, '" + active.address() + "', '{}', 0, 0)");
                execSql(conn, "INSERT INTO events(id, occurred, destination, body, voice, english) "
                        + "VALUES('ev-2', 1002, '" + active.address() + "', '{}', 0, 0)");

                var afterUpdate = new CountDownLatch(1);
                var allowFinishUpdate = new CountDownLatch(1);
                var reconcileStarted = new CountDownLatch(1);
                var fallbackCalls = new AtomicInteger();

                Future<Integer> uploadFuture = uploadsExec.submit(() -> counter.markUploadedAndCount(active, () -> {
                    execSql(conn, "UPDATE events SET destination=NULL WHERE id='ev-1'");
                    afterUpdate.countDown();
                    try {
                        assertTrue(allowFinishUpdate.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(error);
                    }
                }, () -> {
                    fallbackCalls.incrementAndGet();
                    return countPendingSql(conn, active);
                }));

                assertTrue(afterUpdate.await(5, TimeUnit.SECONDS));

                // refreshSyncStatus() on storage executor attempts to COUNT(*) + seed while
                // uploads executor is between UPDATE and decrement/fallback.
                Future<Integer> refreshFuture = storageExec.submit(() -> counter.reconcile(active, () -> {
                    reconcileStarted.countDown();
                    return countPendingSql(conn, active);
                }));

                // Storage reconcile must wait until UPDATE + counter update finishes atomically.
                assertFalse(reconcileStarted.await(150, TimeUnit.MILLISECONDS));

                allowFinishUpdate.countDown();
                assertEquals(Integer.valueOf(1), uploadFuture.get(5, TimeUnit.SECONDS));
                assertEquals(Integer.valueOf(1), refreshFuture.get(5, TimeUnit.SECONDS));
                assertTrue(reconcileStarted.await(5, TimeUnit.SECONDS));

                assertEquals(1, countPendingSql(conn, active));
                assertEquals(preSeeded ? 0 : 1, fallbackCalls.get());
                // Counter holds 1 (not 0), so one more decrement yields 0.
                assertEquals(Integer.valueOf(0), counter.decrementIfSeeded(active));
            } finally {
                uploadsExec.shutdownNow();
                storageExec.shutdownNow();
            }
        }
    }

    @Test public void interleavedInsertAndReconcileCannotDoubleCount() throws Exception {
        for (boolean preSeeded : new boolean[]{false, true}) {
            var active = new JizhuEventReporter.Settings("https://sync.example.com", "tok", true, false, false, false);
            var counter = new JizhuEventReporter.PendingCounter();
            counter.reset(active);
            if (preSeeded) counter.seed(active, 1);

            ExecutorService storageExec = Executors.newSingleThreadExecutor();
            ExecutorService uploadsExec = Executors.newSingleThreadExecutor();
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
                JizhuEventReporter.createSchema(sql -> execSql(conn, sql));
                execSql(conn, "INSERT INTO events(id, occurred, destination, body, voice, english) "
                        + "VALUES('ev-1', 1001, '" + active.address() + "', '{}', 0, 0)");

                var afterInsert = new CountDownLatch(1);
                var allowFinishInsert = new CountDownLatch(1);
                var reconcileStarted = new CountDownLatch(1);

                Future<?> insertFuture = storageExec.submit(() -> counter.recordInsert(active, true, () -> {
                    execSql(conn, "INSERT INTO events(id, occurred, destination, body, voice, english) "
                            + "VALUES('ev-2', 1002, '" + active.address() + "', '{}', 0, 0)");
                    afterInsert.countDown();
                    try {
                        assertTrue(allowFinishInsert.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(error);
                    }
                }));

                assertTrue(afterInsert.await(5, TimeUnit.SECONDS));

                // Uploads executor attempts COUNT(*) + seed while storage is between INSERT and increment.
                Future<Integer> reconcileFuture = uploadsExec.submit(() -> counter.reconcile(active, () -> {
                    reconcileStarted.countDown();
                    return countPendingSql(conn, active);
                }));

                assertFalse(reconcileStarted.await(150, TimeUnit.MILLISECONDS));

                allowFinishInsert.countDown();
                insertFuture.get(5, TimeUnit.SECONDS);
                assertEquals(Integer.valueOf(2), reconcileFuture.get(5, TimeUnit.SECONDS));
                assertTrue(reconcileStarted.await(5, TimeUnit.SECONDS));

                assertEquals(2, countPendingSql(conn, active));
                // Counter holds 2 (not double-counted to 3), so one decrement yields 1.
                assertEquals(Integer.valueOf(1), counter.decrementIfSeeded(active));
            } finally {
                storageExec.shutdownNow();
                uploadsExec.shutdownNow();
            }
        }
    }

    @Test public void interleavedEmptyPeekAndInsertCannotLoseNewEvent() throws Exception {
        var active = new JizhuEventReporter.Settings("https://sync.example.com", "tok", true, false, false, false);
        var counter = new JizhuEventReporter.PendingCounter();
        counter.reset(active);

        ExecutorService uploadsExec = Executors.newSingleThreadExecutor();
        ExecutorService storageExec = Executors.newSingleThreadExecutor();
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            JizhuEventReporter.createSchema(sql -> execSql(conn, sql));

            var afterEmptySelect = new CountDownLatch(1);
            var allowSeedEmpty = new CountDownLatch(1);
            var insertStarted = new CountDownLatch(1);

            Future<String> peekFuture = uploadsExec.submit(() -> counter.peekOrSeedEmpty(active, () -> {
                assertEquals(0, countPendingSql(conn, active));
                afterEmptySelect.countDown();
                try {
                    assertTrue(allowSeedEmpty.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
                return null;
            }));

            assertTrue(afterEmptySelect.await(5, TimeUnit.SECONDS));

            // Storage executor inserts a new event while uploads is between empty SELECT and seed(0).
            Future<?> insertFuture = storageExec.submit(() -> counter.recordInsert(active, true, () -> {
                insertStarted.countDown();
                execSql(conn, "INSERT INTO events(id, occurred, destination, body, voice, english) "
                        + "VALUES('ev-new', 1001, '" + active.address() + "', '{}', 0, 0)");
            }));

            assertFalse(insertStarted.await(150, TimeUnit.MILLISECONDS));

            allowSeedEmpty.countDown();
            assertNull(peekFuture.get(5, TimeUnit.SECONDS));
            insertFuture.get(5, TimeUnit.SECONDS);

            assertEquals(1, countPendingSql(conn, active));
            // peekOrSeedEmpty seeded 0, then recordInsert incremented 0 -> 1.
            assertEquals(Integer.valueOf(0), counter.decrementIfSeeded(active));
        } finally {
            uploadsExec.shutdownNow();
            storageExec.shutdownNow();
        }
    }

    @Test public void resetDoesNotBlockOnDbLockAndStaleMutationsInvalidateNewSettings() throws Exception {
        var s1 = new JizhuEventReporter.Settings("https://sync.example.com", "t1", true, false, false, false);
        var s2 = new JizhuEventReporter.Settings("https://sync.example.com", "t1", true, true, false, false);
        var counter = new JizhuEventReporter.PendingCounter();
        counter.reset(s1);
        counter.seed(s1, 3);

        ExecutorService storageExec = Executors.newSingleThreadExecutor();
        try {
            var insideDbLock = new CountDownLatch(1);
            var releaseDbLock = new CountDownLatch(1);

            Future<?> staleInsert = storageExec.submit(() -> counter.recordInsert(s1, true, () -> {
                insideDbLock.countDown();
                try {
                    assertTrue(releaseDbLock.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            }));

            assertTrue(insideDbLock.await(5, TimeUnit.SECONDS));

            // reset(s2) on caller/UI thread must complete immediately without waiting for dbLock.
            counter.reset(s2);
            releaseDbLock.countDown();
            staleInsert.get(5, TimeUnit.SECONDS);

            assertNull(counter.decrementIfSeeded(s2));

            // If s2 was already seeded, a late stale s1 mutation invalidates s2 so next drain re-counts.
            assertEquals(5, counter.seed(s2, 5));
            counter.recordInsert(s1, true, () -> {});
            assertNull(counter.decrementIfSeeded(s2));

            assertEquals(5, counter.seed(s2, 5));
            assertEquals(4, counter.markUploadedAndCount(s1, () -> {}, () -> 4));
            assertNull(counter.decrementIfSeeded(s2));
        } finally {
            storageExec.shutdownNow();
        }
    }

    @Test public void reconcileFailureDoesNotSeedZeroAndRecoveryRestoresRealCount() throws Exception {
        for (boolean preSeeded : new boolean[]{false, true}) {
            var active = new JizhuEventReporter.Settings("https://sync.example.com", "tok", true, false, false, false);
            var counter = new JizhuEventReporter.PendingCounter();
            counter.reset(active);
            if (preSeeded) counter.seed(active, 3);

            try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
                JizhuEventReporter.createSchema(sql -> execSql(conn, sql));
                for (int i = 1; i <= 3; i++) {
                    execSql(conn, "INSERT INTO events(id, occurred, destination, body, voice, english) "
                            + "VALUES('ev-" + i + "', " + (1000 + i) + ", '" + active.address() + "', '{}', 0, 0)");
                }

                // Simulate COUNT(*) SQLiteException returning null during reconcile.
                assertEquals(0, counter.reconcile(active, () -> null));
                // Cache must remain unseeded/invalidated rather than seeded with false 0.
                assertNull(counter.decrementIfSeeded(active));
                assertNull(counter.incrementIfSeeded(active));

                var countFallbackCalls = new AtomicInteger();
                List<Integer> publishedPending = new ArrayList<>();
                var directExecutor = new ScheduledThreadPoolExecutor(1) {
                    @Override public void execute(Runnable task) { task.run(); }
                };
                try {
                    String selectSql = "SELECT id FROM events WHERE destination=? "
                            + JizhuEventReporter.pendingTypeClause(active)
                            + "ORDER BY occurred, rowid LIMIT 1";
                    var uploads = new UploadRetry(directExecutor, () -> {
                        String id = counter.peekOrSeedEmpty(active, () -> {
                            try (PreparedStatement ps = conn.prepareStatement(selectSql)) {
                                ps.setString(1, active.address());
                                try (ResultSet rs = ps.executeQuery()) {
                                    return rs.next() ? rs.getString(1) : null;
                                }
                            } catch (SQLException error) {
                                throw new AssertionError(error);
                            }
                        });
                        if (id == null) {
                            publishedPending.add(0);
                            return UploadRetry.Result.IDLE;
                        }
                        int pending = counter.markUploadedAndCount(active, () -> {
                            try (PreparedStatement upd = conn.prepareStatement(
                                    "UPDATE events SET destination=NULL WHERE id=?")) {
                                upd.setString(1, id);
                                upd.executeUpdate();
                            } catch (SQLException error) {
                                throw new AssertionError(error);
                            }
                        }, () -> {
                            countFallbackCalls.incrementAndGet();
                            return countPendingSql(conn, active);
                        });
                        publishedPending.add(pending);
                        return UploadRetry.Result.SENT;
                    });

                    uploads.request();

                    // After DB recovery, first upload re-reads real remaining count (2), then decrements 2 -> 1 -> 0.
                    assertEquals(1, countFallbackCalls.get());
                    assertEquals(0, countPendingSql(conn, active));
                    assertEquals(List.of(2, 1, 0, 0), publishedPending);
                } finally {
                    directExecutor.shutdownNow();
                }
            }
        }
    }

    @Test public void reconcileDistinguishesGenuineZeroFromFailureAndIgnoresStaleFailure() {
        var s1 = new JizhuEventReporter.Settings("https://sync.example.com", "t1", true, false, false, false);
        var s2 = new JizhuEventReporter.Settings("https://sync.example.com", "t1", true, true, false, false);
        var counter = new JizhuEventReporter.PendingCounter();
        counter.reset(s1);

        // Genuine 0 from COUNT(*) is seeded in cache.
        assertEquals(0, counter.reconcile(s1, () -> 0));
        assertEquals(Integer.valueOf(1), counter.incrementIfSeeded(s1));

        // Failure (null) invalidates active Settings cache.
        assertEquals(0, counter.reconcile(s1, () -> null));
        assertNull(counter.decrementIfSeeded(s1));

        // Stale failure for superseded Settings s1 must not invalidate active Settings s2.
        counter.reset(s2);
        assertEquals(4, counter.seed(s2, 4));
        assertEquals(0, counter.reconcile(s1, () -> null));
        assertEquals(Integer.valueOf(3), counter.decrementIfSeeded(s2));
    }

    @Test public void manualRetryTrackerTracksSingleDualChannelSettlementAndCancellation() {
        var tracker = new JizhuEventReporter.ManualRetryTracker();
        assertFalse(tracker.isActive());

        // Upload-only manual retry.
        int g1 = tracker.begin(true, false);
        assertTrue(tracker.isActive());
        assertFalse(tracker.onUploadSettled(g1 - 1));
        assertFalse(tracker.onDreamSettled());
        assertTrue(tracker.isActive());
        assertTrue(tracker.onUploadSettled(g1));
        assertFalse(tracker.isActive());
        assertFalse(tracker.onUploadSettled(g1));

        // Dream-only manual retry.
        int g2 = tracker.begin(false, true);
        assertTrue(tracker.isActive());
        assertFalse(tracker.onUploadSettled(g2));
        assertTrue(tracker.onDreamSettled());
        assertFalse(tracker.isActive());

        // Dual-channel retry stays active until both upload and dream settle (upload first).
        int g3 = tracker.begin(true, true);
        assertTrue(tracker.isActive());
        assertTrue(tracker.onUploadSettled(g3));
        assertTrue(tracker.isActive());
        assertTrue(tracker.onDreamSettled());
        assertFalse(tracker.isActive());

        // Dual-channel retry (dream first, then upload).
        int g4 = tracker.begin(true, true);
        assertTrue(tracker.onDreamSettled(g4));
        assertTrue(tracker.isActive());
        assertTrue(tracker.onUploadSettled(g4));
        assertFalse(tracker.isActive());

        // Cancelling (e.g. saving new settings) clears active state and ignores stale settlements.
        int g5 = tracker.begin(true, true);
        assertTrue(tracker.cancel());
        assertFalse(tracker.isActive());
        assertFalse(tracker.cancel());
        assertFalse(tracker.onUploadSettled(g5));
        assertFalse(tracker.onDreamSettled(g5));
        assertFalse(tracker.onDreamSettled());
    }

    @Test public void combineSyncStatusAndRetryButtonLabelExposeManualRetryingState() {
        var bothEnabled = new JizhuEventReporter.Settings("https://sync.example.com", "secret-token",
                true, false, false, true);
        var dreamOnly = new JizhuEventReporter.Settings("https://sync.example.com", "secret-token",
                false, false, false, true);
        var allOff = new JizhuEventReporter.Settings("https://sync.example.com", "secret-token",
                false, false, false, false);
        var idle = new JizhuEventReporter.SyncStatus(
                JizhuEventReporter.SyncStatus.State.IDLE, 0, "", 0, JizhuEventReporter.SyncStatus.Scope.NONE);
        var disabledUpload = new JizhuEventReporter.SyncStatus(
                JizhuEventReporter.SyncStatus.State.DISABLED, 0, "", 0, JizhuEventReporter.SyncStatus.Scope.NONE);
        var uploadAuth = JizhuEventReporter.statusForUploadFailure(401, "", 2);
        var dreamAuth = JizhuEventReporter.statusForDreamFailure(DreamHabits.FetchResult.authError(403));

        var uploadBusy = JizhuEventReporter.combineSyncStatus(bothEnabled, uploadAuth, idle, true);
        assertTrue(uploadBusy.manualRetrying());
        assertEquals("正在重试…", JizhuEventReporter.retryButtonLabel(uploadBusy));
        var uploadIdle = JizhuEventReporter.combineSyncStatus(bothEnabled, uploadAuth, idle, false);
        assertFalse(uploadIdle.manualRetrying());
        assertEquals("重试上传", JizhuEventReporter.retryButtonLabel(uploadIdle));

        var dreamBusy = JizhuEventReporter.combineSyncStatus(dreamOnly, disabledUpload, dreamAuth, true);
        assertTrue(dreamBusy.manualRetrying());
        assertEquals("正在重试…", JizhuEventReporter.retryButtonLabel(dreamBusy));

        var idleBusy = JizhuEventReporter.combineSyncStatus(bothEnabled, idle, idle, true);
        assertEquals(JizhuEventReporter.SyncStatus.State.IDLE, idleBusy.state());
        assertTrue(idleBusy.manualRetrying());
        assertEquals("正在重试…", JizhuEventReporter.retryButtonLabel(idleBusy));

        var disabled = JizhuEventReporter.combineSyncStatus(allOff, disabledUpload, dreamAuth, true);
        assertEquals(JizhuEventReporter.SyncStatus.State.DISABLED, disabled.state());
        assertFalse(disabled.manualRetrying());
    }
}
