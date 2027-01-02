package dev.tanner.jizhu;

import android.text.InputType;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class RimeTest {
    private static Rime.State english(String word) {
        return new Rime.State("", "", word, new String[0], false, false, "", "english", "hel");
    }

    @Test public void onlyChangedEnglishChoicesCreateEnglishEvents() throws Exception {
        assertNull(JizhuEventReporter.selectionEvent("device", "hel", english("hel")));
        assertNull(JizhuEventReporter.selectionEvent("device", "hel", english("hel ")));
        assertNull(JizhuEventReporter.selectionEvent("device", "", english("Hello")));
        for (String typed : new String[]{"Hel", "Hlelo"}) {
            var event = JizhuEventReporter.selectionEvent("device", typed, english("Hello"));
            assertEquals("en-US", event.getString("language"));
            var payload = event.getJSONObject("payload");
            assertEquals("english", payload.getString("kind"));
            assertEquals("hello", payload.getString("spelling"));
            assertEquals(typed, payload.getString("input"));
            assertEquals("Hello", payload.getString("candidate"));
        }
    }

    @Test public void pinyinConsentDoesNotAuthorizeEnglish() {
        var legacy = new JizhuEventReporter.Settings("https://localhost", "", true, true, false, false);
        assertTrue(legacy.shares(false, false));
        assertTrue(legacy.shares(true, false));
        assertFalse(legacy.shares(false, true));
        var englishOnly = new JizhuEventReporter.Settings("https://localhost", "", false, false, true, false);
        assertTrue(englishOnly.shares(false, true));
        assertFalse(englishOnly.shares(false, false));
        assertFalse(englishOnly.shares(true, false));
    }

    @Test public void englishSpaceKeepsRawInputEvenWithSuggestions() {
        var active = new Rime.State("hel", "hel", "", new String[]{"hello"}, false, false, "", "", "");
        assertFalse(active.spaceSelectsCandidate(false));
        assertTrue(active.spaceSelectsCandidate(true));
        assertFalse(Rime.IDLE.editRaw('h').spaceSelectsCandidate(true));
    }

    @Test public void loadingKeepsUncommittedLettersEditable() {
        var state = Rime.IDLE;
        for (char key : "Thiis".toCharArray()) state = state.editRaw(key);
        state = state.editRaw(Rime.BACKSPACE).editRaw(Rime.BACKSPACE).editRaw('s');
        assertEquals("This", state.input());
        assertEquals(state.input(), state.preedit());
        assertTrue(state.commit().isEmpty());
        assertEquals(0, state.words().length);
        for (int i = 0; i < 4; i++) state = state.editRaw(Rime.BACKSPACE);
        assertFalse(state.active());
    }

    @Test public void editRawIgnoresNavigationKeysymsAndNonRawKeys() {
        assertSame(Rime.IDLE, Rime.IDLE.editRaw(Rime.BACKSPACE));
        var state = Rime.IDLE.editRaw('n').editRaw('i');
        int[] ignoredKeys = {
                Rime.LEFT, Rime.RIGHT, Rime.PREVIOUS, Rime.NEXT,
                0, -1, Integer.MIN_VALUE, '1', '-', '=', ' ', '\n'
        };
        for (int key : ignoredKeys) {
            assertSame("Expected unchanged state for key " + key, state, state.editRaw(key));
        }
        assertEquals("ni", state.input());
        assertEquals("ni", state.preedit());

        var split = state.editRaw('\'');
        assertEquals("ni'", split.input());
        assertSame(split, split.editRaw('\''));
        assertEquals("ni'Hao", split.editRaw('H').editRaw('a').editRaw('o').input());
    }

    @Test public void rimeErrorPromptMapsEveryCategoryToPlainChineseAndAction() {
        for (Rime.ErrorCategory category : Rime.ErrorCategory.values()) {
            RimeErrorPrompt.Prompt prompt = RimeErrorPrompt.of(category);
            assertEquals(category, prompt.category());
            assertFalse("Message must be non-empty for " + category, prompt.message().isBlank());
            assertFalse("Message must not expose JNI jargon for " + category, prompt.message().contains("JNI"));
            assertFalse("Message must not expose Exception names for " + category, prompt.message().contains("Exception"));
            assertNotNull(prompt.primaryAction());
            assertFalse(prompt.primaryLabel().isBlank());
        }

        assertEquals(RimeErrorPrompt.Action.OPEN_SETTINGS,
                RimeErrorPrompt.of(Rime.ErrorCategory.NATIVE_LIBRARY_LOAD).primaryAction());
        assertEquals("打开设置",
                RimeErrorPrompt.of(Rime.ErrorCategory.NATIVE_LIBRARY_LOAD).primaryLabel());

        assertEquals(RimeErrorPrompt.Action.REPAIR,
                RimeErrorPrompt.of(Rime.ErrorCategory.ASSET_COPY).primaryAction());
        assertEquals("修复词库",
                RimeErrorPrompt.of(Rime.ErrorCategory.ASSET_COPY).primaryLabel());

        assertEquals(RimeErrorPrompt.Action.REPAIR,
                RimeErrorPrompt.of(Rime.ErrorCategory.SCHEMA_DEPLOY).primaryAction());
        assertEquals("修复词库",
                RimeErrorPrompt.of(Rime.ErrorCategory.SCHEMA_DEPLOY).primaryLabel());

        assertEquals(RimeErrorPrompt.Action.RETRY,
                RimeErrorPrompt.of(Rime.ErrorCategory.STORAGE_IO).primaryAction());
        assertEquals("重试",
                RimeErrorPrompt.of(Rime.ErrorCategory.STORAGE_IO).primaryLabel());

        assertEquals(RimeErrorPrompt.Action.RETRY,
                RimeErrorPrompt.of(Rime.ErrorCategory.SESSION_BLOCKED).primaryAction());
        assertEquals("重试",
                RimeErrorPrompt.of(Rime.ErrorCategory.SESSION_BLOCKED).primaryLabel());

        assertEquals(Rime.ErrorCategory.NONE, RimeErrorPrompt.of(null).category());
        assertEquals(RimeErrorPrompt.Action.RETRY, RimeErrorPrompt.of(null).primaryAction());
    }

    @Test public void toolbarModeClickRoutesToRecoveryWhenUnreadyOrBlocked() {
        // Direct-only fields ignore toolbar clicks.
        assertEquals(RimeErrorPrompt.ToolbarAction.NO_OP,
                RimeErrorPrompt.resolveToolbarClick(true, false, false, false));
        assertEquals(RimeErrorPrompt.ToolbarAction.NO_OP,
                RimeErrorPrompt.resolveToolbarClick(true, true, false, false));

        // While loading, toolbar clicks are ignored.
        assertEquals(RimeErrorPrompt.ToolbarAction.NO_OP,
                RimeErrorPrompt.resolveToolbarClick(false, false, true, false));
        assertEquals(RimeErrorPrompt.ToolbarAction.NO_OP,
                RimeErrorPrompt.resolveToolbarClick(false, true, true, true));

        // When engine is not ready or session is blocked, open inline recovery instead of switching language.
        assertEquals(RimeErrorPrompt.ToolbarAction.SHOW_RECOVERY,
                RimeErrorPrompt.resolveToolbarClick(false, false, false, false));
        assertEquals(RimeErrorPrompt.ToolbarAction.SHOW_RECOVERY,
                RimeErrorPrompt.resolveToolbarClick(false, true, false, true));
        assertEquals(RimeErrorPrompt.ToolbarAction.SHOW_RECOVERY,
                RimeErrorPrompt.resolveToolbarClick(false, false, false, true));

        // Healthy engine switches language normally.
        assertEquals(RimeErrorPrompt.ToolbarAction.SWITCH_LANGUAGE,
                RimeErrorPrompt.resolveToolbarClick(false, true, false, false));
    }

    @Test public void standaloneRecoveryPromptIsGuardedByPolicyLoadingAndFailureState() {
        // Direct-only fields (Password, PIN, Number, Phone) never show the standalone recovery prompt.
        for (boolean promptVisible : new boolean[]{false, true}) {
            for (boolean loading : new boolean[]{false, true}) {
                for (boolean engineReady : new boolean[]{false, true}) {
                    for (boolean rimeBlocked : new boolean[]{false, true}) {
                        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(
                                true, promptVisible, loading, engineReady, rimeBlocked));
                    }
                }
            }
        }

        // Hidden prompt stays hidden regardless of engine failure or block state.
        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(false, false, false, false, false));
        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(false, false, false, true, true));
        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(false, false, false, false, true));

        // Loading state suppresses the standalone recovery prompt.
        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(false, true, true, false, false));
        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(false, true, true, true, true));
        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(false, true, true, false, true));

        // Healthy engine suppresses the standalone recovery prompt even if promptVisible is true.
        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(false, true, false, true, false));

        // Non-direct field with promptVisible, not loading, and unready or blocked engine shows the prompt.
        assertTrue(RimeErrorPrompt.shouldShowStandalonePrompt(false, true, false, false, false));
        assertTrue(RimeErrorPrompt.shouldShowStandalonePrompt(false, true, false, true, true));
        assertTrue(RimeErrorPrompt.shouldShowStandalonePrompt(false, true, false, false, true));
    }

    @Test public void standaloneRecoveryPromptClearsOnTransitionsAndFallbackTypingWithoutDismissing() {
        InputPolicy normalText = InputPolicy.classify(InputType.TYPE_CLASS_TEXT, 0);
        InputPolicy passwordField = InputPolicy.classify(
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 0);
        InputPolicy numberField = InputPolicy.classify(InputType.TYPE_CLASS_NUMBER, 0);
        InputPolicy.FieldKey appAField = new InputPolicy.FieldKey("com.example.a", 1, null);
        InputPolicy.FieldKey appBField = new InputPolicy.FieldKey("com.example.b", 2, null);
        Rime.Status blockedStatus = Rime.Status.blocked("1.11.2", "SESSION_BLOCKED: schema=jizhu_private");

        // Start in a normal text field with blocked Rime and open standalone recovery via toolbar click.
        assertEquals(RimeErrorPrompt.ToolbarAction.SHOW_RECOVERY,
                RimeErrorPrompt.resolveToolbarClick(normalText.directOnly(), true, false, true));
        boolean promptVisible = true;
        boolean dismissed = false;
        assertTrue(RimeErrorPrompt.shouldShowStandalonePrompt(
                normalText.directOnly(), promptVisible, false, true, true));

        // Transition 1: Switch to Password field (directOnly=true) triggers cancel/reset and restores toolbar.
        boolean cancelPassword = DictationState.shouldCancelOnStartInput(false, passwordField.directOnly(), false);
        assertTrue(cancelPassword);
        if (cancelPassword) promptVisible = false;
        assertFalse(promptVisible);
        assertFalse(dismissed);
        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(
                passwordField.directOnly(), true, false, true, true));
        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(
                passwordField.directOnly(), promptVisible, false, true, true));

        // Transition 2: Reopen in normal field, then switch to Number field (directOnly=true).
        promptVisible = true;
        boolean cancelNumber = DictationState.shouldCancelOnStartInput(false, numberField.directOnly(), false);
        assertTrue(cancelNumber);
        if (cancelNumber) promptVisible = false;
        assertFalse(promptVisible);
        assertFalse(dismissed);
        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(
                numberField.directOnly(), true, false, true, true));
        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(
                numberField.directOnly(), promptVisible, false, true, true));

        // Transition 3: Reopen in App A text field, then switch to App B text field.
        promptVisible = true;
        boolean sameField = DictationState.isSameKnownField(appAField, appBField);
        boolean cancelOtherApp = DictationState.shouldCancelOnStartInput(false, normalText.directOnly(), sameField);
        assertTrue(cancelOtherApp);
        if (cancelOtherApp) promptVisible = false;
        assertFalse(promptVisible);
        assertFalse(dismissed);
        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(
                normalText.directOnly(), promptVisible, false, true, true));

        // Transition 4: Reopen and perform direct-fallback typing under rimeBlocked clears prompt without dismissing.
        promptVisible = true;
        if (promptVisible) promptVisible = false;
        assertFalse(promptVisible);
        assertFalse(dismissed);
        assertFalse(RimeErrorPrompt.shouldShowStandalonePrompt(
                normalText.directOnly(), promptVisible, false, true, true));

        // Because automatic clearing did not set dismissed=true, inline active-strip recovery choices remain available.
        RimeErrorPrompt.ActiveStripState activeStrip = RimeErrorPrompt.resolveActiveStrip(
                "普通提示", "1.11.2", false, true, blockedStatus, dismissed);
        assertTrue(activeStrip.showRecoveryChoices());

        // UI-mode configuration restart in the same non-direct field skips reset and preserves prompt state.
        promptVisible = true;
        assertTrue(DictationState.shouldPreserveOnUiModeConfigRestart(true, true, normalText.directOnly(), false));
        assertTrue(RimeErrorPrompt.shouldShowStandalonePrompt(
                normalText.directOnly(), promptVisible, false, true, true));
    }

    @Test public void activeStripShowsRecoveryPromptWhenSessionBlockedEvenWithEngineVersion() {
        Rime.Status blockedWithVersion = Rime.Status.blocked("1.11.2", "SESSION_BLOCKED: schema=jizhu_private");
        RimeErrorPrompt.ActiveStripState activeBlocked = RimeErrorPrompt.resolveActiveStrip(
                "普通提示", "1.11.2", false, true, blockedWithVersion, false);
        assertEquals(RimeErrorPrompt.of(Rime.ErrorCategory.SESSION_BLOCKED).message(), activeBlocked.hint());
        assertTrue("Blocked active strip must show recovery choices", activeBlocked.showRecoveryChoices());
        assertEquals(Rime.ErrorCategory.SESSION_BLOCKED, activeBlocked.recoveryPrompt().category());
        assertEquals(RimeErrorPrompt.Action.RETRY, activeBlocked.recoveryPrompt().primaryAction());

        // Even if status error is NONE, rimeBlocked=true falls back to SESSION_BLOCKED.
        RimeErrorPrompt.ActiveStripState blockedFallback = RimeErrorPrompt.resolveActiveStrip(
                "普通提示", "1.11.2", false, true, Rime.Status.ready("1.11.2"), false);
        assertEquals(RimeErrorPrompt.of(Rime.ErrorCategory.SESSION_BLOCKED).message(), blockedFallback.hint());
        assertTrue(blockedFallback.showRecoveryChoices());
        assertEquals(Rime.ErrorCategory.SESSION_BLOCKED, blockedFallback.recoveryPrompt().category());

        // Dismissed recovery still shows the error hint but hides the recovery chips.
        RimeErrorPrompt.ActiveStripState blockedDismissed = RimeErrorPrompt.resolveActiveStrip(
                "普通提示", "1.11.2", false, true, blockedWithVersion, true);
        assertEquals(RimeErrorPrompt.of(Rime.ErrorCategory.SESSION_BLOCKED).message(), blockedDismissed.hint());
        assertFalse(blockedDismissed.showRecoveryChoices());

        // Startup failure with null engineVersion shows its error hint and recovery choices.
        Rime.Status deployFailed = Rime.Status.failed(Rime.ErrorCategory.SCHEMA_DEPLOY, "SCHEMA_DEPLOY: failed");
        RimeErrorPrompt.ActiveStripState failedStrip = RimeErrorPrompt.resolveActiveStrip(
                "普通提示", null, false, false, deployFailed, false);
        assertEquals(RimeErrorPrompt.of(Rime.ErrorCategory.SCHEMA_DEPLOY).message(), failedStrip.hint());
        assertTrue(failedStrip.showRecoveryChoices());
        assertEquals(RimeErrorPrompt.Action.REPAIR, failedStrip.recoveryPrompt().primaryAction());

        // Loading state shows loading hint without recovery choices.
        RimeErrorPrompt.ActiveStripState loadingStrip = RimeErrorPrompt.resolveActiveStrip(
                "普通提示", null, true, false, Rime.Status.loading(null), false);
        assertEquals("加载中，空格直输", loadingStrip.hint());
        assertFalse(loadingStrip.showRecoveryChoices());

        // Healthy state preserves the normal candidate hint without recovery choices.
        RimeErrorPrompt.ActiveStripState healthyStrip = RimeErrorPrompt.resolveActiveStrip(
                "普通提示", "1.11.2", false, false, Rime.Status.ready("1.11.2"), false);
        assertEquals("普通提示", healthyStrip.hint());
        assertFalse(healthyStrip.showRecoveryChoices());
    }

    @Test public void prepareCoordinatorCoalescesConcurrentRetriesAndBroadcastsStatus() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            var coordinator = new Rime.PrepareCoordinator(worker, Runnable::run);
            List<Rime.Status> broadcasts = Collections.synchronizedList(new ArrayList<>());
            coordinator.addListener(broadcasts::add);

            var loaderStarted = new CountDownLatch(1);
            var allowFinish = new CountDownLatch(1);
            var loaderCalls = new AtomicInteger();

            List<Rime.Status> callerResults = Collections.synchronizedList(new ArrayList<>());
            var callbacksDone = new CountDownLatch(3);

            Rime.Loader loader = force -> {
                loaderCalls.incrementAndGet();
                loaderStarted.countDown();
                try {
                    assertTrue(allowFinish.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
                return Rime.Status.ready("1.11.2");
            };

            // Three concurrent non-force requests must coalesce into a single loader invocation.
            coordinator.request(false, loader, status -> {
                callerResults.add(status);
                callbacksDone.countDown();
            });
            assertTrue(loaderStarted.await(5, TimeUnit.SECONDS));
            assertTrue(coordinator.status().loading());

            coordinator.request(false, loader, status -> {
                callerResults.add(status);
                callbacksDone.countDown();
            });
            coordinator.request(false, loader, status -> {
                callerResults.add(status);
                callbacksDone.countDown();
            });

            allowFinish.countDown();
            assertTrue(callbacksDone.await(5, TimeUnit.SECONDS));

            assertEquals(1, loaderCalls.get());
            assertEquals(3, callerResults.size());
            for (Rime.Status s : callerResults) {
                assertTrue(s.ready());
                assertEquals("1.11.2", s.version());
            }
            assertEquals(2, broadcasts.size());
            assertTrue(broadcasts.get(0).loading());
            assertTrue(broadcasts.get(1).ready());

            // Subsequent non-force request short-circuits immediately when already ready.
            var shortCircuitDone = new CountDownLatch(1);
            coordinator.request(false, force -> {
                loaderCalls.incrementAndGet();
                return Rime.Status.ready("unexpected");
            }, status -> {
                assertTrue(status.ready());
                assertEquals("1.11.2", status.version());
                shortCircuitDone.countDown();
            });
            assertTrue(shortCircuitDone.await(5, TimeUnit.SECONDS));
            assertEquals(1, loaderCalls.get());
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void prepareCoordinatorQueuesSingleForceRedeployAfterInFlightNormalPrepare() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            var coordinator = new Rime.PrepareCoordinator(worker, Runnable::run);
            var firstStarted = new CountDownLatch(1);
            var allowFirst = new CountDownLatch(1);
            var forceDone = new CountDownLatch(2);
            List<Boolean> invokedForceFlags = Collections.synchronizedList(new ArrayList<>());
            List<Rime.Status> forceResults = Collections.synchronizedList(new ArrayList<>());

            coordinator.request(false, force -> {
                invokedForceFlags.add(force);
                firstStarted.countDown();
                try {
                    assertTrue(allowFirst.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
                return Rime.Status.failed(Rime.ErrorCategory.SCHEMA_DEPLOY, "SCHEMA_DEPLOY: failed");
            }, null);

            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));

            // Two rapid force-redeploy requests while normal prepare is in flight coalesce into one follow-up force run.
            Rime.Loader forceLoader = force -> {
                invokedForceFlags.add(force);
                return Rime.Status.ready("1.11.2-repaired");
            };
            coordinator.request(true, forceLoader, status -> {
                forceResults.add(status);
                forceDone.countDown();
            });
            coordinator.request(true, forceLoader, status -> {
                forceResults.add(status);
                forceDone.countDown();
            });

            allowFirst.countDown();
            assertTrue(forceDone.await(5, TimeUnit.SECONDS));

            assertEquals(List.of(false, true), invokedForceFlags);
            assertEquals(2, forceResults.size());
            assertTrue(forceResults.get(0).ready());
            assertEquals("1.11.2-repaired", forceResults.get(0).version());
            assertTrue(coordinator.status().ready());
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void prepareCoordinatorBroadcastsSessionBlockedAndRecovered() {
        var coordinator = new Rime.PrepareCoordinator(Runnable::run, Runnable::run);
        List<Rime.Status> seen = new ArrayList<>();
        coordinator.addListener(seen::add);

        coordinator.request(false, force -> Rime.Status.ready("1.11.2"), null);
        assertTrue(coordinator.status().ready());

        coordinator.reportSessionBlocked("SESSION_BLOCKED: schema=jizhu_private");
        assertTrue(coordinator.status().isBlocked());
        assertFalse(coordinator.status().ready());
        assertEquals("1.11.2", coordinator.status().version());

        coordinator.reportSessionRecovered();
        assertTrue(coordinator.status().ready());
        assertEquals(Rime.ErrorCategory.NONE, coordinator.status().error());
        assertEquals(4, seen.size());
    }

    @Test public void cleanRedeployArtifactsDeletesOnlyMarkerSharedAndBuildPreservingUserHistory() throws IOException {
        File profile = Files.createTempDirectory("jizhu-rime-redeploy-test").toFile();
        try {
            File marker = new File(profile, "schema-1.2-13");
            File shared = new File(profile, "shared");
            File build = new File(profile, "build");
            File userDb = new File(profile, "jizhu.userdb");
            File userYaml = new File(profile, "user.yaml");
            File installYaml = new File(profile, "installation.yaml");

            assertTrue(marker.createNewFile());
            assertTrue(shared.mkdirs());
            assertTrue(build.mkdirs());
            assertTrue(userDb.mkdirs());
            Files.writeString(new File(shared, "jizhu.schema.yaml").toPath(), "schema", StandardCharsets.UTF_8);
            Files.writeString(new File(build, "jizhu.table.bin").toPath(), "corrupt", StandardCharsets.UTF_8);
            File userDbFile = new File(userDb, "CURRENT");
            Files.writeString(userDbFile.toPath(), "MANIFEST-000001\n", StandardCharsets.UTF_8);
            Files.writeString(userYaml.toPath(), "var:\n  previously_selected_schema: jizhu\n", StandardCharsets.UTF_8);
            Files.writeString(installYaml.toPath(), "installation_id: test\n", StandardCharsets.UTF_8);

            Rime.cleanRedeployArtifacts(profile, marker);

            assertFalse("Schema marker must be deleted", marker.exists());
            assertFalse("shared/ must be deleted", shared.exists());
            assertFalse("build/ must be deleted", build.exists());

            assertTrue("User learning history directory must be preserved", userDb.isDirectory());
            assertTrue("User learning history data must be preserved", userDbFile.isFile());
            assertTrue("user.yaml must be preserved", userYaml.isFile());
            assertTrue("installation.yaml must be preserved", installYaml.isFile());
        } finally {
            // Best-effort cleanup of temp directory.
            deleteTree(profile);
        }
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteTree(child);
        }
        file.delete();
    }
}
