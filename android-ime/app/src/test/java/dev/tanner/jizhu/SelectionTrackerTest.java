package dev.tanner.jizhu;

import org.junit.Test;

import static org.junit.Assert.*;

public class SelectionTrackerTest {
    @Test public void fastBackspaceThenRetypePreservesPreedit() {
        var tracker = new SelectionTracker();
        tracker.reset(5, 5);
        tracker.onKeyBackspace();
        // Delayed callback arrives after the user has already started typing new pinyin.
        assertTrue(tracker.onUpdateSelection(5, 5, 4, 4));
        // Subsequent commit from the synced cursor also matches.
        tracker.onCommit(2);
        assertTrue(tracker.onUpdateSelection(4, 4, 6, 6));
    }

    @Test public void longPressRepeatedBackspaceHandlesDelayedAndCoalescedCallbacks() {
        var delayed = new SelectionTracker();
        delayed.reset(10, 10);
        for (int i = 0; i < 4; i++) delayed.onKeyBackspace();
        assertTrue(delayed.onUpdateSelection(10, 10, 9, 9));
        assertTrue(delayed.onUpdateSelection(9, 9, 8, 8));
        assertTrue(delayed.onUpdateSelection(8, 8, 7, 7));
        assertTrue(delayed.onUpdateSelection(7, 7, 6, 6));
        assertFalse(delayed.onUpdateSelection(6, 6, 2, 2));

        var coalesced = new SelectionTracker();
        coalesced.reset(10, 10);
        for (int i = 0; i < 4; i++) coalesced.onKeyBackspace();
        assertTrue(coalesced.onUpdateSelection(10, 10, 6, 6));
        // A follow-up commit after coalesced backspaces still matches cleanly.
        coalesced.onCommit(1);
        assertTrue(coalesced.onUpdateSelection(6, 6, 7, 7));
    }

    @Test public void surrogatePairDeletionMatchesTwoUtf16Units() {
        var tracker = new SelectionTracker();
        tracker.reset(5, 5);
        tracker.onKeyBackspace();
        assertTrue(tracker.onUpdateSelection(5, 5, 3, 3));

        // Two consecutive emoji backspaces with separate callbacks.
        tracker.reset(10, 10);
        tracker.onKeyBackspace();
        tracker.onKeyBackspace();
        assertTrue(tracker.onUpdateSelection(10, 10, 8, 8));
        assertTrue(tracker.onUpdateSelection(8, 8, 6, 6));
        assertFalse(tracker.onUpdateSelection(6, 6, 4, 4));
    }

    @Test public void keyBackspaceHandlesMultiCodeUnitFlagAndZwjEmojis() {
        var tracker = new SelectionTracker();
        // Flag emoji (4 UTF-16 code units).
        tracker.reset(20, 20);
        tracker.onKeyBackspace();
        assertTrue(tracker.onUpdateSelection(20, 20, 16, 16));

        // ZWJ family emoji (11 UTF-16 code units).
        tracker.onKeyBackspace();
        assertTrue(tracker.onUpdateSelection(16, 16, 5, 5));

        // External jump exceeding a single KEYCODE_DEL grapheme cluster (> 16 units) is rejected.
        tracker.reset(30, 30);
        tracker.onKeyBackspace();
        assertFalse(tracker.onUpdateSelection(30, 30, 10, 10));
    }

    @Test public void noopBackspaceDoesNotPoisonSubsequentCommit() {
        var tracker = new SelectionTracker();
        tracker.reset(5, 5);
        // Backspace blocked by InputFilter or read-only editor (no cursor change).
        tracker.onKeyBackspace();
        // Next normal commit advances cursor from 5 to 7.
        tracker.onCommit(2);
        assertTrue(tracker.onUpdateSelection(5, 5, 7, 7));

        // Another blocked KEYCODE_DEL before a follow-up commit.
        tracker.onKeyBackspace();
        tracker.onCommit(1);
        assertTrue(tracker.onUpdateSelection(7, 7, 8, 8));
        assertFalse(tracker.onUpdateSelection(8, 8, 3, 3));
    }

    @Test public void enterKeyTracksNewlineAndSelectionReplacementAndNoop() {
        var tracker = new SelectionTracker();
        tracker.reset(5, 5);
        tracker.onEnter();
        assertTrue(tracker.onUpdateSelection(5, 5, 6, 6));
        // Subsequent pinyin commit matches from the updated cursor.
        tracker.onCommit(2);
        assertTrue(tracker.onUpdateSelection(6, 6, 8, 8));

        // Enter replacing a selection collapses to min(selStart, selEnd) + 1.
        tracker.reset(2, 7);
        assertTrue(tracker.hasSelection());
        tracker.onEnter();
        assertFalse(tracker.hasSelection());
        assertTrue(tracker.onUpdateSelection(2, 7, 3, 3));

        // Ignored Enter (e.g. single-line field) does not break the next commit.
        tracker.reset(4, 4);
        tracker.onEnter();
        tracker.onCommit(2);
        assertTrue(tracker.onUpdateSelection(4, 4, 6, 6));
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

    @Test public void unknownInitialCursorMatchesWithOldStartAndFailsClosedWithoutBaseline() {
        var withOldStart = new SelectionTracker();
        withOldStart.reset(-1, -1);
        withOldStart.onCommit(3);
        assertTrue(withOldStart.onUpdateSelection(5, 5, 8, 8));
        withOldStart.onKeyBackspace();
        assertTrue(withOldStart.onUpdateSelection(8, 8, 7, 7));

        // When both cursor and oldStart are unknown, fail closed and sync cursor = start.
        var withoutOldStart = new SelectionTracker();
        withoutOldStart.reset(-1, -1);
        withoutOldStart.onCommit(3);
        assertFalse(withoutOldStart.onUpdateSelection(-1, -1, 10, 10));
        // Once synced to 10, subsequent self-edits match and external taps are detected.
        withoutOldStart.onCommit(2);
        assertTrue(withoutOldStart.onUpdateSelection(-1, -1, 12, 12));
        assertFalse(withoutOldStart.onUpdateSelection(-1, -1, 2, 2));
    }

    @Test public void pendingQueueExpiresStaleEditsAndCapsQueueSize() {
        long[] now = {0L};
        var tracker = new SelectionTracker(() -> now[0]);
        tracker.reset(10, 10);
        tracker.onKeyBackspace();
        now[0] += SelectionTracker.PENDING_TTL_MS + 1;
        // Expired backspace must not mask an external cursor move.
        assertFalse(tracker.onUpdateSelection(10, 10, 9, 9));

        // Overflowing pending edits in a silent editor drops oldest entries instead of growing unboundedly.
        tracker.reset(300, 300);
        for (int i = 0; i < SelectionTracker.MAX_PENDING + 10; i++) {
            tracker.onKeyBackspace();
        }
        // Only MAX_PENDING (16) KEYCODE_DEL backspaces remain (max -256 units), so -260 is rejected.
        assertFalse(tracker.onUpdateSelection(300, 300, 40, 40));
    }

    @Test public void backspaceAtIndexZeroDoesNotRecordPendingDeletion() {
        var tracker = new SelectionTracker();
        tracker.reset(0, 0);
        tracker.onKeyBackspace();
        // An external tap later must not be misclassified as a self-edit.
        assertFalse(tracker.onUpdateSelection(0, 0, 0, 0));

        // Backspace beyond index 0 after deleting the last character.
        tracker.reset(1, 1);
        tracker.onKeyBackspace();
        tracker.onKeyBackspace();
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

    @Test public void previousGraphemeStartHandlesAsciiSurrogatesCombiningFlagsAndZwj() {
        assertEquals(2, SelectionTracker.previousGraphemeStart("abc", 3));
        assertEquals(0, SelectionTracker.previousGraphemeStart("abc", 1));
        assertEquals(1, SelectionTracker.previousGraphemeStart("你好", 2));

        // Surrogate pair emoji (😀 = 2 UTF-16 code units).
        String surrogate = "a\uD83D\uDE00";
        assertEquals(1, SelectionTracker.previousGraphemeStart(surrogate, surrogate.length()));

        // Base letter + combining acute accent (e + U+0301 = 2 UTF-16 code units).
        String combining = "ae\u0301";
        assertEquals(1, SelectionTracker.previousGraphemeStart(combining, combining.length()));

        // Regional indicator flag emoji (🇨🇳 = 4 UTF-16 code units).
        String flag = "a\uD83C\uDDE8\uD83C\uDDF3";
        assertEquals(1, SelectionTracker.previousGraphemeStart(flag, flag.length()));

        // ZWJ family emoji (👨‍👩‍👧‍👦 = 11 UTF-16 code units).
        String zwj = "a\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66";
        assertEquals(1, SelectionTracker.previousGraphemeStart(zwj, zwj.length()));

        // Mid-string deletion right after a ZWJ emoji.
        String mid = zwj + "b";
        assertEquals(1, SelectionTracker.previousGraphemeStart(mid, zwj.length()));

        // Boundary and out-of-range offsets fall back safely without throwing.
        assertEquals(0, SelectionTracker.previousGraphemeStart(null, 1));
        assertEquals(0, SelectionTracker.previousGraphemeStart("", 0));
        assertEquals(0, SelectionTracker.previousGraphemeStart("abc", 0));
        assertEquals(0, SelectionTracker.previousGraphemeStart("abc", -2));
        assertEquals(1, SelectionTracker.previousGraphemeStart(surrogate, 99));
    }

    @Test public void nextGraphemeEndHandlesAsciiCjkSurrogatesCombiningFlagsAndZwj() {
        assertEquals(1, SelectionTracker.nextGraphemeEnd("abc", 0));
        assertEquals(2, SelectionTracker.nextGraphemeEnd("abc", 1));
        assertEquals(3, SelectionTracker.nextGraphemeEnd("abc", 2));
        assertEquals(1, SelectionTracker.nextGraphemeEnd("你好", 0));
        assertEquals(2, SelectionTracker.nextGraphemeEnd("你好", 1));

        // Surrogate pair emoji (😀 = 2 UTF-16 code units).
        String surrogate = "a\uD83D\uDE00b";
        assertEquals(3, SelectionTracker.nextGraphemeEnd(surrogate, 1));
        assertEquals(3, SelectionTracker.nextGraphemeEnd(surrogate, 2));
        assertEquals(4, SelectionTracker.nextGraphemeEnd(surrogate, 3));

        // Base letter + combining acute accent (e + U+0301 = 2 UTF-16 code units).
        String combining = "ae\u0301b";
        assertEquals(3, SelectionTracker.nextGraphemeEnd(combining, 1));

        // Regional indicator flag emoji (🇨🇳 = 4 UTF-16 code units).
        String flag = "a\uD83C\uDDE8\uD83C\uDDF3b";
        assertEquals(5, SelectionTracker.nextGraphemeEnd(flag, 1));

        // ZWJ family emoji (👨‍👩‍👧‍👦 = 11 UTF-16 code units).
        String zwj = "a\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66b";
        assertEquals(12, SelectionTracker.nextGraphemeEnd(zwj, 1));
        assertEquals(13, SelectionTracker.nextGraphemeEnd(zwj, 12));

        // Boundary and out-of-range offsets fall back safely without throwing.
        assertEquals(0, SelectionTracker.nextGraphemeEnd(null, 0));
        assertEquals(0, SelectionTracker.nextGraphemeEnd("", 0));
        assertEquals(3, SelectionTracker.nextGraphemeEnd("abc", 3));
        assertEquals(3, SelectionTracker.nextGraphemeEnd("abc", 99));
        assertEquals(1, SelectionTracker.nextGraphemeEnd("abc", -2));
    }

    @Test public void endsWithDigitChecksTrailingCharacterSafely() {
        assertTrue(SelectionTracker.endsWithDigit("1"));
        assertTrue(SelectionTracker.endsWithDigit("12"));
        assertTrue(SelectionTracker.endsWithDigit("中0"));
        assertFalse(SelectionTracker.endsWithDigit("1a"));
        assertFalse(SelectionTracker.endsWithDigit("中"));
        assertFalse(SelectionTracker.endsWithDigit("1\uD83D\uDE00"));
        assertFalse(SelectionTracker.endsWithDigit(""));
        assertFalse(SelectionTracker.endsWithDigit(null));
    }

    @Test public void hasDigitBeforeLastGraphemeHandlesDigitsNonDigitsAndMultiUnitGraphemes() {
        // Deleting the second digit leaves a preceding digit.
        assertTrue(SelectionTracker.hasDigitBeforeLastGrapheme("12"));

        // Deleting the only digit or a digit preceded by non-digit clears decimal state.
        assertFalse(SelectionTracker.hasDigitBeforeLastGrapheme("1"));
        assertFalse(SelectionTracker.hasDigitBeforeLastGrapheme("中1"));

        // Deleting a multi-code-unit emoji or combining cluster after a digit keeps decimal state.
        assertTrue(SelectionTracker.hasDigitBeforeLastGrapheme("1\uD83D\uDE00"));
        assertTrue(SelectionTracker.hasDigitBeforeLastGrapheme(
                "1\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"));
        assertTrue(SelectionTracker.hasDigitBeforeLastGrapheme("1e\u0301"));

        // Single-grapheme combining cluster, empty, or null cursor text falls back to false.
        assertFalse(SelectionTracker.hasDigitBeforeLastGrapheme("1\u0301"));
        assertFalse(SelectionTracker.hasDigitBeforeLastGrapheme("\uD83D\uDE00"));
        assertFalse(SelectionTracker.hasDigitBeforeLastGrapheme(""));
        assertFalse(SelectionTracker.hasDigitBeforeLastGrapheme(null));
    }

    @Test public void decimalPeriodStateRestoresAndClearsOnIdleBackspaceAndSelectionSync() {
        // 1， -> 1: second commit clears afterDigit, soft backspace restores it to true.
        var state = new SelectionTracker.DecimalPeriodState();
        assertTrue(state.onCommit(true, "1", false));
        assertTrue(state.isAfterDigit());
        assertTrue(state.onCommit(true, "，", false));
        assertFalse(state.isAfterDigit());
        assertTrue(state.onIdleBackspace(true, () -> "1，"));
        assertTrue(state.isAfterDigit());
        assertFalse(state.onOwnSelectionUpdate(true, () -> "1", false));
        assertTrue(state.isAfterDigit());

        // 12 -> 1: remains true across backspace and own selection callback.
        assertFalse(state.onCommit(true, "2", false));
        assertTrue(state.isAfterDigit());
        assertFalse(state.onIdleBackspace(true, () -> "12"));
        assertTrue(state.isAfterDigit());
        assertFalse(state.onOwnSelectionUpdate(true, () -> "1", false));
        assertTrue(state.isAfterDigit());

        // 1 -> empty: clears afterDigit to false.
        assertTrue(state.onIdleBackspace(true, () -> "1"));
        assertFalse(state.isAfterDigit());
        assertFalse(state.onOwnSelectionUpdate(true, () -> "", false));
        assertFalse(state.isAfterDigit());

        // Rapid multi-backspace (1，。 -> 1， -> 1) reconciles on the final own selection update.
        assertTrue(state.onCommit(true, "1", false));
        assertTrue(state.onCommit(true, "，", false));
        assertFalse(state.onCommit(true, "。", false));
        assertFalse(state.onIdleBackspace(true, () -> "1，。"));
        assertFalse(state.onIdleBackspace(true, () -> "1，。"));
        assertFalse(state.isAfterDigit());
        assertFalse(state.onOwnSelectionUpdate(true, () -> "，", true));
        assertFalse(state.isAfterDigit());
        assertTrue(state.onOwnSelectionUpdate(true, () -> "1", false));
        assertTrue(state.isAfterDigit());

        // Normal commit clears pending backspace sync so subsequent selection updates do not read context.
        int[] reads = {0};
        assertTrue(state.onCommit(true, "好", false));
        assertFalse(state.isAfterDigit());
        assertFalse(state.onOwnSelectionUpdate(true, () -> {
            reads[0]++;
            return "1";
        }, false));
        assertEquals(0, reads[0]);

        // Selection-replacing empty commit (deleting selected "，" after "1") syncs on own selection update.
        assertFalse(state.onCommit(true, "", true));
        assertTrue(state.onOwnSelectionUpdate(true, () -> "1", false));
        assertTrue(state.isAfterDigit());

        // Enter clears afterDigit and pending backspace sync.
        assertTrue(state.onEnter());
        assertFalse(state.isAfterDigit());
    }

    @Test public void decimalPeriodStateHandlesUnavailableReadsAndSkipsContextReadWhenDisallowed() {
        // Reading unavailable (null) fails closed from true -> false and stays false from false.
        var unavailable = new SelectionTracker.DecimalPeriodState();
        assertTrue(unavailable.onCommit(true, "1", false));
        assertTrue(unavailable.onIdleBackspace(true, () -> null));
        assertFalse(unavailable.isAfterDigit());
        assertFalse(unavailable.onOwnSelectionUpdate(true, () -> null, false));
        assertFalse(unavailable.isAfterDigit());

        assertFalse(unavailable.onCommit(true, "，", false));
        assertFalse(unavailable.onIdleBackspace(true, () -> null));
        assertFalse(unavailable.isAfterDigit());
        assertFalse(unavailable.onOwnSelectionUpdate(true, () -> null, false));
        assertFalse(unavailable.isAfterDigit());

        // Direct-input or sensitive (noLearning) fields never invoke the context reader.
        int[] reads = {0};
        var sensitive = new SelectionTracker.DecimalPeriodState();
        assertTrue(sensitive.onCommit(true, "1", false));
        assertTrue(sensitive.onIdleBackspace(false, () -> {
            reads[0]++;
            return "12";
        }));
        assertFalse(sensitive.isAfterDigit());
        assertFalse(sensitive.onOwnSelectionUpdate(false, () -> {
            reads[0]++;
            return "1";
        }, false));
        assertFalse(sensitive.onIdleBackspace(false, () -> {
            reads[0]++;
            return "1，";
        }));
        assertFalse(sensitive.isAfterDigit());
        assertEquals(0, reads[0]);
    }

    @Test public void keyBackspaceOnSelectionClearsSelectionAndTracksCollapsedCursor() {
        // Non-zero selection [1, 4]: clears hasSelection and matches collapsed cursor 1.
        var tracker = new SelectionTracker();
        tracker.reset(1, 4);
        assertTrue(tracker.hasSelection());
        tracker.onKeyBackspace();
        assertFalse(tracker.hasSelection());
        assertTrue(tracker.hasPending());
        assertTrue(tracker.onUpdateSelection(1, 4, 1, 1));
        assertFalse(tracker.hasPending());

        // Reverse selection [4, 1] collapses to min(4, 1) == 1.
        tracker.reset(4, 1);
        assertTrue(tracker.hasSelection());
        tracker.onKeyBackspace();
        assertFalse(tracker.hasSelection());
        assertTrue(tracker.onUpdateSelection(4, 1, 1, 1));

        // Selection starting at index 0 ([0, 5]) still records pending Op(0, 0).
        tracker.reset(0, 5);
        assertTrue(tracker.hasSelection());
        tracker.onKeyBackspace();
        assertFalse(tracker.hasSelection());
        assertTrue(tracker.hasPending());
        assertTrue(tracker.onUpdateSelection(0, 5, 0, 0));
        assertFalse(tracker.onUpdateSelection(0, 0, 2, 2));

        // External jump elsewhere while selection-delete Op(0, 0) is pending still fails closed.
        tracker.reset(1, 4);
        tracker.onKeyBackspace();
        assertFalse(tracker.onUpdateSelection(1, 4, 3, 3));
        assertFalse(tracker.hasPending());

        // Read-only editor ignoring KEYCODE_DEL restores hasSelection on non-collapsed callback.
        tracker.reset(1, 4);
        tracker.onKeyBackspace();
        assertFalse(tracker.onUpdateSelection(1, 4, 1, 4));
        assertTrue(tracker.hasSelection());
        assertFalse(tracker.hasPending());
    }

    @Test public void keyBackspaceOnSelectionHandlesChainedBackspacesAndFastRetype() {
        // Chained backspaces on selection [3, 7] with separate callbacks.
        var separate = new SelectionTracker();
        separate.reset(3, 7);
        separate.onKeyBackspace();
        separate.onKeyBackspace();
        assertTrue(separate.onUpdateSelection(3, 7, 3, 3));
        assertTrue(separate.onUpdateSelection(3, 3, 2, 2));
        assertFalse(separate.onUpdateSelection(2, 2, 0, 0));

        // Chained backspaces on selection [3, 7] with coalesced callback.
        var coalesced = new SelectionTracker();
        coalesced.reset(3, 7);
        coalesced.onKeyBackspace();
        coalesced.onKeyBackspace();
        assertTrue(coalesced.onUpdateSelection(3, 7, 2, 2));
        coalesced.onCommit(2);
        assertTrue(coalesced.onUpdateSelection(2, 2, 4, 4));

        // Chained backspaces on index-0 selection [0, 5]: second backspace no-ops at 0.
        var atZero = new SelectionTracker();
        atZero.reset(0, 5);
        atZero.onKeyBackspace();
        atZero.onKeyBackspace();
        assertTrue(atZero.onUpdateSelection(0, 5, 0, 0));
        assertFalse(atZero.hasPending());
        assertFalse(atZero.onUpdateSelection(0, 0, 1, 1));

        // Fast retype: commit right after hardware backspace on selection before callback arrives.
        var retype = new SelectionTracker();
        retype.reset(1, 4);
        retype.onKeyBackspace();
        retype.onCommit(2);
        assertTrue(retype.onUpdateSelection(1, 4, 1, 1));
        assertTrue(retype.onUpdateSelection(1, 1, 3, 3));
    }

    @Test public void decimalPeriodStateOnIdleBackspaceReplacingSelectionChecksEndsWithDigit() {
        var state = new SelectionTracker.DecimalPeriodState();
        // Text before selection is "1" (deleting selected "abc" leaves cursor right after "1").
        assertTrue(state.onIdleBackspace(true, () -> "1", true));
        assertTrue(state.isAfterDigit());
        assertFalse(state.onOwnSelectionUpdate(true, () -> "1", false));
        assertTrue(state.isAfterDigit());

        // Text before selection ends with non-digit ("1，"): clears afterDigit.
        assertTrue(state.onIdleBackspace(true, () -> "1，", true));
        assertFalse(state.isAfterDigit());
        assertFalse(state.onOwnSelectionUpdate(true, () -> "，", false));
        assertFalse(state.isAfterDigit());

        // Empty or null text before selection (e.g. selection starting at index 0) stays false.
        assertFalse(state.onIdleBackspace(true, () -> "", true));
        assertFalse(state.isAfterDigit());
        assertFalse(state.onIdleBackspace(true, () -> null, true));
        assertFalse(state.isAfterDigit());

        // Restricted/sensitive field never invokes textBeforeCursor even when replacing a selection.
        int[] reads = {0};
        assertTrue(state.onCommit(true, "1", false));
        assertTrue(state.onIdleBackspace(false, () -> {
            reads[0]++;
            return "1";
        }, true));
        assertFalse(state.isAfterDigit());
        assertFalse(state.onOwnSelectionUpdate(false, () -> {
            reads[0]++;
            return "1";
        }, false));
        assertEquals(0, reads[0]);
    }

    @Test public void hasDigitBeforeCursorHandlesAsciiUnicodeRangesAndBoundaries() {
        // Collapsed cursor immediately after ASCII or Unicode digits.
        assertTrue(SelectionTracker.hasDigitBeforeCursor("价格3", 3, 3));
        assertTrue(SelectionTracker.hasDigitBeforeCursor("价格3元", 3, 3));
        assertTrue(SelectionTracker.hasDigitBeforeCursor("价格３元", 3, 3));
        assertTrue(SelectionTracker.hasDigitBeforeCursor("数字\u0663", 3, 3));
        // Supplementary Unicode mathematical bold digit one (U+1D7CF = 2 UTF-16 units).
        String supplementaryDigit = "a\uD835\uDFCFb";
        assertTrue(SelectionTracker.hasDigitBeforeCursor(supplementaryDigit, 3, 3));

        // Collapsed cursor after non-digit or at start of text.
        assertFalse(SelectionTracker.hasDigitBeforeCursor("价格3元", 0, 0));
        assertFalse(SelectionTracker.hasDigitBeforeCursor("价格3元", 2, 2));
        assertFalse(SelectionTracker.hasDigitBeforeCursor("价格3元", 4, 4));
        assertFalse(SelectionTracker.hasDigitBeforeCursor("3\uD83D\uDE00", 3, 3));
        assertTrue(SelectionTracker.hasDigitBeforeCursor("3\uD83D\uDE00", 1, 1));
        assertFalse(SelectionTracker.hasDigitBeforeCursor("3\u0301", 2, 2));

        // Non-collapsed selection range always returns false even if adjacent to a digit.
        assertFalse(SelectionTracker.hasDigitBeforeCursor("价格3元", 2, 3));
        assertFalse(SelectionTracker.hasDigitBeforeCursor("价格3元", 3, 4));
        assertFalse(SelectionTracker.hasDigitBeforeCursor("价格3元", 3, 2));

        // Null, empty, negative, and clamped out-of-range offsets.
        assertFalse(SelectionTracker.hasDigitBeforeCursor(null, 1, 1));
        assertFalse(SelectionTracker.hasDigitBeforeCursor("", 0, 0));
        assertFalse(SelectionTracker.hasDigitBeforeCursor("3", -1, -1));
        assertTrue(SelectionTracker.hasDigitBeforeCursor("价格3", 99, 99));
    }

    @Test public void decimalPeriodStateSyncCursorTracksDraftEditsTapsTogglesAndMode() {
        var state = new SelectionTracker.DecimalPeriodState();

        // Typing '3' into draft "价格" -> "价格3" activates decimal mode.
        assertTrue(state.syncCursor(true, "价格3", 3, 3));
        assertTrue(state.isAfterDigit());

        // Deleting '3' -> "价格" clears decimal mode.
        assertTrue(state.syncCursor(true, "价格", 2, 2));
        assertFalse(state.isAfterDigit());

        // Typing "3元" then deleting "元" restores decimal mode.
        assertFalse(state.syncCursor(true, "3元", 2, 2));
        assertTrue(state.syncCursor(true, "3", 1, 1));
        assertTrue(state.isAfterDigit());

        // Host digit leak cleared when opening a Chinese transcript "你好".
        assertFalse(state.onCommit(true, "5", false));
        assertTrue(state.isAfterDigit());
        assertTrue(state.syncCursor(true, "你好", 2, 2));
        assertFalse(state.isAfterDigit());

        // Tapping between characters in "价格3元" updates decimal mode per cursor position.
        assertTrue(state.syncCursor(true, "价格3元", 3, 3));
        assertTrue(state.isAfterDigit());
        assertTrue(state.syncCursor(true, "价格3元", 4, 4));
        assertFalse(state.isAfterDigit());
        assertTrue(state.syncCursor(true, "价格3元", 3, 3));
        assertTrue(state.isAfterDigit());
        assertTrue(state.syncCursor(true, "价格3元", 2, 2));
        assertFalse(state.isAfterDigit());

        // Selecting a range clears decimal mode.
        assertTrue(state.syncCursor(true, "价格3元", 3, 3));
        assertTrue(state.syncCursor(true, "价格3元", 3, 4));
        assertFalse(state.isAfterDigit());

        // Toggling between rewrite suggestion and original text updates decimal mode.
        assertTrue(state.syncCursor(true, "版本2", 3, 3));
        assertTrue(state.isAfterDigit());
        assertTrue(state.syncCursor(true, "版本二", 3, 3));
        assertFalse(state.isAfterDigit());

        // Non-Chinese mode always clears decimal mode even after a digit.
        assertTrue(state.syncCursor(true, "版本2", 3, 3));
        assertTrue(state.syncCursor(false, "版本2", 3, 3));
        assertFalse(state.isAfterDigit());

        // syncCursor clears pendingBackspaceSync so later own selection callbacks do not read host context.
        int[] reads = {0};
        assertFalse(state.onCommit(true, "", true));
        assertFalse(state.syncCursor(true, "你好", 2, 2));
        assertFalse(state.onOwnSelectionUpdate(true, () -> {
            reads[0]++;
            return "1";
        }, false));
        assertEquals(0, reads[0]);
        assertFalse(state.isAfterDigit());
    }

    @Test public void decimalPeriodStateSyncBeforeCursorHandlesIdleCursorMovesFocusLanguageAndGuards() {
        var state = new SelectionTracker.DecimalPeriodState();

        // External cursor move into "第3|次": reset() then syncBeforeCursor reads "3" -> afterDigit = true.
        state.reset();
        assertTrue(state.syncBeforeCursor(true, false, () -> "3"));
        assertTrue(state.isAfterDigit());

        // External cursor move to "第3次|": reads "次" -> afterDigit = false.
        assertTrue(state.syncBeforeCursor(true, false, () -> "次"));
        assertFalse(state.isAfterDigit());

        // Field focus (onStartInput) at "123|": reset() then syncBeforeCursor reads "3" -> afterDigit = true.
        state.reset();
        assertTrue(state.syncBeforeCursor(true, false, () -> "3"));
        assertTrue(state.isAfterDigit());

        // Language switch EN -> ZH at "3|": reset() then syncBeforeCursor reads "3" -> afterDigit = true.
        state.reset();
        assertTrue(state.syncBeforeCursor(true, false, () -> "3"));
        assertTrue(state.isAfterDigit());

        // Language switch ZH -> EN (allowContextRead == false): reset() then zero reads and stays false.
        int[] reads = {0};
        state.reset();
        assertFalse(state.syncBeforeCursor(false, false, () -> {
            reads[0]++;
            return "3";
        }));
        assertFalse(state.isAfterDigit());
        assertEquals(0, reads[0]);

        // Active non-collapsed selection skips context read and returns false.
        state.reset();
        assertFalse(state.syncBeforeCursor(true, true, () -> {
            reads[0]++;
            return "3";
        }));
        assertFalse(state.isAfterDigit());
        assertEquals(0, reads[0]);

        // Null text, empty text, or null supplier fail closed to false.
        assertTrue(state.syncBeforeCursor(true, false, () -> "9"));
        assertTrue(state.isAfterDigit());
        assertTrue(state.syncBeforeCursor(true, false, () -> null));
        assertFalse(state.isAfterDigit());
        assertFalse(state.syncBeforeCursor(true, false, () -> ""));
        assertFalse(state.isAfterDigit());
        assertFalse(state.syncBeforeCursor(true, false, null));
        assertFalse(state.isAfterDigit());

        // Disallowed context read clears pendingBackspaceSync so subsequent own selection callbacks do not read.
        assertFalse(state.onCommit(true, "", true));
        assertFalse(state.syncBeforeCursor(false, false, () -> {
            reads[0]++;
            return "3";
        }));
        assertFalse(state.onOwnSelectionUpdate(true, () -> {
            reads[0]++;
            return "3";
        }, false));
        assertEquals(0, reads[0]);
    }
}
