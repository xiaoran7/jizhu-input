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
}
