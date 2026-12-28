package dev.tanner.jizhu;

import org.junit.Test;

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
}
