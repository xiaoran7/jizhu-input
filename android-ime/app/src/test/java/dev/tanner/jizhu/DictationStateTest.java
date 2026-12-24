package dev.tanner.jizhu;

import org.junit.Test;

import static dev.tanner.jizhu.DictationState.FinishViewAction;
import static dev.tanner.jizhu.DictationState.ViewState;
import static dev.tanner.jizhu.DictationState.Visibility;
import static org.junit.Assert.*;

public class DictationStateTest {
    @Test public void snapshotStoresTextAndClampsSelectionBounds() {
        DictationState state = new DictationState();
        assertEquals("", state.text());
        assertEquals(0, state.selectionStart());
        assertEquals(0, state.selectionEnd());

        // Normal in-range selection.
        state.snapshot("你好世界", 1, 3);
        assertEquals("你好世界", state.text());
        assertEquals(1, state.selectionStart());
        assertEquals(3, state.selectionEnd());

        // Reverse selection preserves anchor and focus within bounds.
        state.snapshot("你好世界", 4, 2);
        assertEquals(4, state.selectionStart());
        assertEquals(2, state.selectionEnd());

        // Negative indices default to text.length().
        state.snapshot("测试草稿", -1, -1);
        assertEquals("测试草稿", state.text());
        assertEquals(4, state.selectionStart());
        assertEquals(4, state.selectionEnd());

        // Out-of-bounds positive indices clamp to text.length().
        state.snapshot("abc", 10, 99);
        assertEquals("abc", state.text());
        assertEquals(3, state.selectionStart());
        assertEquals(3, state.selectionEnd());

        // Mixed negative and out-of-bounds indices on empty/null text clamp to 0.
        state.snapshot("", -1, 5);
        assertEquals("", state.text());
        assertEquals(0, state.selectionStart());
        assertEquals(0, state.selectionEnd());

        state.snapshot(null, -3, 2);
        assertEquals("", state.text());
        assertEquals(0, state.selectionStart());
        assertEquals(0, state.selectionEnd());
    }

    @Test public void setTextMovesCaretToEndAndClearResetsState() {
        DictationState state = new DictationState();
        state.setText("离线听写结果");
        assertEquals("离线听写结果", state.text());
        assertEquals(6, state.selectionStart());
        assertEquals(6, state.selectionEnd());

        state.setText(null);
        assertEquals("", state.text());
        assertEquals(0, state.selectionStart());
        assertEquals(0, state.selectionEnd());

        state.snapshot("保留文本", 1, 2);
        state.clear();
        assertEquals("", state.text());
        assertEquals(0, state.selectionStart());
        assertEquals(0, state.selectionEnd());
    }

    @Test public void clampSelectionHandlesNegativeLengthAndBoundaryValues() {
        assertEquals(0, DictationState.clampSelection(-1, 0));
        assertEquals(0, DictationState.clampSelection(0, 0));
        assertEquals(0, DictationState.clampSelection(5, 0));
        assertEquals(0, DictationState.clampSelection(-1, -5));
        assertEquals(5, DictationState.clampSelection(-1, 5));
        assertEquals(0, DictationState.clampSelection(0, 5));
        assertEquals(3, DictationState.clampSelection(3, 5));
        assertEquals(5, DictationState.clampSelection(5, 5));
        assertEquals(5, DictationState.clampSelection(8, 5));
    }

    @Test public void viewStateMatchesIdleRecordingAndReviewModes() {
        ViewState idle = DictationState.viewState(false, false);
        assertEquals(Visibility.GONE, idle.draftVisibility());
        assertFalse(idle.draftEnabled());
        assertEquals(Visibility.VISIBLE, idle.keysVisibility());
        assertFalse(DictationState.isActive(false, false));

        ViewState recording = DictationState.viewState(true, false);
        assertEquals(Visibility.VISIBLE, recording.draftVisibility());
        assertFalse(recording.draftEnabled());
        assertEquals(Visibility.INVISIBLE, recording.keysVisibility());
        assertTrue(DictationState.isActive(true, false));

        ViewState review = DictationState.viewState(false, true);
        assertEquals(Visibility.VISIBLE, review.draftVisibility());
        assertTrue(review.draftEnabled());
        assertEquals(Visibility.VISIBLE, review.keysVisibility());
        assertTrue(DictationState.isActive(false, true));

        // Recording takes precedence if both flags are defensively set.
        ViewState both = DictationState.viewState(true, true);
        assertEquals(Visibility.VISIBLE, both.draftVisibility());
        assertFalse(both.draftEnabled());
        assertEquals(Visibility.INVISIBLE, both.keysVisibility());
        assertTrue(DictationState.isActive(true, true));
    }

    @Test public void startInputCancellationGuardsRestartingNonDirectFields() {
        // New field always cancels dictation and clears composition.
        assertTrue(DictationState.shouldCancelOnStartInput(false, false));
        assertTrue(DictationState.shouldCancelOnStartInput(false, true));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(false, false, true, false));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(false, false, false, true));

        // Direct-only field always cancels dictation even when restarting.
        assertTrue(DictationState.shouldCancelOnStartInput(true, true));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(true, true, true, false));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(true, true, false, true));

        // Restarting a non-direct field skips cancelVoice().
        assertFalse(DictationState.shouldCancelOnStartInput(true, false));
        // Clear Rime composition only when no voice session is active.
        assertTrue(DictationState.shouldClearCompositionOnStartInput(true, false, false, false));
        assertFalse(DictationState.shouldClearCompositionOnStartInput(true, false, true, false));
        assertFalse(DictationState.shouldClearCompositionOnStartInput(true, false, false, true));
        assertFalse(DictationState.shouldClearCompositionOnStartInput(true, false, true, true));
    }

    @Test public void finishInputViewStopsRecordingWhenHiddenAndPreservesTranscriptDraft() {
        // finishingInput == true always cancels everything.
        assertEquals(FinishViewAction.CANCEL_ALL, DictationState.finishViewAction(true, false, false));
        assertEquals(FinishViewAction.CANCEL_ALL, DictationState.finishViewAction(true, true, false));
        assertEquals(FinishViewAction.CANCEL_ALL, DictationState.finishViewAction(true, false, true));
        assertEquals(FinishViewAction.CANCEL_ALL, DictationState.finishViewAction(true, true, true));

        // finishingInput == false stops active recording, preserves transcript, or does idle reset.
        assertEquals(FinishViewAction.STOP_RECORDING, DictationState.finishViewAction(false, true, false));
        assertEquals(FinishViewAction.STOP_RECORDING, DictationState.finishViewAction(false, true, true));
        assertEquals(FinishViewAction.PRESERVE, DictationState.finishViewAction(false, false, true));
        assertEquals(FinishViewAction.NONE, DictationState.finishViewAction(false, false, false));
    }
}
