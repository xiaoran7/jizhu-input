package dev.tanner.jizhu;

import org.junit.Test;

import static dev.tanner.jizhu.SetupState.MicPermission;
import static dev.tanner.jizhu.SetupState.MicPermission.Mode.*;
import static org.junit.Assert.*;

public class SetupStateTest {
    @Test public void micPermissionTransitionsThroughTwoDenialsToSettingsRecoveryAndGrantReset() {
        // Initial launch before any request: should request normally.
        assertEquals(NEEDS_REQUEST, MicPermission.evaluate(false, false, false));

        // First denial: Android shows rationale.
        assertEquals(RATIONALE_NEEDED, MicPermission.onPermissionResult(false, true));
        assertTrue(MicPermission.nextHasRequested(false, true));
        assertEquals(RATIONALE_NEEDED, MicPermission.evaluate(false, true, true));

        // Second denial: Android stops showing rationale -> permanent denial.
        assertEquals(PERMANENTLY_DENIED, MicPermission.onPermissionResult(false, false));
        assertTrue(MicPermission.nextHasRequested(false, true));
        // Persisted hasRequested keeps permanent denial across Activity recreation.
        assertEquals(PERMANENTLY_DENIED, MicPermission.evaluate(false, true, false));

        // Returning from Android app settings with permission granted hides control and resets history.
        assertEquals(GRANTED, MicPermission.evaluate(true, true, false));
        assertFalse(MicPermission.nextHasRequested(true, true));
        assertEquals(GRANTED, MicPermission.onPermissionResult(true, false));
    }

    @Test public void pastedTokenSurvivesUrlEditsWhilePreloadedTokenClearsOnOriginChange() {
        var saved = new JizhuEventReporter.Settings("https://sync.example.com/jizhu", "saved-secret",
                true, false, false, false);
        var form = new SetupState.SyncForm(saved);
        assertTrue(form.isTokenPreloaded());

        // Same-origin edits (trailing slash, path change, explicit default port, case) preserve preloaded token.
        assertFalse(form.shouldClearTokenOnAddressChange("https://sync.example.com/jizhu/"));
        assertFalse(form.shouldClearTokenOnAddressChange("https://SYNC.EXAMPLE.COM:443/other"));
        assertTrue(form.isTokenPreloaded());

        // Incomplete/unparseable mid-edit URI does not prematurely clear.
        assertFalse(form.shouldClearTokenOnAddressChange("https://"));
        assertTrue(form.isTokenPreloaded());

        // Changing host/port/scheme clears preloaded token once.
        assertTrue(form.shouldClearTokenOnAddressChange("https://other.example.com/jizhu"));
        assertFalse(form.isTokenPreloaded());
        assertFalse(form.shouldClearTokenOnAddressChange("https://third.example.com"));

        // Re-saved token becomes preloaded again and clears if port changes.
        form.onSaved(new JizhuEventReporter.Settings("https://other.example.com", "new-secret",
                true, false, false, false));
        assertTrue(form.isTokenPreloaded());
        assertTrue(form.shouldClearTokenOnAddressChange("https://other.example.com:8443"));
        assertFalse(form.isTokenPreloaded());

        // User-pasted token is NEVER cleared on any URL edit (including origin change or empty URL).
        form.onSaved(saved);
        form.onTokenUserEdited();
        assertFalse(form.isTokenPreloaded());
        assertFalse(form.shouldClearTokenOnAddressChange("https://brand-new.example.org"));
        assertFalse(form.shouldClearTokenOnAddressChange(""));
    }

    @Test public void preloadedTokenClearsWhenAddressClearedToEmpty() {
        var saved = new JizhuEventReporter.Settings("https://sync.example.com", "saved-secret",
                true, false, false, false);
        var form = new SetupState.SyncForm(saved);
        assertTrue(form.shouldClearTokenOnAddressChange(""));
        assertFalse(form.isTokenPreloaded());
    }

    @Test public void dirtyTrackingCoversAllFourSwitchesAddressAndToken() {
        var saved = new JizhuEventReporter.Settings("https://sync.example.com", "secret",
                true, false, true, false);
        var form = new SetupState.SyncForm(saved);

        assertFalse(form.isDirty("https://sync.example.com", "secret", true, false, true, false));
        assertFalse(form.isDirty("  https://sync.example.com  ", " secret ", true, false, true, false));

        // Toggling each of the four switches individually marks dirty.
        assertTrue(form.isDirty("https://sync.example.com", "secret", false, false, true, false));
        assertTrue(form.isDirty("https://sync.example.com", "secret", true, true, true, false));
        assertTrue(form.isDirty("https://sync.example.com", "secret", true, false, false, false));
        assertTrue(form.isDirty("https://sync.example.com", "secret", true, false, true, true));

        // Editing address or token marks dirty.
        assertTrue(form.isDirty("https://other.example.com", "secret", true, false, true, false));
        assertTrue(form.isDirty("https://sync.example.com", "updated-secret", true, false, true, false));

        // Saving resets dirty baseline.
        var updated = new JizhuEventReporter.Settings("https://other.example.com", "updated-secret",
                true, true, true, true);
        form.onSaved(updated);
        assertFalse(form.isDirty("https://other.example.com", "updated-secret", true, true, true, true));
    }

    @Test public void normalizedOriginHandlesDefaultPortsCaseAndInvalidInputs() {
        assertEquals("https://example.com:443", SetupState.SyncForm.normalizedOrigin("https://Example.COM/a/b"));
        assertEquals("https://example.com:443", SetupState.SyncForm.normalizedOrigin("https://example.com:443"));
        assertEquals("https://example.com:8443", SetupState.SyncForm.normalizedOrigin("https://example.com:8443/"));
        assertEquals("http://127.0.0.1:4393", SetupState.SyncForm.normalizedOrigin("http://127.0.0.1:4393"));
        assertEquals("http://localhost:80", SetupState.SyncForm.normalizedOrigin("http://LOCALHOST"));
        assertEquals("", SetupState.SyncForm.normalizedOrigin("   "));
        assertNull(SetupState.SyncForm.normalizedOrigin("https://"));
        assertNull(SetupState.SyncForm.normalizedOrigin("ftp://example.com"));
        assertNull(SetupState.SyncForm.normalizedOrigin("not a uri ://"));
    }

    @Test public void backGuardRegistersOnlyWhileDirtyUnregistersWhenCleanOrDestroyed() {
        var guard = new SetupState.BackGuard();
        assertFalse(guard.isRegistered());
        assertEquals(SetupState.BackGuard.Action.NONE, guard.onDirtyChanged(false));
        assertEquals(SetupState.BackGuard.BackHandling.EXIT, SetupState.BackGuard.onBackRequested(false));
        assertEquals(SetupState.BackGuard.BackHandling.PROMPT_DIRTY, SetupState.BackGuard.onBackRequested(true));

        assertEquals(SetupState.BackGuard.Action.REGISTER, guard.onDirtyChanged(true));
        assertTrue(guard.isRegistered());
        assertEquals(SetupState.BackGuard.Action.NONE, guard.onDirtyChanged(true));

        assertEquals(SetupState.BackGuard.Action.UNREGISTER, guard.onDirtyChanged(false));
        assertFalse(guard.isRegistered());
        assertEquals(SetupState.BackGuard.Action.NONE, guard.onDirtyChanged(false));

        assertEquals(SetupState.BackGuard.Action.REGISTER, guard.onDirtyChanged(true));
        assertEquals(SetupState.BackGuard.Action.UNREGISTER, guard.onDestroy());
        assertFalse(guard.isRegistered());
        assertEquals(SetupState.BackGuard.Action.NONE, guard.onDestroy());
        assertEquals(SetupState.BackGuard.Action.NONE, guard.onDirtyChanged(true));
    }

    @Test public void tokenClearedNoticeShowsOnOriginClearAndClearsOnUserEditOrSave() {
        var saved = new JizhuEventReporter.Settings("https://sync.example.com/jizhu", "saved-secret",
                true, false, false, false);
        var form = new SetupState.SyncForm(saved);
        assertFalse(form.isTokenClearedNoticeVisible());

        // Same-origin or unparseable mid-edit address does not show notice.
        assertFalse(form.shouldClearTokenOnAddressChange("https://sync.example.com/other"));
        assertFalse(form.shouldClearTokenOnAddressChange("https://"));
        assertFalse(form.isTokenClearedNoticeVisible());

        // Origin change clears preloaded token and enables inline security notice.
        assertTrue(form.shouldClearTokenOnAddressChange("https://other.example.com"));
        assertTrue(form.isTokenClearedNoticeVisible());

        // Further address edits keep notice visible until user edits token or saves.
        assertFalse(form.shouldClearTokenOnAddressChange("https://third.example.com"));
        assertTrue(form.isTokenClearedNoticeVisible());

        // Typing a new token clears the notice.
        form.onTokenUserEdited();
        assertFalse(form.isTokenClearedNoticeVisible());

        // Saving also clears the notice after an origin-triggered token clear.
        form.onSaved(saved);
        assertTrue(form.shouldClearTokenOnAddressChange("https://other.example.com:8443"));
        assertTrue(form.isTokenClearedNoticeVisible());
        form.onSaved(new JizhuEventReporter.Settings("https://other.example.com:8443", "new-secret",
                true, false, false, false));
        assertFalse(form.isTokenClearedNoticeVisible());
    }

    @Test public void tokenVisibilityTogglesUpdatesDescriptionsAndResetsOnPauseOrSave() {
        var saved = new JizhuEventReporter.Settings("https://sync.example.com", "saved-secret",
                true, false, false, false);
        var form = new SetupState.SyncForm(saved);
        assertFalse(form.isTokenVisible());
        assertEquals("显示", form.tokenVisibilityButtonLabel());
        assertEquals("显示访问令牌", form.tokenVisibilityContentDescription());

        assertTrue(form.toggleTokenVisibility());
        assertTrue(form.isTokenVisible());
        assertEquals("隐藏", form.tokenVisibilityButtonLabel());
        assertEquals("隐藏访问令牌", form.tokenVisibilityContentDescription());

        assertTrue(form.resetTokenVisibility());
        assertFalse(form.isTokenVisible());
        assertEquals("显示", form.tokenVisibilityButtonLabel());
        assertFalse(form.resetTokenVisibility());

        assertTrue(form.toggleTokenVisibility());
        form.onSaved(saved);
        assertFalse(form.isTokenVisible());
    }

    @Test public void saveVerificationTracksGenerationsAndCancelsOnUserEdit() {
        var verification = new SetupState.SaveVerification();
        assertFalse(verification.isVerifying());
        assertEquals("保存设置", verification.saveButtonLabel());
        assertFalse(verification.hasFeedback());
        assertEquals("", verification.feedbackText());
        assertEquals(SetupState.SaveVerification.FeedbackTone.NONE, verification.feedbackTone());

        int gen1 = verification.begin();
        assertTrue(verification.isVerifying());
        assertEquals("正在验证…", verification.saveButtonLabel());
        assertTrue(verification.hasFeedback());
        assertEquals("已保存，正在验证服务连接与令牌…", verification.feedbackText());
        assertEquals(SetupState.SaveVerification.FeedbackTone.MUTED, verification.feedbackTone());

        // Stale or mismatched generation does not clear busy state or overwrite verifying feedback.
        var authError = new JizhuEventReporter.VerificationResult(
                JizhuEventReporter.VerificationResult.State.AUTH_ERROR, 401);
        assertFalse(verification.finish(gen1 - 1, authError));
        assertFalse(verification.finish(gen1 + 1, authError));
        assertTrue(verification.isVerifying());
        assertEquals("已保存，正在验证服务连接与令牌…", verification.feedbackText());

        // Matching generation completes verification, re-enables save button, and displays verified feedback.
        var verified = new JizhuEventReporter.VerificationResult(
                JizhuEventReporter.VerificationResult.State.VERIFIED, 200);
        assertTrue(verification.finish(gen1, verified));
        assertFalse(verification.isVerifying());
        assertEquals("保存设置", verification.saveButtonLabel());
        assertTrue(verification.hasFeedback());
        assertEquals("已保存，连接与令牌验证通过", verification.feedbackText());
        assertEquals(SetupState.SaveVerification.FeedbackTone.SUCCESS, verification.feedbackTone());

        // User edit after a completed save clears old success feedback.
        verification.cancel();
        assertFalse(verification.isVerifying());
        assertFalse(verification.hasFeedback());
        assertEquals("", verification.feedbackText());
        assertEquals(SetupState.SaveVerification.FeedbackTone.NONE, verification.feedbackTone());

        // Save -> edit while verifying -> late callback: button restores, verifying feedback clears,
        // and late callback does not overwrite the cleared state.
        int gen2 = verification.begin();
        assertTrue(verification.isVerifying());
        assertTrue(verification.hasFeedback());
        verification.cancel();
        assertFalse(verification.isVerifying());
        assertEquals("保存设置", verification.saveButtonLabel());
        assertFalse(verification.hasFeedback());
        assertEquals("", verification.feedbackText());
        assertEquals(SetupState.SaveVerification.FeedbackTone.NONE, verification.feedbackTone());
        assertFalse(verification.finish(gen2, verified));
        assertFalse(verification.isVerifying());
        assertEquals("保存设置", verification.saveButtonLabel());
        assertFalse(verification.hasFeedback());
        assertEquals("", verification.feedbackText());
        assertEquals(SetupState.SaveVerification.FeedbackTone.NONE, verification.feedbackTone());

        // Save -> edit -> save again -> stale gen2/gen3 callback cannot overwrite newer generation.
        int gen3 = verification.begin();
        verification.cancel();
        int gen4 = verification.begin();
        assertFalse(verification.finish(gen3, authError));
        assertTrue(verification.isVerifying());
        assertEquals("已保存，正在验证服务连接与令牌…", verification.feedbackText());
        var unreachable = new JizhuEventReporter.VerificationResult(
                JizhuEventReporter.VerificationResult.State.UNREACHABLE, 503);
        assertTrue(verification.finish(gen4, unreachable));
        assertFalse(verification.isVerifying());
        assertEquals(SetupState.SaveVerification.FeedbackTone.WARN, verification.feedbackTone());
        assertTrue(verification.feedbackText().contains("503"));

        // Saving with sync disabled invalidates prior generation, shows disabled feedback, and clears on edit.
        int gen5 = verification.begin();
        verification.showSavedDisabled();
        assertFalse(verification.isVerifying());
        assertEquals("已保存（同步已关闭）", verification.feedbackText());
        assertEquals(SetupState.SaveVerification.FeedbackTone.MUTED, verification.feedbackTone());
        assertFalse(verification.finish(gen5, verified));
        assertEquals("已保存（同步已关闭）", verification.feedbackText());
        verification.cancel();
        assertFalse(verification.hasFeedback());
    }

    @Test public void deviceIdentityFormatsShortSuffixAndBadgeMatchingConsole() {
        assertEquals("440000", SetupState.DeviceIdentity.shortSuffix("550e8400-e29b-41d4-a716-446655440000"));
        assertEquals("Android · 440000", SetupState.DeviceIdentity.badgeLabel("550e8400-e29b-41d4-a716-446655440000"));
        assertEquals("a1b2c3", SetupState.DeviceIdentity.shortSuffix("android-1234a1b2c3"));
        assertEquals("Android · a1b2c3", SetupState.DeviceIdentity.badgeLabel("android-1234a1b2c3"));
        assertEquals("789abc", SetupState.DeviceIdentity.shortSuffix("{12345678-1234-1234-1234-123456789abc}"));
        assertEquals("short", SetupState.DeviceIdentity.shortSuffix("short"));
        assertEquals("Android · short", SetupState.DeviceIdentity.badgeLabel("short"));
        assertEquals("", SetupState.DeviceIdentity.shortSuffix("   "));
        assertEquals("Android", SetupState.DeviceIdentity.badgeLabel(null));
    }

    @Test public void rimeEngineStatusPresentsIdleLoadingReadyFailedAndBlockedStates() {
        var nullStatus = SetupState.RimeEngineStatus.present(null);
        assertEquals(SetupState.RimeEngineStatus.Tone.IDLE, nullStatus.tone());
        assertEquals("修复词库 / 重新部署", nullStatus.buttonLabel());
        assertTrue(nullStatus.buttonEnabled());
        assertEquals("", nullStatus.detail());

        var initial = SetupState.RimeEngineStatus.present(Rime.Status.initial());
        assertEquals(SetupState.RimeEngineStatus.Tone.IDLE, initial.tone());
        assertTrue(initial.buttonEnabled());

        var loading = SetupState.RimeEngineStatus.present(Rime.Status.loading("1.11.2"));
        assertEquals(SetupState.RimeEngineStatus.Tone.LOADING, loading.tone());
        assertEquals("正在部署…", loading.buttonLabel());
        assertFalse(loading.buttonEnabled());
        assertEquals("", loading.detail());

        var ready = SetupState.RimeEngineStatus.present(Rime.Status.ready("1.11.2"));
        assertEquals(SetupState.RimeEngineStatus.Tone.READY, ready.tone());
        assertTrue(ready.summary().contains("1.11.2"));
        assertEquals("", ready.detail());
        assertEquals("修复词库 / 重新部署", ready.buttonLabel());
        assertTrue(ready.buttonEnabled());

        var readyNoVersion = SetupState.RimeEngineStatus.present(Rime.Status.ready(""));
        assertEquals(SetupState.RimeEngineStatus.Tone.READY, readyNoVersion.tone());
        assertEquals("拼音词库正常", readyNoVersion.summary());

        var failed = SetupState.RimeEngineStatus.present(
                Rime.Status.failed(Rime.ErrorCategory.SCHEMA_DEPLOY, "SCHEMA_DEPLOY: open failed (deploy=true)"));
        assertEquals(SetupState.RimeEngineStatus.Tone.ERROR, failed.tone());
        assertEquals(RimeErrorPrompt.of(Rime.ErrorCategory.SCHEMA_DEPLOY).message(), failed.summary());
        assertEquals("SCHEMA_DEPLOY: open failed (deploy=true)", failed.detail());
        assertTrue(failed.buttonEnabled());

        var blocked = SetupState.RimeEngineStatus.present(
                Rime.Status.blocked("1.11.2", "SESSION_BLOCKED: schema=jizhu_private"));
        assertEquals(SetupState.RimeEngineStatus.Tone.ERROR, blocked.tone());
        assertEquals(RimeErrorPrompt.of(Rime.ErrorCategory.SESSION_BLOCKED).message(), blocked.summary());
        assertEquals("SESSION_BLOCKED: schema=jizhu_private", blocked.detail());
        assertTrue(blocked.buttonEnabled());
    }
}
