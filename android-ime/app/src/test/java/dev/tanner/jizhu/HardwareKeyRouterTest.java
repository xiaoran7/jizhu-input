package dev.tanner.jizhu;

import android.content.res.Configuration;
import android.text.InputType;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.inputmethod.InputMethod;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static dev.tanner.jizhu.HardwareKeyRouter.Action;
import static dev.tanner.jizhu.HardwareKeyRouter.ActionType;
import static dev.tanner.jizhu.HardwareKeyRouter.Context;
import static org.junit.Assert.*;

public class HardwareKeyRouterTest {
    private static final InputPolicy CHINESE_POLICY = InputPolicy.classify(InputType.TYPE_CLASS_TEXT, 0);
    private static final InputPolicy DIRECT_POLICY = InputPolicy.classify(
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 0);

    private static Context chineseIdle() {
        return chineseIdle(false);
    }

    private static Context chineseIdle(boolean showingPanel) {
        return chineseIdle(showingPanel, false);
    }

    private static Context chineseIdle(boolean showingPanel, boolean hasVoiceError) {
        return new Context(CHINESE_POLICY, true, false, false, false, 0, true, false, false, false, false, showingPanel, true, hasVoiceError);
    }

    private static Context chineseComposing(int candidateCount) {
        return chineseComposing(candidateCount, false);
    }

    private static Context chineseComposing(int candidateCount, boolean showingPanel) {
        return chineseComposing(candidateCount, showingPanel, true);
    }

    private static Context chineseComposing(int candidateCount, boolean showingPanel, boolean engineReady) {
        return chineseComposing(candidateCount, showingPanel, engineReady, false);
    }

    private static Context chineseComposing(int candidateCount, boolean showingPanel, boolean engineReady, boolean hasVoiceError) {
        return new Context(CHINESE_POLICY, true, false, true, false, candidateCount, engineReady, false, false, false, false, showingPanel, engineReady, hasVoiceError);
    }

    private static Context englishIdle() {
        return englishIdle(false);
    }

    private static Context englishIdle(boolean showingPanel) {
        return englishIdle(showingPanel, false);
    }

    private static Context englishIdle(boolean showingPanel, boolean hasVoiceError) {
        return new Context(CHINESE_POLICY, false, false, false, false, 0, false, false, false, false, false, showingPanel, true, hasVoiceError);
    }

    private static Context dictationDraft(boolean chinese) {
        return dictationDraft(chinese, false);
    }

    private static Context dictationDraft(boolean chinese, boolean showingPanel) {
        return dictationDraft(chinese, showingPanel, false);
    }

    private static Context dictationDraft(boolean chinese, boolean showingPanel, boolean hasVoiceError) {
        return new Context(CHINESE_POLICY, chinese, false, false, false, 0, chinese, false, false, true, false, showingPanel, true, hasVoiceError);
    }

    private static Context dictationRecording(boolean listening) {
        return dictationRecording(listening, false);
    }

    private static Context dictationRecording(boolean listening, boolean showingPanel) {
        return dictationRecording(listening, showingPanel, false);
    }

    private static Context dictationRecording(boolean listening, boolean showingPanel, boolean hasVoiceError) {
        return new Context(CHINESE_POLICY, true, false, false, false, 0, true, false, true, false, listening, showingPanel, true, hasVoiceError);
    }

    @Test public void chineseCompositionRoutesLettersCandidatesPagingCaretAndCommits() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        Context idle = chineseIdle();

        // Typing 'n' starts composition and consumes matching key-up.
        Action letter = router.onKeyDown(idle, KeyEvent.KEYCODE_N, 'n', 0, 0);
        assertEquals(ActionType.STEP, letter.type());
        assertEquals('n', letter.key());
        assertEquals(-1, letter.index());
        assertEquals(ActionType.CONSUME, router.onKeyUp(idle, KeyEvent.KEYCODE_N, 0).type());
        assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(idle, KeyEvent.KEYCODE_N, 0).type());

        // Apostrophe feeds Rime during active composition.
        Context composing = chineseComposing(5);
        Action apostrophe = router.onKeyDown(composing, KeyEvent.KEYCODE_APOSTROPHE, '\'', 0, 0);
        assertEquals(ActionType.STEP, apostrophe.type());
        assertEquals('\'', apostrophe.key());

        // Uppercase letter feeds Rime for mixed acronyms.
        Action upper = router.onKeyDown(composing, KeyEvent.KEYCODE_A, 'A', KeyEvent.META_SHIFT_ON, 0);
        assertEquals(ActionType.STEP, upper.type());
        assertEquals('A', upper.key());

        // Digits 1-5 select visible candidates 0-4; 6-9 are consumed without leaking.
        Action pick1 = router.onKeyDown(composing, KeyEvent.KEYCODE_1, '1', 0, 0);
        assertEquals(ActionType.STEP, pick1.type());
        assertEquals(0, pick1.key());
        assertEquals(0, pick1.index());

        Action pick5 = router.onKeyDown(composing, KeyEvent.KEYCODE_5, '5', 0, 0);
        assertEquals(ActionType.STEP, pick5.type());
        assertEquals(0, pick5.key());
        assertEquals(4, pick5.index());

        Action outOfRange = router.onKeyDown(composing, KeyEvent.KEYCODE_9, '9', 0, 0);
        assertEquals(ActionType.CONSUME, outOfRange.type());

        // Space, Enter, Backspace, Escape.
        assertEquals(ActionType.PRESS_SPACE, router.onKeyDown(composing, KeyEvent.KEYCODE_SPACE, ' ', 0, 0).type());
        assertEquals(ActionType.FLUSH_RAW, router.onKeyDown(composing, KeyEvent.KEYCODE_ENTER, '\n', 0, 0).type());
        assertEquals(ActionType.FLUSH_RAW, router.onKeyDown(composing, KeyEvent.KEYCODE_NUMPAD_ENTER, '\n', 0, 0).type());

        Action backspace = router.onKeyDown(composing, KeyEvent.KEYCODE_DEL, 0, 0, 0);
        assertEquals(ActionType.STEP, backspace.type());
        assertEquals(Rime.BACKSPACE, backspace.key());

        assertEquals(ActionType.RESET, router.onKeyDown(composing, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());

        // Caret movement with Left and Right.
        Action left = router.onKeyDown(composing, KeyEvent.KEYCODE_DPAD_LEFT, 0, 0, 0);
        assertEquals(ActionType.STEP, left.type());
        assertEquals(Rime.LEFT, left.key());

        Action right = router.onKeyDown(composing, KeyEvent.KEYCODE_DPAD_RIGHT, 0, 0, 0);
        assertEquals(ActionType.STEP, right.type());
        assertEquals(Rime.RIGHT, right.key());

        // Candidate paging with PageUp, PageDown, '-', and '='.
        assertEquals(Rime.PREVIOUS, router.onKeyDown(composing, KeyEvent.KEYCODE_PAGE_UP, 0, 0, 0).key());
        assertEquals(Rime.NEXT, router.onKeyDown(composing, KeyEvent.KEYCODE_PAGE_DOWN, 0, 0, 0).key());
        assertEquals(Rime.PREVIOUS, router.onKeyDown(composing, KeyEvent.KEYCODE_MINUS, '-', 0, 0).key());
        assertEquals(Rime.NEXT, router.onKeyDown(composing, KeyEvent.KEYCODE_EQUALS, '=', 0, 0).key());
    }

    @Test public void rawComposingWithoutEngineConsumesNavigationAndRoutesMinusEqualsAsPunctuation() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        Context rawComposing = chineseComposing(0, false, false);

        int[] navAndPageKeys = {
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_PAGE_UP,
                KeyEvent.KEYCODE_PAGE_DOWN
        };
        for (int keyCode : navAndPageKeys) {
            Action down = router.onKeyDown(rawComposing, keyCode, 0, 0, 0);
            assertEquals(ActionType.CONSUME, down.type());
            assertEquals(0, down.key());
            assertEquals(ActionType.CONSUME, router.onKeyUp(rawComposing, keyCode, 0).type());
            assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(rawComposing, keyCode, 0).type());
        }

        // Unshifted '-' and '=' bypass candidate paging and emit punctuation in raw fallback.
        Action minus = router.onKeyDown(rawComposing, KeyEvent.KEYCODE_MINUS, '-', 0, 0);
        assertEquals(ActionType.PUNCTUATION, minus.type());
        assertEquals("-", minus.text());
        assertEquals(ActionType.CONSUME, router.onKeyUp(rawComposing, KeyEvent.KEYCODE_MINUS, 0).type());

        Action equals = router.onKeyDown(rawComposing, KeyEvent.KEYCODE_EQUALS, '=', 0, 0);
        assertEquals(ActionType.PUNCTUATION, equals.type());
        assertEquals("=", equals.text());
        assertEquals(ActionType.CONSUME, router.onKeyUp(rawComposing, KeyEvent.KEYCODE_EQUALS, 0).type());

        // Letters, apostrophe, Backspace, Space, Enter, and Escape still work during raw fallback.
        Action letter = router.onKeyDown(rawComposing, KeyEvent.KEYCODE_A, 'a', 0, 0);
        assertEquals(ActionType.STEP, letter.type());
        assertEquals('a', letter.key());
        Action apostrophe = router.onKeyDown(rawComposing, KeyEvent.KEYCODE_APOSTROPHE, '\'', 0, 0);
        assertEquals(ActionType.STEP, apostrophe.type());
        assertEquals('\'', apostrophe.key());
        Action del = router.onKeyDown(rawComposing, KeyEvent.KEYCODE_DEL, 0, 0, 0);
        assertEquals(ActionType.STEP, del.type());
        assertEquals(Rime.BACKSPACE, del.key());
        assertEquals(ActionType.PRESS_SPACE, router.onKeyDown(rawComposing, KeyEvent.KEYCODE_SPACE, ' ', 0, 0).type());
        assertEquals(ActionType.FLUSH_RAW, router.onKeyDown(rawComposing, KeyEvent.KEYCODE_ENTER, '\n', 0, 0).type());
        assertEquals(ActionType.RESET, router.onKeyDown(rawComposing, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());
    }

    @Test public void fullWidthChinesePunctuationAndDecimalPointWork() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        Context idle = chineseIdle();

        assertEquals("，", router.onKeyDown(idle, KeyEvent.KEYCODE_COMMA, ',', 0, 0).text());
        assertEquals("。", router.onKeyDown(idle, KeyEvent.KEYCODE_PERIOD, '.', 0, 0).text());
        assertEquals("？", router.onKeyDown(idle, KeyEvent.KEYCODE_SLASH, '?', KeyEvent.META_SHIFT_ON, 0).text());
        assertEquals("！", router.onKeyDown(idle, KeyEvent.KEYCODE_1, '!', KeyEvent.META_SHIFT_ON, 0).text());
        assertEquals("：", router.onKeyDown(idle, KeyEvent.KEYCODE_SEMICOLON, ':', KeyEvent.META_SHIFT_ON, 0).text());
        assertEquals("；", router.onKeyDown(idle, KeyEvent.KEYCODE_SEMICOLON, ';', 0, 0).text());
        assertEquals("（", router.onKeyDown(idle, KeyEvent.KEYCODE_9, '(', KeyEvent.META_SHIFT_ON, 0).text());
        assertEquals("）", router.onKeyDown(idle, KeyEvent.KEYCODE_0, ')', KeyEvent.META_SHIFT_ON, 0).text());
        assertEquals("《", router.onKeyDown(idle, KeyEvent.KEYCODE_COMMA, '<', KeyEvent.META_SHIFT_ON, 0).text());
        assertEquals("》", router.onKeyDown(idle, KeyEvent.KEYCODE_PERIOD, '>', KeyEvent.META_SHIFT_ON, 0).text());
        assertEquals("【", router.onKeyDown(idle, KeyEvent.KEYCODE_LEFT_BRACKET, '[', 0, 0).text());
        assertEquals("】", router.onKeyDown(idle, KeyEvent.KEYCODE_RIGHT_BRACKET, ']', 0, 0).text());
        assertEquals("、", router.onKeyDown(idle, KeyEvent.KEYCODE_BACKSLASH, '\\', 0, 0).text());
        assertEquals("……", router.onKeyDown(idle, KeyEvent.KEYCODE_6, '^', KeyEvent.META_SHIFT_ON, 0).text());
        assertEquals("——", router.onKeyDown(idle, KeyEvent.KEYCODE_MINUS, '_', KeyEvent.META_SHIFT_ON, 0).text());
        assertEquals("￥", router.onKeyDown(idle, KeyEvent.KEYCODE_4, '$', KeyEvent.META_SHIFT_ON, 0).text());
        assertEquals("～", router.onKeyDown(idle, KeyEvent.KEYCODE_GRAVE, '~', KeyEvent.META_SHIFT_ON, 0).text());

        // Paired quotes alternate open and close, and resetQuotes() resets to open.
        assertEquals("“", router.onKeyDown(idle, KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON, 0).text());
        assertEquals("”", router.onKeyDown(idle, KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON, 0).text());
        assertEquals("‘", router.onKeyDown(idle, KeyEvent.KEYCODE_APOSTROPHE, '\'', 0, 0).text());
        assertEquals("’", router.onKeyDown(idle, KeyEvent.KEYCODE_APOSTROPHE, '\'', 0, 0).text());
        assertEquals("“", router.onKeyDown(idle, KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON, 0).text());
        router.resetQuotes();
        assertEquals("“", router.onKeyDown(idle, KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON, 0).text());

        // Decimal point after digit passes through in idle Chinese mode.
        Context afterDigit = new Context(
                CHINESE_POLICY, true, false, false, false, 0, true, true, false, false, false, false, true, false);
        assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(afterDigit, KeyEvent.KEYCODE_PERIOD, '.', 0, 0).type());

        // Shift+1 during composition emits '！' instead of selecting candidate 1.
        Context composing = chineseComposing(5);
        Action bang = router.onKeyDown(composing, KeyEvent.KEYCODE_1, '!', KeyEvent.META_SHIFT_ON, 0);
        assertEquals(ActionType.PUNCTUATION, bang.type());
        assertEquals("！", bang.text());

        // English mode leaves ASCII punctuation untouched when idle.
        Context english = englishIdle();
        assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(english, KeyEvent.KEYCODE_COMMA, ',', 0, 0).type());
        assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(english, KeyEvent.KEYCODE_A, 'a', 0, 0).type());
    }

    @Test public void languageToggleSupportsShiftSpaceAndSingleTapShiftOnly() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        Context idle = chineseIdle();

        // Shift+Space switches language on key-down and consumes space key-up.
        assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(idle, KeyEvent.KEYCODE_SHIFT_LEFT, 0, KeyEvent.META_SHIFT_ON, 0).type());
        Action shiftSpace = router.onKeyDown(idle, KeyEvent.KEYCODE_SPACE, ' ', KeyEvent.META_SHIFT_ON, 0);
        assertEquals(ActionType.SWITCH_LANGUAGE, shiftSpace.type());
        assertEquals(ActionType.CONSUME, router.onKeyUp(idle, KeyEvent.KEYCODE_SPACE, KeyEvent.META_SHIFT_ON).type());
        // Releasing Shift after Shift+Space must NOT trigger a second language toggle.
        assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(idle, KeyEvent.KEYCODE_SHIFT_LEFT, 0).type());

        // Single-tap Shift release with no intervening key toggles language.
        assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(idle, KeyEvent.KEYCODE_SHIFT_RIGHT, 0, KeyEvent.META_SHIFT_ON, 0).type());
        assertEquals(ActionType.SWITCH_LANGUAGE, router.onKeyUp(idle, KeyEvent.KEYCODE_SHIFT_RIGHT, 0).type());

        // Holding Shift until repeat cancels single-tap toggle.
        assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(idle, KeyEvent.KEYCODE_SHIFT_LEFT, 0, KeyEvent.META_SHIFT_ON, 0).type());
        assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(idle, KeyEvent.KEYCODE_SHIFT_LEFT, 0, KeyEvent.META_SHIFT_ON, 1).type());
        assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(idle, KeyEvent.KEYCODE_SHIFT_LEFT, 0).type());

        // Intervening letter press cancels single-tap toggle.
        assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(idle, KeyEvent.KEYCODE_SHIFT_LEFT, 0, KeyEvent.META_SHIFT_ON, 0).type());
        assertEquals(ActionType.STEP, router.onKeyDown(idle, KeyEvent.KEYCODE_A, 'A', KeyEvent.META_SHIFT_ON, 0).type());
        assertEquals(ActionType.CONSUME, router.onKeyUp(idle, KeyEvent.KEYCODE_A, KeyEvent.META_SHIFT_ON).type());
        assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(idle, KeyEvent.KEYCODE_SHIFT_LEFT, 0).type());
    }

    @Test public void shiftSpaceAutoRepeatSwitchesLanguageOnlyOnceAndConsumesKeyUp() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        Context idle = chineseIdle();

        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(idle, KeyEvent.KEYCODE_SHIFT_LEFT, 0, KeyEvent.META_SHIFT_ON, 0).type());
        assertEquals(ActionType.SWITCH_LANGUAGE,
                router.onKeyDown(idle, KeyEvent.KEYCODE_SPACE, ' ', KeyEvent.META_SHIFT_ON, 0).type());
        // Held Shift+Space auto-repeats are consumed without toggling again.
        assertEquals(ActionType.CONSUME,
                router.onKeyDown(idle, KeyEvent.KEYCODE_SPACE, ' ', KeyEvent.META_SHIFT_ON, 1).type());
        assertEquals(ActionType.CONSUME,
                router.onKeyDown(idle, KeyEvent.KEYCODE_SPACE, ' ', KeyEvent.META_SHIFT_ON, 2).type());
        // Matching Space release is consumed once; Shift release does not trigger a second toggle.
        assertEquals(ActionType.CONSUME,
                router.onKeyUp(idle, KeyEvent.KEYCODE_SPACE, KeyEvent.META_SHIFT_ON).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyUp(idle, KeyEvent.KEYCODE_SPACE, KeyEvent.META_SHIFT_ON).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyUp(idle, KeyEvent.KEYCODE_SHIFT_LEFT, 0).type());

        // A fresh Shift+Space press toggles again.
        assertEquals(ActionType.SWITCH_LANGUAGE,
                router.onKeyDown(idle, KeyEvent.KEYCODE_SPACE, ' ', KeyEvent.META_SHIFT_ON, 0).type());
        assertEquals(ActionType.CONSUME,
                router.onKeyUp(idle, KeyEvent.KEYCODE_SPACE, KeyEvent.META_SHIFT_ON).type());
    }

    @Test public void shortcutModifiersAndSystemKeysAlwaysPassThrough() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        Context composing = chineseComposing(4);
        Context draft = dictationDraft(true);
        Context recording = dictationRecording(true);
        Context pending = new Context(CHINESE_POLICY, true, false, false, true, 0, true, false, false, false, false, false, true, false);

        // Alt and Meta chords (including Ctrl+Alt and Ctrl+Meta) always pass through in all states.
        for (Context ctx : new Context[]{composing, draft, recording, pending, chineseIdle(), englishIdle()}) {
            assertEquals(ActionType.PASS_THROUGH,
                    router.onKeyDown(ctx, KeyEvent.KEYCODE_TAB, '\t', KeyEvent.META_ALT_ON, 0).type());
            assertEquals(ActionType.PASS_THROUGH,
                    router.onKeyDown(ctx, KeyEvent.KEYCODE_L, 'l', KeyEvent.META_META_ON, 0).type());
            assertEquals(ActionType.PASS_THROUGH,
                    router.onKeyDown(ctx, KeyEvent.KEYCODE_A, 'a', KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON, 0).type());
            assertEquals(ActionType.PASS_THROUGH,
                    router.onKeyDown(ctx, KeyEvent.KEYCODE_V, 'v', KeyEvent.META_CTRL_ON | KeyEvent.META_META_ON, 0).type());
            assertEquals(ActionType.PASS_THROUGH,
                    router.onKeyUp(ctx, KeyEvent.KEYCODE_TAB, KeyEvent.META_ALT_ON).type());
        }

        // Idle Ctrl shortcuts still pass through to the host editor.
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(chineseIdle(), KeyEvent.KEYCODE_C, 'c', KeyEvent.META_CTRL_ON, 0).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(chineseIdle(), KeyEvent.KEYCODE_V, 'v', KeyEvent.META_CTRL_ON, 0).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyUp(chineseIdle(), KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON).type());

        // System/media keys pass through without intercepting.
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(composing, KeyEvent.KEYCODE_VOLUME_UP, 0, 0, 0).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(draft, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0, 0, 0).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(chineseIdle(), KeyEvent.KEYCODE_BACK, 0, 0, 0).type());

        // Combining dead keys are not treated as printable characters.
        assertFalse(HardwareKeyRouter.isPrintableChar(KeyCharacterMap.COMBINING_ACCENT | '^'));
    }

    @Test public void ctrlEditingShortcutsRouteToDraftAndConsumeInActiveStates() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        int[] ctrlEditingKeys = {
                KeyEvent.KEYCODE_A,
                KeyEvent.KEYCODE_C,
                KeyEvent.KEYCODE_X,
                KeyEvent.KEYCODE_V,
                KeyEvent.KEYCODE_Z,
                KeyEvent.KEYCODE_Y,
                KeyEvent.KEYCODE_DEL,
                KeyEvent.KEYCODE_FORWARD_DEL
        };
        ActionType[] expectedDraftActions = {
                ActionType.DRAFT_SELECT_ALL,
                ActionType.DRAFT_COPY,
                ActionType.DRAFT_CUT,
                ActionType.DRAFT_PASTE,
                ActionType.CONSUME,
                ActionType.CONSUME,
                ActionType.DRAFT_DELETE_WORD_BACKWARD,
                ActionType.DRAFT_DELETE_WORD_FORWARD
        };

        // Dictation draft (Chinese and English modes): routes editing chords to draft actions and consumes Z/Y/Ctrl+Shift+Z.
        for (Context draft : new Context[]{dictationDraft(true), dictationDraft(false)}) {
            for (int i = 0; i < ctrlEditingKeys.length; i++) {
                int keyCode = ctrlEditingKeys[i];
                Action down = router.onKeyDown(draft, keyCode, 0, KeyEvent.META_CTRL_ON, 0);
                assertEquals("Unexpected draft action for keyCode " + keyCode, expectedDraftActions[i], down.type());
                assertEquals(ActionType.CONSUME, router.onKeyUp(draft, keyCode, KeyEvent.META_CTRL_ON).type());
                assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(draft, keyCode, KeyEvent.META_CTRL_ON).type());
            }
            assertEquals(ActionType.CONSUME, router.onKeyDown(
                    draft, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON, 0).type());
            assertEquals(ActionType.CONSUME, router.onKeyUp(
                    draft, KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON).type());
            // Non-editing Ctrl shortcuts still pass through.
            assertEquals(ActionType.PASS_THROUGH,
                    router.onKeyDown(draft, KeyEvent.KEYCODE_F, 'f', KeyEvent.META_CTRL_ON, 0).type());
        }

        // Recording, Rime composition, pending retry, and composing-inside-draft consume all Ctrl editing shortcuts.
        Context pending = new Context(CHINESE_POLICY, true, false, false, true, 0, true, false, false, false, false, false, true, false);
        Context composingInDraft = new Context(CHINESE_POLICY, true, false, true, false, 3, true, false, false, true, false, false, true, false);
        Context[] consumeContexts = {
                dictationRecording(false),
                dictationRecording(true),
                chineseComposing(4),
                chineseComposing(0, false, false),
                pending,
                composingInDraft
        };
        for (Context ctx : consumeContexts) {
            for (int keyCode : ctrlEditingKeys) {
                Action down = router.onKeyDown(ctx, keyCode, 0, KeyEvent.META_CTRL_ON, 0);
                assertEquals("Expected CONSUME for keyCode " + keyCode, ActionType.CONSUME, down.type());
                assertEquals(ActionType.CONSUME, router.onKeyUp(ctx, keyCode, KeyEvent.META_CTRL_ON).type());
                assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(ctx, keyCode, KeyEvent.META_CTRL_ON).type());
            }
            assertEquals(ActionType.CONSUME, router.onKeyDown(
                    ctx, KeyEvent.KEYCODE_Z, 0, KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON, 0).type());
            assertEquals(ActionType.CONSUME, router.onKeyUp(
                    ctx, KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON).type());
        }

        // Idle, directOnly, and rimeBlocked states pass all Ctrl shortcuts through unchanged.
        Context direct = new Context(DIRECT_POLICY, false, false, false, false, 0, false, false, false, true, false, false, true, false);
        Context blocked = new Context(CHINESE_POLICY, false, true, false, false, 0, false, false, false, true, false, false, true, false);
        for (Context ctx : new Context[]{chineseIdle(), englishIdle(), direct, blocked}) {
            for (int keyCode : ctrlEditingKeys) {
                assertEquals(ActionType.PASS_THROUGH,
                        router.onKeyDown(ctx, keyCode, 0, KeyEvent.META_CTRL_ON, 0).type());
                assertEquals(ActionType.PASS_THROUGH,
                        router.onKeyUp(ctx, keyCode, KeyEvent.META_CTRL_ON).type());
            }
        }
    }

    @Test public void ctrlShiftChordsClearPendingShiftAndNeverSwitchLanguage() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        Context draft = dictationDraft(true);
        Context idle = chineseIdle();
        int ctrlShift = KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON;

        // Shift pressed first, then Ctrl+Shift+Z in draft: Shift release must not switch language.
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(draft, KeyEvent.KEYCODE_SHIFT_LEFT, 0, KeyEvent.META_SHIFT_ON, 0).type());
        assertEquals(ActionType.CONSUME,
                router.onKeyDown(draft, KeyEvent.KEYCODE_Z, 0, ctrlShift, 0).type());
        assertEquals(ActionType.CONSUME,
                router.onKeyUp(draft, KeyEvent.KEYCODE_Z, ctrlShift).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyUp(draft, KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.META_CTRL_ON).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyUp(draft, KeyEvent.KEYCODE_SHIFT_LEFT, 0).type());

        // Ctrl pressed first, then Shift, then Ctrl+Shift+A in draft: Shift release must not switch language.
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(draft, KeyEvent.KEYCODE_CTRL_LEFT, 0, KeyEvent.META_CTRL_ON, 0).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(draft, KeyEvent.KEYCODE_SHIFT_LEFT, 0, ctrlShift, 0).type());
        assertEquals(ActionType.CONSUME,
                router.onKeyDown(draft, KeyEvent.KEYCODE_A, 0, ctrlShift, 0).type());
        assertEquals(ActionType.CONSUME,
                router.onKeyUp(draft, KeyEvent.KEYCODE_A, ctrlShift).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyUp(draft, KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.META_SHIFT_ON).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyUp(draft, KeyEvent.KEYCODE_SHIFT_LEFT, 0).type());

        // Shift pressed first, then Ctrl+Shift+Z in idle mode: still clears pendingShiftKeyCode.
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(idle, KeyEvent.KEYCODE_SHIFT_RIGHT, 0, KeyEvent.META_SHIFT_ON, 0).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(idle, KeyEvent.KEYCODE_Z, 0, ctrlShift, 0).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyUp(idle, KeyEvent.KEYCODE_SHIFT_RIGHT, 0).type());
    }

    @Test public void directOnlyAndRimeBlockedPassThroughAllKeys() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        Context direct = new Context(DIRECT_POLICY, false, false, false, false, 0, false, false, false, false, false, false, true, false);
        Context blocked = new Context(CHINESE_POLICY, false, true, false, false, 0, false, false, false, false, false, false, true, false);

        for (Context ctx : new Context[]{direct, blocked}) {
            assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(ctx, KeyEvent.KEYCODE_A, 'a', 0, 0).type());
            assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(ctx, KeyEvent.KEYCODE_COMMA, ',', 0, 0).type());
            assertEquals(ActionType.PASS_THROUGH,
                    router.onKeyDown(ctx, KeyEvent.KEYCODE_SPACE, ' ', KeyEvent.META_SHIFT_ON, 0).type());
            assertEquals(ActionType.PASS_THROUGH,
                    router.onKeyDown(ctx, KeyEvent.KEYCODE_SHIFT_LEFT, 0, KeyEvent.META_SHIFT_ON, 0).type());
            assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(ctx, KeyEvent.KEYCODE_SHIFT_LEFT, 0).type());
        }
    }

    @Test public void dictationRecordingAndDraftEditingRouteToDictationActions() {
        HardwareKeyRouter router = new HardwareKeyRouter();

        // While recording and loading model, Enter is consumed safely; once listening, Enter finishes recording.
        Context loading = dictationRecording(false);
        assertEquals(ActionType.CONSUME, router.onKeyDown(loading, KeyEvent.KEYCODE_ENTER, '\n', 0, 0).type());
        assertEquals(ActionType.CONSUME, router.onKeyUp(loading, KeyEvent.KEYCODE_ENTER, 0).type());

        Context listening = dictationRecording(true);
        assertEquals(ActionType.FINISH_RECORDING, router.onKeyDown(listening, KeyEvent.KEYCODE_ENTER, '\n', 0, 0).type());
        assertEquals(ActionType.CANCEL_VOICE, router.onKeyDown(listening, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());
        assertEquals(ActionType.CONSUME, router.onKeyDown(listening, KeyEvent.KEYCODE_A, 'a', 0, 0).type());

        // Once finalizing (hasRecording=true, listening=false), repeat Enter is consumed while Escape still cancels.
        Context finalizing = dictationRecording(false);
        assertEquals(ActionType.CONSUME, router.onKeyDown(finalizing, KeyEvent.KEYCODE_ENTER, '\n', 0, 0).type());
        assertEquals(ActionType.CANCEL_VOICE, router.onKeyDown(finalizing, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());

        // While editing a dictation draft in Chinese mode: letters compose via Rime, punctuation maps,
        // digits/Backspace/Enter/Escape operate on draft and dictation actions.
        Context chineseDraft = dictationDraft(true);
        assertEquals(ActionType.STEP, router.onKeyDown(chineseDraft, KeyEvent.KEYCODE_N, 'n', 0, 0).type());
        Action comma = router.onKeyDown(chineseDraft, KeyEvent.KEYCODE_COMMA, ',', 0, 0);
        assertEquals(ActionType.PUNCTUATION, comma.type());
        assertEquals("，", comma.text());

        Action digit = router.onKeyDown(chineseDraft, KeyEvent.KEYCODE_5, '5', 0, 0);
        assertEquals(ActionType.REPLACE_DRAFT, digit.type());
        assertEquals("5", digit.text());

        Action del = router.onKeyDown(chineseDraft, KeyEvent.KEYCODE_DEL, 0, 0, 0);
        assertEquals(ActionType.REPLACE_DRAFT, del.type());
        assertEquals("", del.text());

        assertEquals(ActionType.PRESS_SPACE, router.onKeyDown(chineseDraft, KeyEvent.KEYCODE_SPACE, ' ', 0, 0).type());
        assertEquals(ActionType.CONFIRM_VOICE, router.onKeyDown(chineseDraft, KeyEvent.KEYCODE_ENTER, '\n', 0, 0).type());
        assertEquals(ActionType.CANCEL_VOICE, router.onKeyDown(chineseDraft, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());

        // While editing a dictation draft in English mode: letters insert directly into draft.
        Context englishDraft = dictationDraft(false);
        Action engLetter = router.onKeyDown(englishDraft, KeyEvent.KEYCODE_H, 'h', 0, 0);
        assertEquals(ActionType.REPLACE_DRAFT, engLetter.type());
        assertEquals("h", engLetter.text());
    }

    @Test public void dictationDraftRoutesCursorNavigationAndForwardDeleteWhileConsumingPageAndTab() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        int[] cursorKeys = {
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_MOVE_HOME,
                KeyEvent.KEYCODE_MOVE_END
        };
        int[] consumedNavKeys = {
                KeyEvent.KEYCODE_PAGE_UP,
                KeyEvent.KEYCODE_PAGE_DOWN,
                KeyEvent.KEYCODE_TAB
        };

        for (boolean chinese : new boolean[]{true, false}) {
            Context draft = dictationDraft(chinese);
            for (int keyCode : cursorKeys) {
                Action down = router.onKeyDown(draft, keyCode, 0, 0, 0);
                assertEquals(ActionType.MOVE_DRAFT_CURSOR, down.type());
                assertEquals(keyCode, down.key());
                assertEquals(ActionType.CONSUME, router.onKeyUp(draft, keyCode, 0).type());
                assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(draft, keyCode, 0).type());
            }

            Action fwdDel = router.onKeyDown(draft, KeyEvent.KEYCODE_FORWARD_DEL, 0, 0, 0);
            assertEquals(ActionType.FORWARD_DELETE_DRAFT, fwdDel.type());
            assertEquals(0, fwdDel.key());
            assertEquals(ActionType.CONSUME, router.onKeyUp(draft, KeyEvent.KEYCODE_FORWARD_DEL, 0).type());
            assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(draft, KeyEvent.KEYCODE_FORWARD_DEL, 0).type());

            for (int keyCode : consumedNavKeys) {
                int unicodeChar = keyCode == KeyEvent.KEYCODE_TAB ? '\t' : 0;
                Action down = router.onKeyDown(draft, keyCode, unicodeChar, 0, 0);
                assertEquals(ActionType.CONSUME, down.type());
                assertEquals(ActionType.CONSUME, router.onKeyUp(draft, keyCode, 0).type());
                assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(draft, keyCode, 0).type());
            }

            assertEquals(ActionType.PASS_THROUGH,
                    router.onKeyDown(draft, KeyEvent.KEYCODE_DPAD_LEFT, 0, KeyEvent.META_CTRL_ON, 0).type());
            assertEquals(ActionType.DRAFT_DELETE_WORD_FORWARD,
                    router.onKeyDown(draft, KeyEvent.KEYCODE_FORWARD_DEL, 0, KeyEvent.META_CTRL_ON, 0).type());
            assertEquals(ActionType.CONSUME, router.onKeyUp(draft, KeyEvent.KEYCODE_FORWARD_DEL, 0).type());
        }

        // Recording mode continues to consume cursor navigation and forward delete keys.
        Context recording = dictationRecording(true);
        for (int keyCode : cursorKeys) {
            assertEquals(ActionType.CONSUME, router.onKeyDown(recording, keyCode, 0, 0, 0).type());
            assertEquals(ActionType.CONSUME, router.onKeyUp(recording, keyCode, 0).type());
        }
        assertEquals(ActionType.CONSUME, router.onKeyDown(recording, KeyEvent.KEYCODE_FORWARD_DEL, 0, 0, 0).type());
        assertEquals(ActionType.CONSUME, router.onKeyUp(recording, KeyEvent.KEYCODE_FORWARD_DEL, 0).type());
    }

    @Test public void dictationDraftDecimalPeriodSyncsAcrossHardwareEditsBackspaceOpenAndConfirm() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        var decimalPeriod = new SelectionTracker.DecimalPeriodState();

        // Helper to build a Chinese dictation draft context reflecting current decimalPeriod state.
        java.util.function.Supplier<Context> chineseDraftCtx = () -> new Context(
                CHINESE_POLICY, true, false, false, false, 0, true,
                decimalPeriod.isAfterDigit(), false, true, false, false, true, false);

        // Scenario 1: Hardware '3' then '.' in open Chinese draft "价格" produces "价格3.".
        StringBuilder draft = new StringBuilder("价格");
        int[] cursor = {draft.length()};
        decimalPeriod.syncCursor(true, draft, cursor[0], cursor[0]);
        assertFalse(decimalPeriod.isAfterDigit());

        Action three = router.onKeyDown(chineseDraftCtx.get(), KeyEvent.KEYCODE_3, '3', 0, 0);
        assertEquals(ActionType.REPLACE_DRAFT, three.type());
        assertEquals("3", three.text());
        draft.replace(cursor[0], cursor[0], three.text());
        cursor[0] += three.text().length();
        decimalPeriod.syncCursor(true, draft, cursor[0], cursor[0]);
        assertTrue(decimalPeriod.isAfterDigit());

        Action dot = router.onKeyDown(chineseDraftCtx.get(), KeyEvent.KEYCODE_PERIOD, '.', 0, 0);
        assertEquals(ActionType.REPLACE_DRAFT, dot.type());
        assertEquals(".", dot.text());
        draft.replace(cursor[0], cursor[0], dot.text());
        cursor[0] += dot.text().length();
        decimalPeriod.syncCursor(true, draft, cursor[0], cursor[0]);
        assertEquals("价格3.", draft.toString());
        assertFalse(decimalPeriod.isAfterDigit());

        // Scenario 2: Soft '3' then hardware Backspace in draft "测试" clears decimal mode -> '.' maps to "。".
        draft.setLength(0);
        draft.append("测试3");
        cursor[0] = draft.length();
        decimalPeriod.syncCursor(true, draft, cursor[0], cursor[0]);
        assertTrue(decimalPeriod.isAfterDigit());

        Action delDigit = router.onKeyDown(chineseDraftCtx.get(), KeyEvent.KEYCODE_DEL, 0, 0, 0);
        assertEquals(ActionType.REPLACE_DRAFT, delDigit.type());
        assertEquals("", delDigit.text());
        int delFrom = SelectionTracker.previousGraphemeStart(draft, cursor[0]);
        draft.replace(delFrom, cursor[0], delDigit.text());
        cursor[0] = delFrom;
        decimalPeriod.syncCursor(true, draft, cursor[0], cursor[0]);
        assertFalse(decimalPeriod.isAfterDigit());

        Action fullStop = router.onKeyDown(chineseDraftCtx.get(), KeyEvent.KEYCODE_PERIOD, '.', 0, 0);
        assertEquals(ActionType.PUNCTUATION, fullStop.type());
        assertEquals("。", fullStop.text());

        // Scenario 3: "3元" + hardware Backspace leaves "3" -> decimal mode active, '.' maps to ASCII '.'.
        draft.setLength(0);
        draft.append("3元");
        cursor[0] = draft.length();
        decimalPeriod.syncCursor(true, draft, cursor[0], cursor[0]);
        assertFalse(decimalPeriod.isAfterDigit());

        Action delYuan = router.onKeyDown(chineseDraftCtx.get(), KeyEvent.KEYCODE_DEL, 0, 0, 0);
        assertEquals(ActionType.REPLACE_DRAFT, delYuan.type());
        delFrom = SelectionTracker.previousGraphemeStart(draft, cursor[0]);
        draft.replace(delFrom, cursor[0], delYuan.text());
        cursor[0] = delFrom;
        decimalPeriod.syncCursor(true, draft, cursor[0], cursor[0]);
        assertEquals("3", draft.toString());
        assertTrue(decimalPeriod.isAfterDigit());

        Action decimalDot = router.onKeyDown(chineseDraftCtx.get(), KeyEvent.KEYCODE_PERIOD, '.', 0, 0);
        assertEquals(ActionType.REPLACE_DRAFT, decimalDot.type());
        assertEquals(".", decimalDot.text());

        // Scenario 4: Host digit '5' does not leak into newly opened Chinese transcript "你好".
        decimalPeriod.onCommit(true, "5", false);
        assertTrue(decimalPeriod.isAfterDigit());
        draft.setLength(0);
        draft.append("你好");
        cursor[0] = draft.length();
        decimalPeriod.syncCursor(true, draft, cursor[0], cursor[0]);
        assertFalse(decimalPeriod.isAfterDigit());
        Action transcriptPeriod = router.onKeyDown(chineseDraftCtx.get(), KeyEvent.KEYCODE_PERIOD, '.', 0, 0);
        assertEquals(ActionType.PUNCTUATION, transcriptPeriod.type());
        assertEquals("。", transcriptPeriod.text());

        // Scenario 5: Confirming a draft ending in a digit preserves decimal mode for next host period.
        String confirmed = "价格3";
        decimalPeriod.reset();
        decimalPeriod.onCommit(true, confirmed, false);
        assertTrue(decimalPeriod.isAfterDigit());
        Context hostIdleAfterConfirm = new Context(
                CHINESE_POLICY, true, false, false, false, 0, true,
                decimalPeriod.isAfterDigit(), false, false, false, false, true, false);
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(hostIdleAfterConfirm, KeyEvent.KEYCODE_PERIOD, '.', 0, 0).type());
    }

    @Test public void pendingRetryAndResetClearTrackedKeyUpState() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        Context pending = new Context(CHINESE_POLICY, true, false, false, true, 0, true, false, false, false, false, false, true, false);

        assertEquals(ActionType.FLUSH_RAW, router.onKeyDown(pending, KeyEvent.KEYCODE_ENTER, '\n', 0, 0).type());
        assertEquals(ActionType.PRESS_SPACE, router.onKeyDown(pending, KeyEvent.KEYCODE_SPACE, ' ', 0, 0).type());
        assertEquals(ActionType.BACKSPACE, router.onKeyDown(pending, KeyEvent.KEYCODE_DEL, 0, 0, 0).type());
        assertEquals(ActionType.RESET, router.onKeyDown(pending, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());

        // Reset clears intercepted keys and pending shift state so subsequent key-ups pass through.
        router.reset();
        assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(pending, KeyEvent.KEYCODE_ENTER, 0).type());
        assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(pending, KeyEvent.KEYCODE_SPACE, 0).type());
    }

    @Test public void collapsedInputViewPolicyMatchesHardwareKeyboardState() {
        assertTrue(HardwareKeyRouter.isHardwareKeyboardActive(Configuration.HARDKEYBOARDHIDDEN_NO));
        assertFalse(HardwareKeyRouter.isHardwareKeyboardActive(Configuration.HARDKEYBOARDHIDDEN_YES));
        assertFalse(HardwareKeyRouter.isHardwareKeyboardActive(Configuration.HARDKEYBOARDHIDDEN_UNDEFINED));

        // Software-only device always shows input view and never collapses soft keys unless symbol panel is open.
        assertTrue(HardwareKeyRouter.shouldShowInputView(false, true, false, false, false, false, false));
        assertFalse(HardwareKeyRouter.shouldCollapseSoftKeys(false, false, false));
        assertTrue(HardwareKeyRouter.shouldCollapseSoftKeys(false, false, true));

        // Hardware keyboard attached: show compact bar for non-direct mode or active composition/retry/dictation.
        assertTrue(HardwareKeyRouter.shouldShowInputView(true, false, false, false, false, false, false));
        assertFalse(HardwareKeyRouter.shouldShowInputView(true, true, false, false, false, false, false));
        assertTrue(HardwareKeyRouter.shouldShowInputView(true, true, true, false, false, false, false));
        assertTrue(HardwareKeyRouter.shouldShowInputView(true, true, false, true, false, false, false));
        assertTrue(HardwareKeyRouter.shouldShowInputView(true, true, false, false, true, false, false));
        assertTrue(HardwareKeyRouter.shouldShowInputView(true, true, false, false, false, true, false));
        assertTrue(HardwareKeyRouter.shouldShowInputView(true, true, false, false, false, false, true));

        // Hardware keyboard collapses soft keys unless user explicitly opened soft keyboard.
        assertTrue(HardwareKeyRouter.shouldCollapseSoftKeys(true, false, false));
        assertFalse(HardwareKeyRouter.shouldCollapseSoftKeys(true, true, false));
        assertTrue(HardwareKeyRouter.shouldCollapseSoftKeys(true, true, true));
    }

    @Test public void explicitShowInputRequestExpandsSoftKeysAndSyncsRefresh() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        AtomicInteger refreshCount = new AtomicInteger();

        assertFalse(router.isSoftKeyboardRequested());
        assertTrue(HardwareKeyRouter.shouldCollapseSoftKeys(true, router.isSoftKeyboardRequested(), false));

        // Implicit show request (flags == 0) keeps soft keys collapsed and does not force refresh.
        assertTrue(router.onShowInputRequested(0, false, () -> true, refreshCount::incrementAndGet));
        assertFalse(router.isSoftKeyboardRequested());
        assertEquals(0, refreshCount.get());
        assertTrue(HardwareKeyRouter.shouldCollapseSoftKeys(true, router.isSoftKeyboardRequested(), false));

        // Config-change show request (e.g. hardware keyboard just attached) does not re-expand soft keys.
        assertTrue(router.onShowInputRequested(
                InputMethod.SHOW_EXPLICIT, true, () -> true, refreshCount::incrementAndGet));
        assertFalse(router.isSoftKeyboardRequested());
        assertEquals(0, refreshCount.get());
        assertTrue(HardwareKeyRouter.shouldCollapseSoftKeys(true, router.isSoftKeyboardRequested(), false));

        // Explicit user show request sets softKeyboardRequested BEFORE super.onShowInputRequested
        // calls onEvaluateInputViewShown (allowing directOnly fields too), then triggers refresh.
        boolean shown = router.onShowInputRequested(
                InputMethod.SHOW_EXPLICIT,
                false,
                () -> HardwareKeyRouter.shouldShowInputView(
                        true, true, false, false, false, false, router.isSoftKeyboardRequested()),
                refreshCount::incrementAndGet);
        assertTrue(shown);
        assertTrue(router.isSoftKeyboardRequested());
        assertEquals(1, refreshCount.get());
        assertFalse(HardwareKeyRouter.shouldCollapseSoftKeys(true, router.isSoftKeyboardRequested(), false));

        // Same-field restart without policy change preserves explicit soft-keyboard request;
        // new field, different field, or policy change resets it.
        assertFalse(HardwareKeyRouter.shouldResetSoftKeyboardRequest(true, true, false));
        assertTrue(HardwareKeyRouter.shouldResetSoftKeyboardRequest(false, true, false));
        assertTrue(HardwareKeyRouter.shouldResetSoftKeyboardRequest(true, false, false));
        assertTrue(HardwareKeyRouter.shouldResetSoftKeyboardRequest(true, true, true));

        // Clearing on finish/config change collapses soft keys again.
        router.clearSoftKeyboardRequest();
        assertFalse(router.isSoftKeyboardRequested());
        assertTrue(HardwareKeyRouter.shouldCollapseSoftKeys(true, router.isSoftKeyboardRequested(), false));

        // Rejected super.onShowInputRequested rolls back softKeyboardRequested without refreshing.
        assertFalse(router.onShowInputRequested(
                InputMethod.SHOW_FORCED, false, () -> false, refreshCount::incrementAndGet));
        assertFalse(router.isSoftKeyboardRequested());
        assertEquals(1, refreshCount.get());

        // Accepted SHOW_FORCED expands soft keys and refreshes.
        assertTrue(router.onShowInputRequested(
                InputMethod.SHOW_FORCED, false, () -> true, refreshCount::incrementAndGet));
        assertTrue(router.isSoftKeyboardRequested());
        assertEquals(2, refreshCount.get());
        assertFalse(HardwareKeyRouter.shouldCollapseSoftKeys(true, router.isSoftKeyboardRequested(), false));
    }

    @Test public void hiddenWindowReopenPolicyCoversHardwareActionsAndKeepsSoftKeysCollapsed() {
        // Hidden non-direct window reopens on SWITCH_LANGUAGE even when idle.
        assertTrue(HardwareKeyRouter.shouldRequestShowWindow(
                ActionType.SWITCH_LANGUAGE, false, false, false, false));
        assertTrue(HardwareKeyRouter.shouldRequestShowWindow(
                ActionType.SWITCH_LANGUAGE, false, false, true, false));
        assertTrue(HardwareKeyRouter.shouldRequestShowWindow(
                ActionType.SWITCH_LANGUAGE, false, false, false, true));

        // Hardware editing/commit actions reopen a hidden non-direct window only when composing or pending retry.
        ActionType[] conditionalActions = {
                ActionType.STEP,
                ActionType.PRESS_SPACE,
                ActionType.PUNCTUATION,
                ActionType.FLUSH_RAW,
                ActionType.BACKSPACE,
                ActionType.ENTER
        };
        for (ActionType type : conditionalActions) {
            assertFalse("Idle clean action should not reopen hidden window: " + type,
                    HardwareKeyRouter.shouldRequestShowWindow(type, false, false, false, false));
            assertTrue("Active composition should reopen hidden window: " + type,
                    HardwareKeyRouter.shouldRequestShowWindow(type, false, false, true, false));
            assertTrue("Pending retry should reopen hidden window: " + type,
                    HardwareKeyRouter.shouldRequestShowWindow(type, false, false, false, true));
            assertTrue("Composing + pending should reopen hidden window: " + type,
                    HardwareKeyRouter.shouldRequestShowWindow(type, false, false, true, true));

            // Already shown window or directOnly field never requests show.
            assertFalse("Already shown window should not request show: " + type,
                    HardwareKeyRouter.shouldRequestShowWindow(type, true, false, true, true));
            assertFalse("Direct-only field should not request show: " + type,
                    HardwareKeyRouter.shouldRequestShowWindow(type, false, true, true, true));
        }

        // Already shown or directOnly suppresses SWITCH_LANGUAGE as well.
        assertFalse(HardwareKeyRouter.shouldRequestShowWindow(
                ActionType.SWITCH_LANGUAGE, true, false, false, false));
        assertFalse(HardwareKeyRouter.shouldRequestShowWindow(
                ActionType.SWITCH_LANGUAGE, false, true, false, false));

        // PASS_THROUGH, CONSUME, DISMISS_PANEL, DISMISS_VOICE_ERROR, RESET, dictation actions, and null never request show.
        ActionType[] neverReopenActions = {
                ActionType.PASS_THROUGH,
                ActionType.CONSUME,
                ActionType.DISMISS_PANEL,
                ActionType.DISMISS_VOICE_ERROR,
                ActionType.RESET,
                ActionType.FINISH_RECORDING,
                ActionType.CONFIRM_VOICE,
                ActionType.CANCEL_VOICE,
                ActionType.REPLACE_DRAFT,
                ActionType.MOVE_DRAFT_CURSOR,
                ActionType.FORWARD_DELETE_DRAFT,
                ActionType.DRAFT_SELECT_ALL,
                ActionType.DRAFT_COPY,
                ActionType.DRAFT_CUT,
                ActionType.DRAFT_PASTE,
                ActionType.DRAFT_DELETE_WORD_BACKWARD,
                ActionType.DRAFT_DELETE_WORD_FORWARD,
                null
        };
        for (ActionType type : neverReopenActions) {
            assertFalse("Action should never reopen hidden window: " + type,
                    HardwareKeyRouter.shouldRequestShowWindow(type, false, false, false, false));
            assertFalse("Action should never reopen even while composing: " + type,
                    HardwareKeyRouter.shouldRequestShowWindow(type, false, false, true, false));
            assertFalse("Action should never reopen even with pending text: " + type,
                    HardwareKeyRouter.shouldRequestShowWindow(type, false, false, false, true));
        }

        // Hardware-triggered requestShowSelf(0) arrives as SHOW_EXPLICIT in AOSP ImeVisibilityStateComputer,
        // so it must not expand the full soft keyboard while still succeeding when virtual keyboard setting is off.
        HardwareKeyRouter router = new HardwareKeyRouter();
        AtomicInteger showSelfCalls = new AtomicInteger();
        AtomicInteger refreshCount = new AtomicInteger();
        assertTrue(router.requestWindowReopenIfNeeded(
                ActionType.STEP, false, false, true, false, showSelfCalls::incrementAndGet));
        assertEquals(1, showSelfCalls.get());
        assertTrue(router.isPendingHardwareWindowReopen());
        assertTrue(router.onShowInputRequested(
                InputMethod.SHOW_EXPLICIT,
                false,
                () -> simulateAospSuperOnShowInputRequested(
                        InputMethod.SHOW_EXPLICIT,
                        false,
                        true,
                        false,
                        HardwareKeyRouter.shouldShowInputView(
                                true, false, true, false, false, false, router.isSoftKeyboardRequested())),
                refreshCount::incrementAndGet));
        assertFalse(router.isPendingHardwareWindowReopen());
        assertFalse(router.isSoftKeyboardRequested());
        assertEquals(0, refreshCount.get());
        assertTrue(HardwareKeyRouter.shouldCollapseSoftKeys(true, router.isSoftKeyboardRequested(), false));
    }

    @Test public void hardwareKeyboardReopenShowsOnlyCandidateBarThenAllowsUserSoftKeyboardExpand() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        AtomicInteger showSelfCalls = new AtomicInteger();
        AtomicInteger refreshCount = new AtomicInteger();
        boolean hardwareKeyboardActive = true;
        boolean showVirtualKeyboardSetting = false;

        // 1. Hardware keyboard attached with "Show virtual keyboard" off:
        //    a truly implicit request (flags == 0) is rejected by AOSP super.onShowInputRequested.
        assertFalse(router.onShowInputRequested(
                0,
                false,
                () -> simulateAospSuperOnShowInputRequested(
                        0,
                        false,
                        hardwareKeyboardActive,
                        showVirtualKeyboardSetting,
                        HardwareKeyRouter.shouldShowInputView(
                                hardwareKeyboardActive, false, true, false, false, false, router.isSoftKeyboardRequested())),
                refreshCount::incrementAndGet));
        assertEquals(0, refreshCount.get());

        // 2. User hides IME window (onFinishInputView clears soft keyboard request and router state).
        router.reset();
        router.clearSoftKeyboardRequest();
        boolean inputViewShown = false;
        assertFalse(router.isSoftKeyboardRequested());

        // 3. User types Pinyin ("n", then rapidly "i" before IPC callback arrives) on physical keyboard.
        Context idleChinese = new Context(CHINESE_POLICY, true, false, false, false, 0, true, false, false, false, false, false, true, false);
        Action firstLetter = router.onKeyDown(idleChinese, KeyEvent.KEYCODE_N, 'n', 0, 0);
        assertEquals(ActionType.STEP, firstLetter.type());
        assertTrue(router.requestWindowReopenIfNeeded(
                firstLetter.type(), inputViewShown, false, true, false, showSelfCalls::incrementAndGet));
        assertEquals(1, showSelfCalls.get());
        assertTrue(router.isPendingHardwareWindowReopen());

        // Second rapid keystroke while reopen is in flight must not enqueue a duplicate requestShowSelf(0).
        Context composingChinese = new Context(CHINESE_POLICY, true, false, true, false, 5, true, false, false, false, false, false, true, false);
        Action secondLetter = router.onKeyDown(composingChinese, KeyEvent.KEYCODE_I, 'i', 0, 0);
        assertEquals(ActionType.STEP, secondLetter.type());
        assertFalse(router.requestWindowReopenIfNeeded(
                secondLetter.type(), inputViewShown, false, true, false, showSelfCalls::incrementAndGet));
        assertEquals(1, showSelfCalls.get());

        // AOSP ImeVisibilityStateComputer translates requestShowSelf(0) into InputMethod.SHOW_EXPLICIT.
        // super accepts it (even with virtual keyboard setting off), while HardwareKeyRouter keeps soft keys collapsed.
        boolean reopened = router.onShowInputRequested(
                InputMethod.SHOW_EXPLICIT,
                false,
                () -> simulateAospSuperOnShowInputRequested(
                        InputMethod.SHOW_EXPLICIT,
                        false,
                        hardwareKeyboardActive,
                        showVirtualKeyboardSetting,
                        HardwareKeyRouter.shouldShowInputView(
                                hardwareKeyboardActive, false, true, false, false, false, router.isSoftKeyboardRequested())),
                refreshCount::incrementAndGet);
        assertTrue(reopened);
        inputViewShown = true;
        assertFalse(router.isPendingHardwareWindowReopen());
        assertFalse(router.isSoftKeyboardRequested());
        assertEquals(0, refreshCount.get());
        assertTrue(HardwareKeyRouter.shouldCollapseSoftKeys(
                hardwareKeyboardActive, router.isSoftKeyboardRequested(), false));

        // 4. Subsequently, user explicitly requests the soft keyboard -> full soft keyboard expands.
        boolean expanded = router.onShowInputRequested(
                InputMethod.SHOW_EXPLICIT,
                false,
                () -> simulateAospSuperOnShowInputRequested(
                        InputMethod.SHOW_EXPLICIT,
                        false,
                        hardwareKeyboardActive,
                        showVirtualKeyboardSetting,
                        HardwareKeyRouter.shouldShowInputView(
                                hardwareKeyboardActive, false, true, false, false, false, router.isSoftKeyboardRequested())),
                refreshCount::incrementAndGet);
        assertTrue(expanded);
        assertTrue(router.isSoftKeyboardRequested());
        assertEquals(1, refreshCount.get());
        assertFalse(HardwareKeyRouter.shouldCollapseSoftKeys(
                hardwareKeyboardActive, router.isSoftKeyboardRequested(), false));

        // 5. Lifecycle cleanup (onStartInputView / reset / clearSoftKeyboardRequest) clears any stale pending reopen
        //    so a subsequent user SHOW_EXPLICIT is never swallowed, and SHOW_FORCED always expands.
        router.clearSoftKeyboardRequest();
        assertTrue(router.requestWindowReopenIfNeeded(
                ActionType.SWITCH_LANGUAGE, false, false, false, false, showSelfCalls::incrementAndGet));
        assertTrue(router.isPendingHardwareWindowReopen());
        router.clearPendingHardwareWindowReopen();
        assertFalse(router.isPendingHardwareWindowReopen());
        assertTrue(router.onShowInputRequested(
                InputMethod.SHOW_EXPLICIT, false, () -> true, refreshCount::incrementAndGet));
        assertTrue(router.isSoftKeyboardRequested());
        assertEquals(2, refreshCount.get());

        router.clearSoftKeyboardRequest();
        assertTrue(router.requestWindowReopenIfNeeded(
                ActionType.STEP, false, false, true, false, showSelfCalls::incrementAndGet));
        assertTrue(router.onShowInputRequested(
                InputMethod.SHOW_FORCED, false, () -> true, refreshCount::incrementAndGet));
        assertFalse(router.isPendingHardwareWindowReopen());
        assertTrue(router.isSoftKeyboardRequested());
        assertEquals(3, refreshCount.get());
    }

    @Test public void escapeDismissesOpenPanelAcrossIdleAndActiveStatesAndConsumesMatchingKeyUp() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        Context directPanel = new Context(
                DIRECT_POLICY, false, false, false, false, 0, false, false, false, false, false, true, true, false);
        Context blockedPanel = new Context(
                CHINESE_POLICY, false, true, false, false, 0, false, false, false, false, false, true, true, false);

        Context[] panelIdleContexts = {
                chineseIdle(true),
                englishIdle(true),
                directPanel,
                blockedPanel
        };
        for (Context ctx : panelIdleContexts) {
            Action down = router.onKeyDown(ctx, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0);
            assertEquals(ActionType.DISMISS_PANEL, down.type());
            assertEquals(ActionType.CONSUME, router.onKeyUp(ctx, KeyEvent.KEYCODE_ESCAPE, 0).type());
            assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(ctx, KeyEvent.KEYCODE_ESCAPE, 0).type());
        }

        // Idle Escape passes through when the panel is closed.
        Context[] closedIdleContexts = {
                chineseIdle(false),
                englishIdle(false),
                new Context(DIRECT_POLICY, false, false, false, false, 0, false, false, false, false, false, false, true, false),
                new Context(CHINESE_POLICY, false, true, false, false, 0, false, false, false, false, false, false, true, false)
        };
        for (Context ctx : closedIdleContexts) {
            assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(ctx, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());
            assertEquals(ActionType.PASS_THROUGH, router.onKeyUp(ctx, KeyEvent.KEYCODE_ESCAPE, 0).type());
        }

        // Shortcut modifiers ahead of Escape still pass through even while the panel is open.
        Context openChinese = chineseIdle(true);
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(openChinese, KeyEvent.KEYCODE_ESCAPE, 0, KeyEvent.META_CTRL_ON, 0).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(openChinese, KeyEvent.KEYCODE_ESCAPE, 0, KeyEvent.META_ALT_ON, 0).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(openChinese, KeyEvent.KEYCODE_ESCAPE, 0, KeyEvent.META_META_ON, 0).type());

        // Active recording, pending retry, composition, and transcript dismiss an open panel first,
        // consuming the matching key-up; a follow-up Escape after the panel closes runs the active-state action.
        Context pendingPanel = new Context(
                CHINESE_POLICY, true, false, false, true, 0, true, false, false, false, false, true, true, false);
        Context pendingClosed = new Context(
                CHINESE_POLICY, true, false, false, true, 0, true, false, false, false, false, false, true, false);
        Context[] activeOpenContexts = {
                dictationRecording(true, true),
                pendingPanel,
                chineseComposing(4, true),
                dictationDraft(true, true)
        };
        Context[] activeClosedContexts = {
                dictationRecording(true, false),
                pendingClosed,
                chineseComposing(4, false),
                dictationDraft(true, false)
        };
        ActionType[] followUpActions = {
                ActionType.CANCEL_VOICE,
                ActionType.RESET,
                ActionType.RESET,
                ActionType.CANCEL_VOICE
        };
        for (int i = 0; i < activeOpenContexts.length; i++) {
            Context openCtx = activeOpenContexts[i];
            assertEquals(ActionType.DISMISS_PANEL,
                    router.onKeyDown(openCtx, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());
            assertEquals(ActionType.CONSUME,
                    router.onKeyDown(activeClosedContexts[i], KeyEvent.KEYCODE_ESCAPE, 0, 0, 1).type());
            assertEquals(ActionType.CONSUME,
                    router.onKeyUp(openCtx, KeyEvent.KEYCODE_ESCAPE, 0).type());
            assertEquals(ActionType.PASS_THROUGH,
                    router.onKeyUp(openCtx, KeyEvent.KEYCODE_ESCAPE, 0).type());

            Context closedCtx = activeClosedContexts[i];
            assertEquals(followUpActions[i],
                    router.onKeyDown(closedCtx, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());
            assertEquals(ActionType.CONSUME,
                    router.onKeyUp(closedCtx, KeyEvent.KEYCODE_ESCAPE, 0).type());
        }

        // Pressing Shift then Escape clears pending Shift tap so releasing Shift does not switch language.
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(openChinese, KeyEvent.KEYCODE_SHIFT_LEFT, 0, KeyEvent.META_SHIFT_ON, 0).type());
        assertEquals(ActionType.DISMISS_PANEL,
                router.onKeyDown(openChinese, KeyEvent.KEYCODE_ESCAPE, 0, KeyEvent.META_SHIFT_ON, 0).type());
        assertEquals(ActionType.CONSUME,
                router.onKeyUp(openChinese, KeyEvent.KEYCODE_ESCAPE, KeyEvent.META_SHIFT_ON).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyUp(openChinese, KeyEvent.KEYCODE_SHIFT_LEFT, 0).type());
    }

    @Test public void shouldDismissPanelClassifiesAllActionTypes() {
        assertFalse(HardwareKeyRouter.shouldDismissPanel(null));
        assertFalse(HardwareKeyRouter.shouldDismissPanel(ActionType.PASS_THROUGH));
        assertFalse(HardwareKeyRouter.shouldDismissPanel(ActionType.CONSUME));
        assertFalse(HardwareKeyRouter.shouldDismissPanel(ActionType.DISMISS_VOICE_ERROR));

        ActionType[] dismissActions = {
                ActionType.DISMISS_PANEL,
                ActionType.STEP,
                ActionType.PRESS_SPACE,
                ActionType.PUNCTUATION,
                ActionType.FLUSH_RAW,
                ActionType.BACKSPACE,
                ActionType.ENTER,
                ActionType.RESET,
                ActionType.SWITCH_LANGUAGE,
                ActionType.FINISH_RECORDING,
                ActionType.CONFIRM_VOICE,
                ActionType.CANCEL_VOICE,
                ActionType.REPLACE_DRAFT,
                ActionType.MOVE_DRAFT_CURSOR,
                ActionType.FORWARD_DELETE_DRAFT,
                ActionType.DRAFT_SELECT_ALL,
                ActionType.DRAFT_COPY,
                ActionType.DRAFT_CUT,
                ActionType.DRAFT_PASTE,
                ActionType.DRAFT_DELETE_WORD_BACKWARD,
                ActionType.DRAFT_DELETE_WORD_FORWARD
        };
        for (ActionType type : dismissActions) {
            assertTrue("Expected shouldDismissPanel to be true for " + type,
                    HardwareKeyRouter.shouldDismissPanel(type));
        }

        // Verify DISMISS_PANEL and DISMISS_VOICE_ERROR never request reopening a hidden window.
        assertFalse(HardwareKeyRouter.shouldRequestShowWindow(
                ActionType.DISMISS_PANEL, false, false, false, false));
        assertFalse(HardwareKeyRouter.shouldRequestShowWindow(
                ActionType.DISMISS_PANEL, false, false, true, true));
        assertFalse(HardwareKeyRouter.shouldRequestShowWindow(
                ActionType.DISMISS_VOICE_ERROR, false, false, false, false));
        assertFalse(HardwareKeyRouter.shouldRequestShowWindow(
                ActionType.DISMISS_VOICE_ERROR, false, false, true, true));
    }

    @Test public void escapeDismissesVoiceErrorBannerAndRespectsPanelAndActiveStatePriority() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        Context directError = new Context(
                DIRECT_POLICY, false, false, false, false, 0, false, false, false, false, false, false, true, true);
        Context directClear = new Context(
                DIRECT_POLICY, false, false, false, false, 0, false, false, false, false, false, false, true, false);
        Context blockedError = new Context(
                CHINESE_POLICY, false, true, false, false, 0, false, false, false, false, false, false, true, true);
        Context blockedClear = new Context(
                CHINESE_POLICY, false, true, false, false, 0, false, false, false, false, false, false, true, false);

        // Idle Escape dismisses a visible voice error across Chinese, English, directOnly, and rimeBlocked states,
        // consuming key repeats and the matching key-up before allowing subsequent Escape to pass through.
        Context[] errorContexts = {
                chineseIdle(false, true),
                englishIdle(false, true),
                directError,
                blockedError
        };
        Context[] clearedContexts = {
                chineseIdle(false, false),
                englishIdle(false, false),
                directClear,
                blockedClear
        };
        for (int i = 0; i < errorContexts.length; i++) {
            Context errCtx = errorContexts[i];
            Context clearCtx = clearedContexts[i];
            assertEquals(ActionType.DISMISS_VOICE_ERROR,
                    router.onKeyDown(errCtx, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());
            assertEquals(ActionType.CONSUME,
                    router.onKeyDown(clearCtx, KeyEvent.KEYCODE_ESCAPE, 0, 0, 1).type());
            assertEquals(ActionType.CONSUME,
                    router.onKeyUp(clearCtx, KeyEvent.KEYCODE_ESCAPE, 0).type());
            assertEquals(ActionType.PASS_THROUGH,
                    router.onKeyUp(clearCtx, KeyEvent.KEYCODE_ESCAPE, 0).type());
            assertEquals(ActionType.PASS_THROUGH,
                    router.onKeyDown(clearCtx, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());
            assertEquals(ActionType.PASS_THROUGH,
                    router.onKeyUp(clearCtx, KeyEvent.KEYCODE_ESCAPE, 0).type());
        }

        // Open panel takes priority over voice error: first Escape closes the panel, repeat is consumed,
        // and a fresh Escape after release dismisses the voice error banner.
        Context panelAndError = chineseIdle(true, true);
        Context errorOnly = chineseIdle(false, true);
        assertEquals(ActionType.DISMISS_PANEL,
                router.onKeyDown(panelAndError, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());
        assertEquals(ActionType.CONSUME,
                router.onKeyDown(errorOnly, KeyEvent.KEYCODE_ESCAPE, 0, 0, 1).type());
        assertEquals(ActionType.CONSUME,
                router.onKeyUp(errorOnly, KeyEvent.KEYCODE_ESCAPE, 0).type());
        assertEquals(ActionType.DISMISS_VOICE_ERROR,
                router.onKeyDown(errorOnly, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());
        assertEquals(ActionType.CONSUME,
                router.onKeyDown(chineseIdle(false, false), KeyEvent.KEYCODE_ESCAPE, 0, 0, 1).type());
        assertEquals(ActionType.CONSUME,
                router.onKeyUp(chineseIdle(false, false), KeyEvent.KEYCODE_ESCAPE, 0).type());

        // Active recording, pending retry, composition, and transcript retain their Escape actions even if hasVoiceError=true.
        Context pendingWithError = new Context(
                CHINESE_POLICY, true, false, false, true, 0, true, false, false, false, false, false, true, true);
        Context[] activeWithError = {
                dictationRecording(true, false, true),
                pendingWithError,
                chineseComposing(4, false, true, true),
                dictationDraft(true, false, true)
        };
        ActionType[] expectedActiveActions = {
                ActionType.CANCEL_VOICE,
                ActionType.RESET,
                ActionType.RESET,
                ActionType.CANCEL_VOICE
        };
        for (int i = 0; i < activeWithError.length; i++) {
            Context ctx = activeWithError[i];
            assertEquals(expectedActiveActions[i],
                    router.onKeyDown(ctx, KeyEvent.KEYCODE_ESCAPE, 0, 0, 0).type());
            assertEquals(ActionType.CONSUME,
                    router.onKeyUp(ctx, KeyEvent.KEYCODE_ESCAPE, 0).type());
        }

        // Shortcut modifiers ahead of Escape still pass through when hasVoiceError=true.
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(errorOnly, KeyEvent.KEYCODE_ESCAPE, 0, KeyEvent.META_CTRL_ON, 0).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(errorOnly, KeyEvent.KEYCODE_ESCAPE, 0, KeyEvent.META_ALT_ON, 0).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(errorOnly, KeyEvent.KEYCODE_ESCAPE, 0, KeyEvent.META_META_ON, 0).type());

        // Pressing Shift then Escape dismisses voice error and clears pending Shift so releasing Shift does not toggle language.
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyDown(errorOnly, KeyEvent.KEYCODE_SHIFT_LEFT, 0, KeyEvent.META_SHIFT_ON, 0).type());
        assertEquals(ActionType.DISMISS_VOICE_ERROR,
                router.onKeyDown(errorOnly, KeyEvent.KEYCODE_ESCAPE, 0, KeyEvent.META_SHIFT_ON, 0).type());
        assertEquals(ActionType.CONSUME,
                router.onKeyUp(chineseIdle(false, false), KeyEvent.KEYCODE_ESCAPE, KeyEvent.META_SHIFT_ON).type());
        assertEquals(ActionType.PASS_THROUGH,
                router.onKeyUp(chineseIdle(false, false), KeyEvent.KEYCODE_SHIFT_LEFT, 0).type());
    }

    @Test public void passthroughVoiceErrorDismissalFiltersModifiersShortcutsAndNavKeys() {
        HardwareKeyRouter router = new HardwareKeyRouter();
        Context englishError = englishIdle(false, true);

        // Regular passthrough typing keys (letters, digits, Space, Enter, Backspace, Forward Delete) pass through
        // and satisfy shouldDismissPanelOnPassthrough so JizhuInputMethodService dismisses the voice error banner.
        assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(englishError, KeyEvent.KEYCODE_A, 'a', 0, 0).type());
        assertTrue(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_A, 'a', 0));
        assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(englishError, KeyEvent.KEYCODE_5, '5', 0, 0).type());
        assertTrue(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_5, '5', 0));
        assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(englishError, KeyEvent.KEYCODE_SPACE, ' ', 0, 0).type());
        assertTrue(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_SPACE, ' ', 0));
        assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(englishError, KeyEvent.KEYCODE_DEL, 0, 0, 0).type());
        assertTrue(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_DEL, 0, 0));

        // Pure modifier keys, shortcut chords, navigation keys, and volume/system keys pass through without dismissing.
        int[] nonDismissingKeys = {
                KeyEvent.KEYCODE_SHIFT_LEFT,
                KeyEvent.KEYCODE_CTRL_LEFT,
                KeyEvent.KEYCODE_ALT_LEFT,
                KeyEvent.KEYCODE_META_LEFT,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_PAGE_UP,
                KeyEvent.KEYCODE_PAGE_DOWN,
                KeyEvent.KEYCODE_TAB,
                KeyEvent.KEYCODE_VOLUME_UP,
                KeyEvent.KEYCODE_VOLUME_DOWN,
                KeyEvent.KEYCODE_VOLUME_MUTE
        };
        for (int keyCode : nonDismissingKeys) {
            assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(englishError, keyCode, 0, 0, 0).type());
            assertFalse("Key should not dismiss voice error on passthrough: " + keyCode,
                    HardwareKeyRouter.shouldDismissPanelOnPassthrough(keyCode, 0, 0));
        }

        int[] shortcutMetas = {
                KeyEvent.META_CTRL_ON,
                KeyEvent.META_ALT_ON,
                KeyEvent.META_META_ON
        };
        for (int meta : shortcutMetas) {
            assertEquals(ActionType.PASS_THROUGH, router.onKeyDown(englishError, KeyEvent.KEYCODE_A, 'a', meta, 0).type());
            assertFalse(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_A, 'a', meta));
        }
    }

    @Test public void shouldDismissPanelOnPassthroughClassifiesTypingAndControlKeys() {
        // Printable ASCII, digits, punctuation, non-ASCII, and Shift-modified printable keys dismiss the panel.
        assertTrue(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_A, 'a', 0));
        assertTrue(HardwareKeyRouter.shouldDismissPanelOnPassthrough(
                KeyEvent.KEYCODE_A, 'A', KeyEvent.META_SHIFT_ON));
        assertTrue(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_5, '5', 0));
        assertTrue(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_SLASH, '/', 0));
        assertTrue(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_AT, '@', KeyEvent.META_SHIFT_ON));
        assertTrue(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_UNKNOWN, 'é', 0));

        // Space, Enter, Numpad Enter, Backspace, and Forward Delete dismiss the panel (including with Shift).
        int[] editingKeyCodes = {
                KeyEvent.KEYCODE_SPACE,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_DEL,
                KeyEvent.KEYCODE_FORWARD_DEL
        };
        for (int keyCode : editingKeyCodes) {
            assertTrue("Expected passthrough dismissal for keyCode " + keyCode,
                    HardwareKeyRouter.shouldDismissPanelOnPassthrough(keyCode, 0, 0));
            assertTrue("Expected passthrough dismissal with Shift for keyCode " + keyCode,
                    HardwareKeyRouter.shouldDismissPanelOnPassthrough(keyCode, 0, KeyEvent.META_SHIFT_ON));
        }
        assertTrue(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_SPACE, ' ', 0));
        assertTrue(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_ENTER, '\n', 0));

        // Shortcut chords keep the panel open even on printable or editing keys.
        int[] shortcutMetas = {
                KeyEvent.META_CTRL_ON,
                KeyEvent.META_ALT_ON,
                KeyEvent.META_META_ON,
                KeyEvent.META_CTRL_ON | KeyEvent.META_SHIFT_ON
        };
        for (int meta : shortcutMetas) {
            assertFalse(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_A, 'a', meta));
            assertFalse(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_SPACE, ' ', meta));
            assertFalse(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_ENTER, '\n', meta));
            assertFalse(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_DEL, 0, meta));
            assertFalse(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_FORWARD_DEL, 0, meta));
        }

        // Pure modifier keys keep the panel open.
        int[] modifierKeyCodes = {
                KeyEvent.KEYCODE_SHIFT_LEFT,
                KeyEvent.KEYCODE_SHIFT_RIGHT,
                KeyEvent.KEYCODE_CTRL_LEFT,
                KeyEvent.KEYCODE_CTRL_RIGHT,
                KeyEvent.KEYCODE_ALT_LEFT,
                KeyEvent.KEYCODE_ALT_RIGHT,
                KeyEvent.KEYCODE_META_LEFT,
                KeyEvent.KEYCODE_META_RIGHT,
                KeyEvent.KEYCODE_SYM,
                KeyEvent.KEYCODE_FUNCTION
        };
        for (int keyCode : modifierKeyCodes) {
            assertFalse("Expected modifier key to keep panel open: " + keyCode,
                    HardwareKeyRouter.shouldDismissPanelOnPassthrough(keyCode, 0, 0));
            assertFalse("Expected shifted modifier key to keep panel open: " + keyCode,
                    HardwareKeyRouter.shouldDismissPanelOnPassthrough(keyCode, 0, KeyEvent.META_SHIFT_ON));
        }

        // Combining accent dead keys keep the panel open until a printable character arrives.
        assertFalse(HardwareKeyRouter.shouldDismissPanelOnPassthrough(
                KeyEvent.KEYCODE_GRAVE, KeyCharacterMap.COMBINING_ACCENT | '`', 0));
        assertFalse(HardwareKeyRouter.shouldDismissPanelOnPassthrough(
                KeyEvent.KEYCODE_6, KeyCharacterMap.COMBINING_ACCENT | '^', KeyEvent.META_SHIFT_ON));

        // Navigation keys (including Tab with control char '\t') keep the panel open.
        int[] navKeyCodes = {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_MOVE_HOME,
                KeyEvent.KEYCODE_MOVE_END,
                KeyEvent.KEYCODE_PAGE_UP,
                KeyEvent.KEYCODE_PAGE_DOWN,
                KeyEvent.KEYCODE_TAB
        };
        for (int keyCode : navKeyCodes) {
            assertFalse("Expected navigation key to keep panel open: " + keyCode,
                    HardwareKeyRouter.shouldDismissPanelOnPassthrough(keyCode, 0, 0));
        }
        assertFalse(HardwareKeyRouter.shouldDismissPanelOnPassthrough(KeyEvent.KEYCODE_TAB, '\t', 0));

        // Volume, media, Back, lock, and Escape keys keep the panel open on passthrough.
        int[] systemKeyCodes = {
                KeyEvent.KEYCODE_VOLUME_UP,
                KeyEvent.KEYCODE_VOLUME_DOWN,
                KeyEvent.KEYCODE_VOLUME_MUTE,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_BACK,
                KeyEvent.KEYCODE_CAPS_LOCK,
                KeyEvent.KEYCODE_ESCAPE
        };
        for (int keyCode : systemKeyCodes) {
            assertFalse("Expected system/media key to keep panel open: " + keyCode,
                    HardwareKeyRouter.shouldDismissPanelOnPassthrough(keyCode, 0, 0));
        }
    }

    @Test public void idlePassthroughTracksDecimalsAndPairedQuotesAcrossDigitsSpacesEntersAndBackspaces() {
        PassthroughSession decimalSession = new PassthroughSession();
        assertEquals(ActionType.PASS_THROUGH, decimalSession.keyDown(KeyEvent.KEYCODE_3, '3', 0));
        assertTrue(decimalSession.lastOwnEdit);
        assertTrue(decimalSession.decimalPeriod.isAfterDigit());
        assertEquals(ActionType.PASS_THROUGH, decimalSession.keyDown(KeyEvent.KEYCODE_PERIOD, '.', 0));
        assertTrue(decimalSession.lastOwnEdit);
        assertFalse(decimalSession.decimalPeriod.isAfterDigit());
        assertEquals(ActionType.PASS_THROUGH, decimalSession.keyDown(KeyEvent.KEYCODE_1, '1', 0));
        assertTrue(decimalSession.lastOwnEdit);
        assertEquals(ActionType.PASS_THROUGH, decimalSession.keyDown(KeyEvent.KEYCODE_4, '4', 0));
        assertTrue(decimalSession.lastOwnEdit);
        assertEquals("3.14", decimalSession.text());

        // Paired double and single smart quotes around digits, spaces, enters, and backspaces.
        PassthroughSession digitsQuotes = new PassthroughSession();
        assertEquals(ActionType.PUNCTUATION, digitsQuotes.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON));
        assertTrue(digitsQuotes.lastOwnEdit);
        digitsQuotes.keyDown(KeyEvent.KEYCODE_2, '2', 0);
        digitsQuotes.keyDown(KeyEvent.KEYCODE_0, '0', 0);
        digitsQuotes.keyDown(KeyEvent.KEYCODE_2, '2', 0);
        digitsQuotes.keyDown(KeyEvent.KEYCODE_9, '9', 0);
        digitsQuotes.keyDown(KeyEvent.KEYCODE_DEL, 0, 0);
        assertTrue(digitsQuotes.lastOwnEdit);
        digitsQuotes.keyDown(KeyEvent.KEYCODE_6, '6', 0);
        assertTrue(digitsQuotes.lastOwnEdit);
        assertEquals(ActionType.PUNCTUATION, digitsQuotes.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON));
        assertTrue(digitsQuotes.lastOwnEdit);
        assertEquals("“2026”", digitsQuotes.text());

        // Single quotes around space-separated words and enters (both KEYCODE_ENTER and KEYCODE_NUMPAD_ENTER).
        PassthroughSession wordsAndEnters = new PassthroughSession();
        wordsAndEnters.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON);
        wordsAndEnters.commitWord("hello");
        assertEquals(ActionType.PASS_THROUGH, wordsAndEnters.keyDown(KeyEvent.KEYCODE_SPACE, ' ', 0));
        assertTrue(wordsAndEnters.lastOwnEdit);
        wordsAndEnters.commitWord("world");
        wordsAndEnters.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON);
        assertEquals("“hello world”", wordsAndEnters.text());

        PassthroughSession enterQuotes = new PassthroughSession();
        enterQuotes.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '\'', 0);
        enterQuotes.keyDown(KeyEvent.KEYCODE_1, '1', 0);
        assertEquals(ActionType.PASS_THROUGH, enterQuotes.keyDown(KeyEvent.KEYCODE_ENTER, '\n', 0));
        assertTrue(enterQuotes.lastOwnEdit);
        assertFalse(enterQuotes.decimalPeriod.isAfterDigit());
        assertEquals(ActionType.PASS_THROUGH, enterQuotes.keyDown(KeyEvent.KEYCODE_NUMPAD_ENTER, '\n', 0));
        assertTrue(enterQuotes.lastOwnEdit);
        enterQuotes.keyDown(KeyEvent.KEYCODE_2, '2', 0);
        enterQuotes.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '\'', 0);
        assertEquals("‘1\n\n2’", enterQuotes.text());

        // Supplementary Unicode printable character (2 UTF-16 code units) advances SelectionTracker by charCount(cp).
        PassthroughSession supplementary = new PassthroughSession();
        supplementary.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON);
        assertEquals(ActionType.PASS_THROUGH, supplementary.keyDown(KeyEvent.KEYCODE_UNKNOWN, 0x1F600, 0));
        assertTrue(supplementary.lastOwnEdit);
        supplementary.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON);
        assertEquals("“\uD83D\uDE00”", supplementary.text());
    }

    @Test public void idlePassthroughBackspaceRecoversAfterDigitAndRespectsContextReadGuard() {
        // "3a" + hardware Backspace -> ownEdit == true, afterDigit == true, next '.' stays ASCII '.'.
        PassthroughSession session = new PassthroughSession();
        session.keyDown(KeyEvent.KEYCODE_3, '3', 0);
        session.commitWord("a");
        assertFalse(session.decimalPeriod.isAfterDigit());

        assertEquals(ActionType.PASS_THROUGH, session.keyDown(KeyEvent.KEYCODE_DEL, 0, 0));
        assertTrue(session.lastOwnEdit);
        assertTrue(session.decimalPeriod.isAfterDigit());
        assertEquals(ActionType.PASS_THROUGH, session.keyDown(KeyEvent.KEYCODE_PERIOD, '.', 0));
        assertTrue(session.lastOwnEdit);
        assertEquals("3.", session.text());

        // Rapid multi-backspace ("3ab" -> two DEL keydowns before selection callbacks) reconciles on final update.
        PassthroughSession rapid = new PassthroughSession();
        rapid.keyDown(KeyEvent.KEYCODE_3, '3', 0);
        rapid.commitWord("ab");
        assertFalse(rapid.decimalPeriod.isAfterDigit());
        assertEquals(ActionType.PASS_THROUGH, rapid.keyDownNoSelectionCallback(KeyEvent.KEYCODE_DEL, 0, 0));
        assertEquals(ActionType.PASS_THROUGH, rapid.keyDownNoSelectionCallback(KeyEvent.KEYCODE_DEL, 0, 0));
        rapid.applyEditorDeleteAndNotify();
        assertTrue(rapid.lastOwnEdit);
        assertFalse(rapid.decimalPeriod.isAfterDigit());
        rapid.applyEditorDeleteAndNotify();
        assertTrue(rapid.lastOwnEdit);
        assertTrue(rapid.decimalPeriod.isAfterDigit());
        assertEquals(ActionType.PASS_THROUGH, rapid.keyDown(KeyEvent.KEYCODE_PERIOD, '.', 0));
        assertEquals("3.", rapid.text());

        // Restricted/noLearning field never invokes textBeforeCursor while still tracking ownEdit for quotes.
        PassthroughSession restricted = new PassthroughSession();
        restricted.allowContextRead = false;
        restricted.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON);
        restricted.keyDown(KeyEvent.KEYCODE_3, '3', 0);
        restricted.commitWord("a");
        assertEquals(ActionType.PASS_THROUGH, restricted.keyDown(KeyEvent.KEYCODE_DEL, 0, 0));
        assertTrue(restricted.lastOwnEdit);
        assertFalse(restricted.decimalPeriod.isAfterDigit());
        assertEquals(0, restricted.contextReads);
        assertEquals(ActionType.PUNCTUATION, restricted.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON));
        assertEquals("“3”", restricted.text());
    }

    @Test public void externalCursorJumpsShortcutsAndNonChineseModesRemainUntrackedAndResetState() {
        // Arrow key navigation produces ownEdit == false and resets quotes + afterDigit.
        PassthroughSession arrows = new PassthroughSession();
        arrows.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON);
        arrows.keyDown(KeyEvent.KEYCODE_3, '3', 0);
        assertTrue(arrows.decimalPeriod.isAfterDigit());
        assertEquals(ActionType.PASS_THROUGH, arrows.keyDown(KeyEvent.KEYCODE_DPAD_LEFT, 0, 0));
        assertFalse(arrows.selection.hasPending());
        arrows.externalMoveCursor(0);
        assertFalse(arrows.lastOwnEdit);
        assertFalse(arrows.decimalPeriod.isAfterDigit());
        // Quotes were reset, so the next '"' emits opening '“' and '.' emits '。'.
        assertEquals(ActionType.PUNCTUATION, arrows.keyDown(KeyEvent.KEYCODE_PERIOD, '.', 0));
        assertEquals("。", arrows.lastActionText);
        assertEquals(ActionType.PUNCTUATION, arrows.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON));
        assertEquals("“", arrows.lastActionText);

        // Shortcut chords (Ctrl, Alt, Meta) never enqueue expected edits in SelectionTracker.
        for (int meta : new int[]{KeyEvent.META_CTRL_ON, KeyEvent.META_ALT_ON, KeyEvent.META_META_ON}) {
            PassthroughSession shortcut = new PassthroughSession();
            shortcut.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON);
            shortcut.keyDown(KeyEvent.KEYCODE_3, '3', 0);
            assertEquals(ActionType.PASS_THROUGH, shortcut.keyDownNoSelectionCallback(KeyEvent.KEYCODE_DEL, 0, meta));
            assertFalse(shortcut.selection.hasPending());
            assertEquals(ActionType.PASS_THROUGH, shortcut.keyDownNoSelectionCallback(KeyEvent.KEYCODE_A, 'a', meta));
            assertFalse(shortcut.selection.hasPending());
            shortcut.externalMoveCursor(0);
            assertFalse(shortcut.lastOwnEdit);
            assertFalse(shortcut.decimalPeriod.isAfterDigit());
            assertEquals(ActionType.PUNCTUATION,
                    shortcut.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON));
            assertEquals("“", shortcut.lastActionText);
        }

        // Editor tap elsewhere and non-empty selection both produce ownEdit == false and reset state.
        PassthroughSession tap = new PassthroughSession();
        tap.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON);
        tap.keyDown(KeyEvent.KEYCODE_5, '5', 0);
        tap.externalMoveCursor(0);
        assertFalse(tap.lastOwnEdit);
        assertFalse(tap.decimalPeriod.isAfterDigit());
        assertEquals(ActionType.PUNCTUATION, tap.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON));
        assertEquals("“", tap.lastActionText);

        // Direct-only and English-mode passthrough keys leave SelectionTracker untracked.
        PassthroughSession english = new PassthroughSession();
        english.chinese = false;
        assertEquals(ActionType.PASS_THROUGH, english.keyDownNoSelectionCallback(KeyEvent.KEYCODE_3, '3', 0));
        assertFalse(english.selection.hasPending());

        PassthroughSession direct = new PassthroughSession();
        direct.policy = DIRECT_POLICY;
        direct.chinese = false;
        assertEquals(ActionType.PASS_THROUGH, direct.keyDownNoSelectionCallback(KeyEvent.KEYCODE_3, '3', 0));
        assertFalse(direct.selection.hasPending());
    }

    @Test public void hardwareBackspaceOnSelectionPreservesOwnEditQuotesAndDecimalPeriod() {
        // Deleting selected "abc" after "1" preserves ownEdit and immediately restores decimal '.' state.
        PassthroughSession afterDigit = new PassthroughSession();
        afterDigit.keyDown(KeyEvent.KEYCODE_1, '1', 0);
        afterDigit.commitWord("abc");
        afterDigit.select(1, 4);
        assertFalse(afterDigit.lastOwnEdit);
        assertFalse(afterDigit.decimalPeriod.isAfterDigit());

        assertEquals(ActionType.PASS_THROUGH, afterDigit.keyDownNoSelectionCallback(KeyEvent.KEYCODE_DEL, 0, 0));
        // Even before onUpdateSelection arrives, replacingSelection predicts afterDigit from "1".
        assertTrue(afterDigit.decimalPeriod.isAfterDigit());
        afterDigit.applyEditorDeleteAndNotify();
        assertTrue(afterDigit.lastOwnEdit);
        assertTrue(afterDigit.decimalPeriod.isAfterDigit());
        assertEquals(ActionType.PASS_THROUGH, afterDigit.keyDown(KeyEvent.KEYCODE_PERIOD, '.', 0));
        assertTrue(afterDigit.lastOwnEdit);
        assertEquals("1.", afterDigit.text());

        // Fast retype after hardware KEYCODE_DEL on selection [0, 5]: delayed callback preserves quote parity.
        PassthroughSession atZero = new PassthroughSession();
        atZero.commitWord("hello");
        atZero.select(0, 5);
        assertFalse(atZero.lastOwnEdit);
        assertEquals(ActionType.PASS_THROUGH, atZero.keyDownNoSelectionCallback(KeyEvent.KEYCODE_DEL, 0, 0));
        assertFalse(atZero.decimalPeriod.isAfterDigit());
        // User immediately types opening quote before the delayed DEL selection callback arrives.
        assertEquals(ActionType.PUNCTUATION,
                atZero.keyDownNoSelectionCallback(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON));
        assertEquals("“", atZero.lastActionText);
        atZero.selection.onCommit(1);
        atZero.decimalPeriod.onCommit(true, "“", false);
        // Host editor processes DEL (0,5 -> 0,0) then commit "“" (0,0 -> 1,1).
        atZero.applyEditorDeleteAndNotify();
        assertTrue(atZero.lastOwnEdit);
        atZero.applyEditorInsertAndNotify("“");
        assertTrue(atZero.lastOwnEdit);
        // Quote parity was NOT reset by the delayed DEL callback, so the next '"' closes with '”'.
        assertEquals(ActionType.PUNCTUATION, atZero.keyDown(KeyEvent.KEYCODE_APOSTROPHE, '"', KeyEvent.META_SHIFT_ON));
        assertEquals("”", atZero.lastActionText);
        assertEquals("“”", atZero.text());

        // Restricted/noLearning field deletes selection with ownEdit == true without reading editor context.
        PassthroughSession restricted = new PassthroughSession();
        restricted.allowContextRead = false;
        restricted.keyDown(KeyEvent.KEYCODE_1, '1', 0);
        restricted.commitWord("abc");
        restricted.select(1, 4);
        assertEquals(ActionType.PASS_THROUGH, restricted.keyDown(KeyEvent.KEYCODE_DEL, 0, 0));
        assertTrue(restricted.lastOwnEdit);
        assertFalse(restricted.decimalPeriod.isAfterDigit());
        assertEquals(0, restricted.contextReads);
        assertEquals("1", restricted.text());
    }

    /** Simulates JizhuInputMethodService idle hardware key handling + host editor onUpdateSelection callbacks. */
    private static final class PassthroughSession {
        final HardwareKeyRouter router = new HardwareKeyRouter();
        final SelectionTracker selection = new SelectionTracker();
        final SelectionTracker.DecimalPeriodState decimalPeriod = new SelectionTracker.DecimalPeriodState();
        final StringBuilder editor = new StringBuilder();
        InputPolicy policy = CHINESE_POLICY;
        boolean chinese = true;
        boolean allowContextRead = true;
        int cursor = 0;
        int selectionEnd = 0;
        int contextReads = 0;
        boolean lastOwnEdit;
        String lastActionText = "";

        PassthroughSession() {
            selection.reset(0, 0);
        }

        String text() {
            return editor.toString();
        }

        void commitWord(String word) {
            int oldStart = cursor;
            int oldEnd = selectionEnd;
            int lo = Math.min(cursor, selectionEnd);
            int hi = Math.max(cursor, selectionEnd);
            editor.replace(lo, hi, word);
            cursor = lo + word.length();
            selectionEnd = cursor;
            selection.onCommit(word.length());
            decimalPeriod.onCommit(chinese, word, false);
            notifySelection(oldStart, oldEnd, cursor, selectionEnd);
        }

        ActionType keyDownNoSelectionCallback(int keyCode, int unicodeChar, int metaState) {
            Context ctx = new Context(
                    policy, chinese, false, false, false, 0, chinese, decimalPeriod.isAfterDigit(),
                    false, false, false, false, true, false);
            Action action = router.onKeyDown(ctx, keyCode, unicodeChar, metaState, 0);
            lastActionText = action.text();
            if (action.type() == ActionType.PASS_THROUGH) {
                if (chinese && !policy.directOnly()) {
                    JizhuInputMethodService.trackIdlePassthrough(
                            selection,
                            decimalPeriod,
                            keyCode,
                            unicodeChar,
                            metaState,
                            allowContextRead,
                            allowContextRead ? this::readBeforeCursorForBackspace : null);
                }
            }
            return action.type();
        }

        ActionType keyDown(int keyCode, int unicodeChar, int metaState) {
            ActionType type = keyDownNoSelectionCallback(keyCode, unicodeChar, metaState);
            if (type == ActionType.PUNCTUATION) {
                commitWord(lastActionText);
            } else if (type == ActionType.PASS_THROUGH && !HardwareKeyRouter.hasShortcutModifier(metaState)) {
                if (keyCode == KeyEvent.KEYCODE_DEL) {
                    applyEditorDeleteAndNotify();
                } else if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                    applyEditorInsertAndNotify("\n");
                } else if (keyCode == KeyEvent.KEYCODE_SPACE) {
                    applyEditorInsertAndNotify(" ");
                } else if (HardwareKeyRouter.isPrintableChar(unicodeChar)) {
                    applyEditorInsertAndNotify(new String(Character.toChars(unicodeChar)));
                }
            }
            return type;
        }

        void applyEditorInsertAndNotify(String text) {
            int oldStart = cursor;
            int oldEnd = selectionEnd;
            int lo = Math.min(cursor, selectionEnd);
            int hi = Math.max(cursor, selectionEnd);
            editor.replace(lo, hi, text);
            cursor = lo + text.length();
            selectionEnd = cursor;
            notifySelection(oldStart, oldEnd, cursor, selectionEnd);
        }

        void applyEditorDeleteAndNotify() {
            int oldStart = cursor;
            int oldEnd = selectionEnd;
            if (cursor != selectionEnd) {
                int lo = Math.min(cursor, selectionEnd);
                int hi = Math.max(cursor, selectionEnd);
                editor.delete(lo, hi);
                cursor = lo;
                selectionEnd = lo;
                notifySelection(oldStart, oldEnd, cursor, selectionEnd);
                return;
            }
            if (cursor <= 0) return;
            int start = SelectionTracker.previousGraphemeStart(editor, cursor);
            editor.delete(start, cursor);
            cursor = start;
            selectionEnd = start;
            notifySelection(oldStart, oldEnd, cursor, selectionEnd);
        }

        void select(int start, int end) {
            int oldStart = cursor;
            int oldEnd = selectionEnd;
            cursor = start;
            selectionEnd = end;
            notifySelection(oldStart, oldEnd, cursor, selectionEnd);
        }

        void externalMoveCursor(int newCursor) {
            select(newCursor, newCursor);
        }

        private void notifySelection(int oldStart, int oldEnd, int start, int end) {
            if (start == oldStart && end == oldEnd) return;
            boolean ownEdit = selection.onUpdateSelection(oldStart, oldEnd, start, end);
            lastOwnEdit = ownEdit;
            if (!policy.directOnly() && !ownEdit) {
                decimalPeriod.reset();
                router.resetQuotes();
            } else if (ownEdit && start == end) {
                decimalPeriod.onOwnSelectionUpdate(
                        allowContextRead,
                        allowContextRead ? this::readOneCharBeforeCursor : null,
                        selection.hasPending());
            }
        }

        private CharSequence readBeforeCursorForBackspace() {
            contextReads++;
            int pos = Math.min(cursor, selectionEnd);
            int from = Math.max(0, pos - SelectionTracker.KEY_BACKSPACE_MAX);
            return editor.subSequence(from, pos);
        }

        private CharSequence readOneCharBeforeCursor() {
            contextReads++;
            int pos = Math.min(cursor, selectionEnd);
            int from = Math.max(0, pos - 1);
            return editor.subSequence(from, pos);
        }
    }

    /** Mirrors AOSP InputMethodService.onShowInputRequested when evaluating hard-keyboard implicit requests. */
    private static boolean simulateAospSuperOnShowInputRequested(int flags, boolean configChange,
                                                                 boolean hardwareKeyboardActive,
                                                                 boolean showVirtualKeyboardSetting,
                                                                 boolean evaluateInputViewShown) {
        if (!evaluateInputViewShown) return false;
        if ((flags & InputMethod.SHOW_EXPLICIT) == 0 && !configChange
                && hardwareKeyboardActive && !showVirtualKeyboardSetting) {
            return false;
        }
        return true;
    }
}
