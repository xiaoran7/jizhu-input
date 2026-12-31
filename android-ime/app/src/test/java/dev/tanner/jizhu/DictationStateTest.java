package dev.tanner.jizhu;

import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;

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

    @Test public void wordBoundaryHelpersHandleAsciiCjkPunctuationAndSurrogatePairs() {
        // Null, empty, and boundary offsets.
        assertEquals(0, DictationState.previousWordStart(null, 5));
        assertEquals(0, DictationState.previousWordStart("", 0));
        assertEquals(0, DictationState.previousWordStart("hello", 0));
        assertEquals(0, DictationState.previousWordStart("hello", -3));
        assertEquals(0, DictationState.nextWordEnd(null, 0));
        assertEquals(0, DictationState.nextWordEnd("", 0));
        assertEquals(5, DictationState.nextWordEnd("hello", 5));
        assertEquals(5, DictationState.nextWordEnd("hello", 99));

        // ASCII words, underscores, digits, and repeated whitespace.
        assertEquals(6, DictationState.previousWordStart("hello world", 11));
        assertEquals(0, DictationState.previousWordStart("hello   ", 8));
        assertEquals(0, DictationState.previousWordStart("   ", 3));
        assertEquals(0, DictationState.previousWordStart("foo_bar123", 10));
        assertEquals(5, DictationState.nextWordEnd("hello world", 0));
        assertEquals(13, DictationState.nextWordEnd("hello   world", 5));
        assertEquals(3, DictationState.nextWordEnd("   ", 0));

        // CJK runs, Chinese punctuation, and mixed CJK/ASCII boundaries.
        assertEquals(3, DictationState.previousWordStart("你好，世界", 5));
        assertEquals(2, DictationState.previousWordStart("你好，世界", 3));
        assertEquals(0, DictationState.previousWordStart("你好，世界", 2));
        assertEquals(2, DictationState.nextWordEnd("你好，世界", 0));
        assertEquals(3, DictationState.nextWordEnd("你好，世界", 2));
        assertEquals(5, DictationState.nextWordEnd("你好，世界", 3));

        assertEquals(2, DictationState.previousWordStart("你好world", 7));
        assertEquals(0, DictationState.previousWordStart("你好world", 2));
        assertEquals(5, DictationState.previousWordStart("hello你好", 7));
        assertEquals(2, DictationState.nextWordEnd("你好world", 0));
        assertEquals(7, DictationState.nextWordEnd("你好world", 2));
        assertEquals(5, DictationState.nextWordEnd("hello你好", 0));

        // Surrogate pairs (Emoji and CJK Extension B) are never split.
        String emoji = "hello \uD83D\uDE00 world";
        int afterEmoji = 6 + 2;
        assertEquals(afterEmoji + 1, DictationState.previousWordStart(emoji, emoji.length()));
        assertEquals(6, DictationState.previousWordStart(emoji, afterEmoji));
        assertEquals(0, DictationState.previousWordStart(emoji, 6));
        assertEquals(afterEmoji, DictationState.nextWordEnd(emoji, 5));
        assertEquals(emoji.length(), DictationState.nextWordEnd(emoji, afterEmoji));

        String extB = "test \uD840\uDC00\uD840\uDC01 end";
        int afterExtB = 5 + 4;
        assertEquals(5, DictationState.previousWordStart(extB, afterExtB));
        assertEquals(afterExtB, DictationState.nextWordEnd(extB, 4));
    }

    @Test public void viewStateMatchesIdleRecordingAndReviewModes() {
        ViewState idle = DictationState.viewState(false, false);
        assertEquals(Visibility.GONE, idle.draftVisibility());
        assertFalse(idle.draftEnabled());
        assertEquals(Visibility.VISIBLE, idle.keysVisibility());
        assertEquals(Visibility.GONE, idle.dictationPanelVisibility());
        assertFalse(DictationState.isActive(false, false));

        ViewState recording = DictationState.viewState(true, false);
        assertEquals(Visibility.VISIBLE, recording.draftVisibility());
        assertFalse(recording.draftEnabled());
        assertEquals(Visibility.GONE, recording.keysVisibility());
        assertEquals(Visibility.VISIBLE, recording.dictationPanelVisibility());
        assertTrue(DictationState.isActive(true, false));

        ViewState review = DictationState.viewState(false, true);
        assertEquals(Visibility.VISIBLE, review.draftVisibility());
        assertTrue(review.draftEnabled());
        assertEquals(Visibility.VISIBLE, review.keysVisibility());
        assertEquals(Visibility.GONE, review.dictationPanelVisibility());
        assertTrue(DictationState.isActive(false, true));

        // Recording takes precedence if both flags are defensively set.
        ViewState both = DictationState.viewState(true, true);
        assertEquals(Visibility.VISIBLE, both.draftVisibility());
        assertFalse(both.draftEnabled());
        assertEquals(Visibility.GONE, both.keysVisibility());
        assertEquals(Visibility.VISIBLE, both.dictationPanelVisibility());
        assertTrue(DictationState.isActive(true, true));
    }

    @Test public void startInputCancellationGuardsRestartingSameNonDirectFields() {
        // New field always cancels dictation and clears composition.
        assertTrue(DictationState.shouldCancelOnStartInput(false, false, true));
        assertTrue(DictationState.shouldCancelOnStartInput(false, false, false));
        assertTrue(DictationState.shouldCancelOnStartInput(false, true, true));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(false, false, true, true, false, false));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(false, false, true, false, true, false));

        // Direct-only field always cancels dictation even when restarting on the same field.
        assertTrue(DictationState.shouldCancelOnStartInput(true, true, true));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(true, true, true, true, false, false));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(true, true, true, false, true, false));

        // Different or unknown field always cancels dictation even when restarting.
        assertTrue(DictationState.shouldCancelOnStartInput(true, false, false));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(true, false, false, true, false, false));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(true, false, false, false, true, false));

        // Restarting the same known non-direct field skips cancelVoice().
        assertFalse(DictationState.shouldCancelOnStartInput(true, false, true));
        // With unchanged policy, clear Rime composition only when no voice session is active.
        assertTrue(DictationState.shouldClearCompositionOnStartInput(true, false, true, false, false, false));
        assertFalse(DictationState.shouldClearCompositionOnStartInput(true, false, true, true, false, false));
        assertFalse(DictationState.shouldClearCompositionOnStartInput(true, false, true, false, true, false));
        assertFalse(DictationState.shouldClearCompositionOnStartInput(true, false, true, true, true, false));

        // With changed policy on the same field, always clear Rime composition so Rime syncs the new policy.
        assertTrue(DictationState.shouldClearCompositionOnStartInput(true, false, true, true, false, true));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(true, false, true, false, true, true));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(true, false, true, true, true, true));
    }

    @Test public void restartingIntoDifferentOrUnknownFieldCancelsPendingDraft() {
        InputPolicy normal = InputPolicy.classify(InputType.TYPE_CLASS_TEXT, 0);
        InputPolicy.FieldKey fieldA = new InputPolicy.FieldKey("com.example.host", 101, "field_a");
        InputPolicy.FieldKey sameAsA = new InputPolicy.FieldKey("com.example.host", 101, "field_a");
        InputPolicy.FieldKey fieldBDiffId = new InputPolicy.FieldKey("com.example.host", 102, "field_a");
        InputPolicy.FieldKey fieldBDiffName = new InputPolicy.FieldKey("com.example.host", 101, "field_b");
        InputPolicy.FieldKey fieldBDiffPackage = new InputPolicy.FieldKey("com.example.other", 101, "field_a");

        DictationState state = new DictationState();
        state.snapshot("发给A字段的待确认草稿", 2, 6);

        // Same known field on restartInput preserves the pending draft.
        assertTrue(DictationState.isSameKnownField(fieldA, sameAsA));
        assertFalse(DictationState.shouldCancelOnStartInput(
                true, normal.directOnly(), DictationState.isSameKnownField(fieldA, sameAsA)));

        // Reused host view reporting a different FieldKey during restartInput must cancel the draft
        // so confirmVoice() cannot commit field A's draft into field B.
        for (InputPolicy.FieldKey otherField : new InputPolicy.FieldKey[]{
                fieldBDiffId, fieldBDiffName, fieldBDiffPackage, null}) {
            boolean sameField = DictationState.isSameKnownField(fieldA, otherField);
            assertFalse(sameField);
            assertTrue(DictationState.shouldCancelOnStartInput(true, normal.directOnly(), sameField));
            assertTrue(DictationState.shouldClearCompositionOnStartInput(
                    true, normal.directOnly(), sameField, false, true, false));
        }

        // Unknown previous field (e.g. after onFinishInput()) also cancels on restartInput.
        assertFalse(DictationState.isSameKnownField(null, fieldA));
        assertFalse(DictationState.isSameKnownField(null, null));
        assertTrue(DictationState.shouldCancelOnStartInput(
                true, normal.directOnly(), DictationState.isSameKnownField(null, fieldA)));
        assertTrue(DictationState.shouldCancelOnStartInput(
                true, normal.directOnly(), DictationState.isSameKnownField(null, null)));

        // Cancelling clears draft text, selection, and returns view state to idle.
        state.clear();
        assertEquals("", state.text());
        assertEquals(0, state.selectionStart());
        assertEquals(0, state.selectionEnd());
        ViewState idle = DictationState.viewState(false, false);
        assertEquals(Visibility.GONE, idle.draftVisibility());
        assertFalse(idle.draftEnabled());
        assertEquals(Visibility.VISIBLE, idle.keysVisibility());
    }

    @Test public void restartingWithUnidentifiedFieldKeysConservativelyCancelsPendingDraft() {
        InputPolicy normal = InputPolicy.classify(InputType.TYPE_CLASS_TEXT, 0);

        // Two non-null FieldKeys with only packageName (default fieldId=0 or View.NO_ID, null/blank fieldName)
        // do not prove the same logical editor field and must conservatively cancel on restartInput.
        InputPolicy.FieldKey[] unidentifiedFields = {
                new InputPolicy.FieldKey("com.example.host", 0, null),
                new InputPolicy.FieldKey("com.example.host", View.NO_ID, null),
                new InputPolicy.FieldKey("com.example.host", 0, ""),
                new InputPolicy.FieldKey("com.example.host", View.NO_ID, "   ")
        };
        for (InputPolicy.FieldKey unidentified : unidentifiedFields) {
            InputPolicy.FieldKey copy = new InputPolicy.FieldKey(
                    unidentified.packageName(), unidentified.fieldId(), unidentified.fieldName());
            assertFalse(DictationState.hasKnownFieldIdentity(unidentified));
            boolean sameField = DictationState.isSameKnownField(unidentified, copy);
            assertFalse(sameField);
            assertTrue(DictationState.shouldCancelOnStartInput(true, normal.directOnly(), sameField));
            assertTrue(DictationState.shouldClearCompositionOnStartInput(
                    true, normal.directOnly(), sameField, false, true, false));
        }

        // Standard EditText with a valid fieldId and null fieldName, or custom editor with a non-blank
        // fieldName and unset fieldId (0 or View.NO_ID), carries a known field identity.
        InputPolicy.FieldKey idOnly = new InputPolicy.FieldKey("com.example.host", 42, null);
        InputPolicy.FieldKey nameOnlyZeroId = new InputPolicy.FieldKey("com.example.host", 0, "compose_box");
        InputPolicy.FieldKey nameOnlyNoId = new InputPolicy.FieldKey("com.example.host", View.NO_ID, "compose_box");
        for (InputPolicy.FieldKey identified : new InputPolicy.FieldKey[]{idOnly, nameOnlyZeroId, nameOnlyNoId}) {
            InputPolicy.FieldKey copy = new InputPolicy.FieldKey(
                    identified.packageName(), identified.fieldId(), identified.fieldName());
            assertTrue(DictationState.hasKnownFieldIdentity(identified));
            boolean sameField = DictationState.isSameKnownField(identified, copy);
            assertTrue(sameField);
            assertFalse(DictationState.shouldCancelOnStartInput(true, normal.directOnly(), sameField));
        }
    }

    @Test public void restartingFromNormalToIncognitoSyncsRimeWhilePreservingDraftAndSelection() {
        InputPolicy normal = InputPolicy.classify(InputType.TYPE_CLASS_TEXT, 0);
        InputPolicy incognito = InputPolicy.classify(
                InputType.TYPE_CLASS_TEXT, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        InputPolicy latin = InputPolicy.classify(
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 0);
        InputPolicy.FieldKey field = new InputPolicy.FieldKey("com.example.browser", 7, "search_box");

        assertFalse(normal.noLearning());
        assertTrue(incognito.noLearning());
        assertFalse(incognito.directOnly());
        assertNotEquals(normal, incognito);

        DictationState state = new DictationState();
        state.snapshot("今天下午开会讨论", 2, 6);

        // Normal -> incognito restart on the same field while editing transcript draft:
        // do not cancel dictation, but clear composition so reset()/clearRime() syncs noLearning to Rime.
        boolean sameField = DictationState.isSameKnownField(field, field);
        boolean normalToIncognito = !incognito.equals(normal);
        assertFalse(DictationState.shouldCancelOnStartInput(true, incognito.directOnly(), sameField));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(
                true, incognito.directOnly(), sameField, false, true, normalToIncognito));

        // Draft text, selection, and editable review view state remain intact for continued editing.
        assertEquals("今天下午开会讨论", state.text());
        assertEquals(2, state.selectionStart());
        assertEquals(6, state.selectionEnd());
        ViewState review = DictationState.viewState(false, true);
        assertEquals(Visibility.VISIBLE, review.draftVisibility());
        assertTrue(review.draftEnabled());
        assertEquals(Visibility.VISIBLE, review.keysVisibility());

        // Incognito -> normal and Chinese -> Latin policy transitions also force Rime sync.
        assertTrue(DictationState.shouldClearCompositionOnStartInput(
                true, normal.directOnly(), sameField, false, true, !normal.equals(incognito)));
        assertTrue(DictationState.shouldClearCompositionOnStartInput(
                true, latin.directOnly(), sameField, false, true, !latin.equals(normal)));

        // Unchanged policy during draft editing keeps active composition intact.
        assertFalse(DictationState.shouldClearCompositionOnStartInput(
                true, incognito.directOnly(), sameField, false, true, !incognito.equals(incognito)));
    }

    @Test public void preservedDraftRestartRefreshesWhenSymbolPanelWasOpen() {
        InputPolicy normal = InputPolicy.classify(InputType.TYPE_CLASS_TEXT, 0);
        InputPolicy.FieldKey field = new InputPolicy.FieldKey("com.example.chat", 17, "message_box");

        DictationState state = new DictationState();
        state.snapshot("语音草稿待编辑", 2, 5);

        boolean sameField = DictationState.isSameKnownField(field, field);
        assertFalse(DictationState.shouldCancelOnStartInput(true, normal.directOnly(), sameField));
        assertFalse(DictationState.shouldClearCompositionOnStartInput(
                true, normal.directOnly(), sameField, false, true, false));

        // When the symbol panel was open before the same-field restart, onStartInput must refresh
        // view visibility after clearing showingPanel even if no suggestion is being cleared.
        assertTrue(DictationState.shouldRefreshOnPreservedStartInput(false, true));
        assertTrue(DictationState.shouldRefreshOnPreservedStartInput(true, true));

        // When the symbol panel was not open, refresh is only needed if a suggestion is cleared.
        assertFalse(DictationState.shouldRefreshOnPreservedStartInput(false, false));
        assertTrue(DictationState.shouldRefreshOnPreservedStartInput(true, false));

        // Preserved voice draft text, cursor selection, and review view state remain intact.
        assertEquals("语音草稿待编辑", state.text());
        assertEquals(2, state.selectionStart());
        assertEquals(5, state.selectionEnd());
        ViewState review = DictationState.viewState(false, true);
        assertEquals(Visibility.VISIBLE, review.draftVisibility());
        assertTrue(review.draftEnabled());
        assertEquals(Visibility.VISIBLE, review.keysVisibility());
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

    @Test public void errorPromptMapsEveryFailureReasonToDistinctPlainLanguageAction() {
        var messages = new java.util.HashSet<String>();
        for (Dictation.FailureReason reason : Dictation.FailureReason.values()) {
            DictationState.ErrorPrompt prompt = DictationState.errorPrompt(reason);
            assertEquals(reason, prompt.reason());
            assertNotNull(prompt.message());
            assertFalse(prompt.message().isBlank());
            assertFalse("Message must not expose internal folder names: " + prompt.message(),
                    prompt.message().toLowerCase().contains("voice"));
            assertFalse("Message must not expose paths: " + prompt.message(),
                    prompt.message().contains("/") || prompt.message().contains("\\"));
            assertTrue("Expected distinct message for " + reason, messages.add(prompt.message()));
            if (reason == Dictation.FailureReason.PERMISSION_DENIED) {
                assertEquals(DictationState.ErrorAction.GRANT_PERMISSION, prompt.primaryAction());
                assertEquals("去授权", prompt.primaryLabel());
            } else {
                assertEquals(DictationState.ErrorAction.RETRY, prompt.primaryAction());
                assertEquals("重试", prompt.primaryLabel());
            }
        }

        DictationState.ErrorPrompt nullFallback = DictationState.errorPrompt(null);
        assertEquals(Dictation.FailureReason.UNKNOWN, nullFallback.reason());
        assertEquals(DictationState.ErrorAction.RETRY, nullFallback.primaryAction());
        assertEquals("重试", nullFallback.primaryLabel());
    }

    @Test public void inlineErrorStateTransitionsKeepKeyboardUsableAndClearCleanly() {
        DictationState state = new DictationState();
        assertFalse(state.hasError());
        assertNull(state.error());

        state.setError(Dictation.FailureReason.MICROPHONE_UNAVAILABLE);
        assertTrue(state.hasError());
        assertEquals(Dictation.FailureReason.MICROPHONE_UNAVAILABLE, state.error());
        assertTrue(DictationState.isActive(false, false, true));

        // Inline error keeps draft hidden and keyboard visible so typing is never trapped.
        ViewState errorView = DictationState.viewState(false, false, true);
        assertEquals(Visibility.GONE, errorView.draftVisibility());
        assertFalse(errorView.draftEnabled());
        assertEquals(Visibility.VISIBLE, errorView.keysVisibility());

        // Null error normalizes to UNKNOWN.
        state.setError(null);
        assertTrue(state.hasError());
        assertEquals(Dictation.FailureReason.UNKNOWN, state.error());

        // clearError dismisses inline error directly.
        state.clearError();
        assertFalse(state.hasError());
        assertNull(state.error());

        // setText, snapshot, and clear all clear any lingering error.
        state.setError(Dictation.FailureReason.PERMISSION_DENIED);
        state.setText("正在加载离线模型…");
        assertFalse(state.hasError());

        state.setError(Dictation.FailureReason.AUDIO_READ_FAILED);
        state.snapshot("草稿", 0, 2);
        assertFalse(state.hasError());

        state.setError(Dictation.FailureReason.STORAGE_FAILED);
        state.clear();
        assertFalse(state.hasError());
        assertEquals("", state.text());
    }

    @Test public void uiModeOnlyConfigRestartPreservesCompositionWithoutWeakeningRealFieldSwitches() {
        // Only a synchronous uiMode-only configuration restart on a non-direct field with unchanged policy
        // is allowed to preserve normal Rime composition.
        assertTrue(DictationState.shouldPreserveOnUiModeConfigRestart(true, true, false, false));
        assertTrue(DictationState.shouldPreserveOnFinishInputView(true, false));

        // Any real field switch (restarting == false), non-uiMode restart, direct-only field, policy change,
        // or finishingInput == true must NOT bypass normal reset/cancellation.
        assertFalse(DictationState.shouldPreserveOnUiModeConfigRestart(false, true, false, false));
        assertFalse(DictationState.shouldPreserveOnUiModeConfigRestart(true, false, false, false));
        assertFalse(DictationState.shouldPreserveOnUiModeConfigRestart(true, true, true, false));
        assertFalse(DictationState.shouldPreserveOnUiModeConfigRestart(true, true, false, true));
        assertFalse(DictationState.shouldPreserveOnFinishInputView(false, false));
        assertFalse(DictationState.shouldPreserveOnFinishInputView(true, true));
    }

    @Test public void timerFormattingAndCountdownWarningTriggerAtEightySeconds() {
        assertEquals("00:00 / 01:30", DictationState.formatTimer(0L));
        assertEquals("00:05 / 01:30", DictationState.formatTimer(5_400L));
        assertEquals("01:19 / 01:30", DictationState.formatTimer(79_900L));
        assertFalse(DictationState.isCountdownWarning(79_900L));
        assertEquals("", DictationState.countdownWarningText(79_900L));
        assertEquals(11, DictationState.remainingSeconds(79_900L));

        assertTrue(DictationState.isCountdownWarning(80_000L));
        assertEquals(10, DictationState.remainingSeconds(80_000L));
        assertEquals("还剩 10 秒", DictationState.countdownWarningText(80_000L));
        assertEquals("01:20 / 01:30", DictationState.formatTimer(80_000L));
        assertEquals("还剩 10 秒 · 01:20 / 01:30",
                DictationState.recordingHeader(DictationState.RecordingPhase.LISTENING, 80_000L));

        assertTrue(DictationState.isCountdownWarning(89_000L));
        assertEquals(1, DictationState.remainingSeconds(89_000L));
        assertEquals("还剩 1 秒", DictationState.countdownWarningText(89_000L));

        // Clamps cleanly at or above 90 seconds.
        assertEquals("01:30 / 01:30", DictationState.formatTimer(90_000L));
        assertEquals("01:30 / 01:30", DictationState.formatTimer(95_000L));
        assertEquals(0, DictationState.remainingSeconds(95_000L));
    }

    @Test public void recordingPhaseTransitionsSupportFinalizingAndBlockDuplicateStops() {
        DictationState state = new DictationState();
        assertEquals(DictationState.RecordingPhase.IDLE, state.phase());
        assertFalse(state.isListening());
        assertFalse(state.isFinalizing());
        assertFalse(state.beginFinalizing());

        state.beginLoading();
        assertEquals(DictationState.RecordingPhase.LOADING, state.phase());
        assertEquals("正在加载离线模型…", state.text());
        assertEquals("离线听写 · 准备中", DictationState.recordingHeader(state.phase(), 0L));
        assertFalse("Cannot finalize while model is still loading", state.beginFinalizing());

        assertTrue(state.onListening());
        assertFalse("Repeated onListening is a no-op", state.onListening());
        assertTrue(state.isListening());

        // Progress updates elapsed time and clamps audio level without regressing phase.
        assertFalse(state.onProgress(0.75f, 5_100L));
        assertEquals(5_100L, state.elapsedMs());
        assertEquals(0.75f, state.audioLevel(), 0.0001f);
        assertTrue(state.consumeDisplayedSecondChanged());
        assertFalse(state.consumeDisplayedSecondChanged());

        // Entering finalizing clears live audio level and blocks repeat stop taps.
        assertTrue(state.beginFinalizing());
        assertTrue(state.isFinalizing());
        assertFalse(state.isListening());
        assertEquals(0f, state.audioLevel(), 0.0001f);
        assertEquals("正在识别…", DictationState.recordingStatusLabel(state.phase()));
        assertEquals("正在识别…", DictationState.recordingHeader(state.phase(), state.elapsedMs()));
        assertFalse("Duplicate finalize is ignored", state.beginFinalizing());

        // Late progress or listening callbacks during finalizing do not revert to LISTENING.
        assertFalse(state.onListening());
        assertFalse(state.onProgress(0.9f, 6_000L));
        assertTrue(state.isFinalizing());
        assertEquals(0f, state.audioLevel(), 0.0001f);

        state.endRecording();
        assertEquals(DictationState.RecordingPhase.IDLE, state.phase());
        assertEquals(0L, state.elapsedMs());
    }

    @Test public void stopReasonMapsReviewNoticesAndEmptyFailureReasons() {
        assertEquals("", DictationState.stopNotice(Dictation.StopReason.USER_FINISHED));
        assertEquals("", DictationState.stopNotice(null));
        assertTrue(DictationState.stopNotice(Dictation.StopReason.TIME_LIMIT_REACHED).contains("90"));
        assertTrue(DictationState.stopNotice(Dictation.StopReason.AUDIO_FOCUS_LOST).contains("打断"));

        assertEquals(Dictation.FailureReason.EMPTY_SPEECH,
                DictationState.emptyResultFailure(Dictation.StopReason.USER_FINISHED));
        assertEquals(Dictation.FailureReason.EMPTY_SPEECH,
                DictationState.emptyResultFailure(null));
        assertEquals(Dictation.FailureReason.AUDIO_INTERRUPTED,
                DictationState.emptyResultFailure(Dictation.StopReason.AUDIO_FOCUS_LOST));
        assertEquals(Dictation.FailureReason.TIME_LIMIT_EMPTY,
                DictationState.emptyResultFailure(Dictation.StopReason.TIME_LIMIT_REACHED));
    }
}
