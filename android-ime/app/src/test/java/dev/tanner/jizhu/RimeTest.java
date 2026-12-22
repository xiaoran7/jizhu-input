package dev.tanner.jizhu;

import org.junit.Test;

import static org.junit.Assert.*;

public class RimeTest {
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
}
