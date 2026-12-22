package dev.tanner.jizhu;

import org.junit.Test;

import static org.junit.Assert.*;

public class SelectionTrackerTest {
    @Test public void fastBackspaceThenRetypePreservesPreedit() {
        var tracker = new SelectionTracker();
        tracker.reset(5, 5);
        tracker.onBackspace();
        // Delayed callback arrives after the user has already started typing new pinyin.
        assertTrue(tracker.onUpdateSelection(5, 5, 4, 4));
        // Subsequent commit from the synced cursor also matches.
        tracker.onCommit(2);
        assertTrue(tracker.onUpdateSelection(4, 4, 6, 6));
    }

    @Test public void longPressRepeatedBackspaceHandlesDelayedAndCoalescedCallbacks() {
        var delayed = new SelectionTracker();
        delayed.reset(10, 10);
        for (int i = 0; i < 4; i++) delayed.onBackspace();
        assertTrue(delayed.onUpdateSelection(10, 10, 9, 9));
        assertTrue(delayed.onUpdateSelection(9, 9, 8, 8));
        assertTrue(delayed.onUpdateSelection(8, 8, 7, 7));
        assertTrue(delayed.onUpdateSelection(7, 7, 6, 6));
        assertFalse(delayed.onUpdateSelection(6, 6, 2, 2));

        var coalesced = new SelectionTracker();
        coalesced.reset(10, 10);
        for (int i = 0; i < 4; i++) coalesced.onBackspace();
        assertTrue(coalesced.onUpdateSelection(10, 10, 6, 6));
        // A follow-up commit after coalesced backspaces still matches cleanly.
        coalesced.onCommit(1);
        assertTrue(coalesced.onUpdateSelection(6, 6, 7, 7));
    }

    @Test public void surrogatePairDeletionMatchesTwoUtf16Units() {
        var tracker = new SelectionTracker();
        tracker.reset(5, 5);
        tracker.onBackspace();
        assertTrue(tracker.onUpdateSelection(5, 5, 3, 3));

        // Two consecutive emoji backspaces with separate callbacks.
        tracker.reset(10, 10);
        tracker.onBackspace();
        tracker.onBackspace();
        assertTrue(tracker.onUpdateSelection(10, 10, 8, 8));
        assertTrue(tracker.onUpdateSelection(8, 8, 6, 6));
        assertFalse(tracker.onUpdateSelection(6, 6, 4, 4));
    }

    @Test public void voiceConfirmationAdvancesCursorAndClearsSelection() {
        var tracker = new SelectionTracker();
        tracker.reset(4, 4);
        tracker.onCommit("你好世界".length());
        assertTrue(tracker.onUpdateSelection(4, 4, 8, 8));

        // Voice confirmation replacing an existing selection.
        tracker.reset(2, 7);
        assertTrue(tracker.hasSelection());
        tracker.onCommit("测试".length());
        assertFalse(tracker.hasSelection());
        assertTrue(tracker.onUpdateSelection(2, 7, 4, 4));
    }

    @Test public void unknownInitialCursorMatchesPendingEditsAndSyncs() {
        var withOldStart = new SelectionTracker();
        withOldStart.reset(-1, -1);
        withOldStart.onCommit(3);
        assertTrue(withOldStart.onUpdateSelection(5, 5, 8, 8));
        withOldStart.onBackspace();
        assertTrue(withOldStart.onUpdateSelection(8, 8, 7, 7));

        var withoutOldStart = new SelectionTracker();
        withoutOldStart.reset(-1, -1);
        withoutOldStart.onCommit(3);
        assertTrue(withoutOldStart.onUpdateSelection(-1, -1, 10, 10));
        // Now synced to 10, so an external tap is detected.
        assertFalse(withoutOldStart.onUpdateSelection(10, 10, 2, 2));

        var impossiblePosition = new SelectionTracker();
        impossiblePosition.reset(-1, -1);
        impossiblePosition.onCommit(3);
        assertFalse(impossiblePosition.onUpdateSelection(-1, -1, 1, 1));
    }

    @Test public void backspaceAtIndexZeroDoesNotRecordPendingDeletion() {
        var tracker = new SelectionTracker();
        tracker.reset(0, 0);
        tracker.onBackspace();
        // An external tap later must not be misclassified as a self-edit.
        assertFalse(tracker.onUpdateSelection(0, 0, 0, 0));

        // Backspace beyond index 0 after deleting the last character.
        tracker.reset(1, 1);
        tracker.onBackspace();
        tracker.onBackspace();
        assertTrue(tracker.onUpdateSelection(1, 1, 0, 0));
        tracker.onCommit(2);
        assertTrue(tracker.onUpdateSelection(0, 0, 2, 2));
    }

    @Test public void externalMovesSelectionsAndFieldSwitchesResetPendingState() {
        var tracker = new SelectionTracker();
        tracker.reset(5, 5);
        assertFalse(tracker.onUpdateSelection(5, 5, 2, 2));

        // Non-collapsed selection is always external and sets hasSelection.
        tracker.onCommit(2);
        assertFalse(tracker.onUpdateSelection(2, 2, 1, 4));
        assertTrue(tracker.hasSelection());

        // Deleting a selection via empty commit clears hasSelection and matches collapsed cursor.
        tracker.onCommit(0);
        assertFalse(tracker.hasSelection());
        assertTrue(tracker.onUpdateSelection(1, 4, 1, 1));

        // Field switch clears pending edits from the previous field.
        tracker.onCommit(3);
        tracker.reset(10, 10);
        assertFalse(tracker.onUpdateSelection(10, 10, 13, 13));
    }
}
