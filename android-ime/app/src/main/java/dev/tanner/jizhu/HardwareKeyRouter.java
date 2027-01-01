package dev.tanner.jizhu;

import android.content.res.Configuration;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.inputmethod.InputMethod;

import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Pure-Java hardware key router and collapsed-view policy for physical keyboards. */
final class HardwareKeyRouter {
    private static final int SYSTEM_SHORTCUT_META_MASK =
            KeyEvent.META_ALT_ON | KeyEvent.META_META_ON;
    private static final int SHORTCUT_META_MASK =
            KeyEvent.META_CTRL_ON | SYSTEM_SHORTCUT_META_MASK;

    enum ActionType {
        PASS_THROUGH,
        CONSUME,
        DISMISS_PANEL,
        STEP,
        PRESS_SPACE,
        PUNCTUATION,
        FLUSH_RAW,
        BACKSPACE,
        ENTER,
        RESET,
        SWITCH_LANGUAGE,
        FINISH_RECORDING,
        CONFIRM_VOICE,
        CANCEL_VOICE,
        REPLACE_DRAFT,
        MOVE_DRAFT_CURSOR,
        FORWARD_DELETE_DRAFT,
        DRAFT_SELECT_ALL,
        DRAFT_COPY,
        DRAFT_CUT,
        DRAFT_PASTE,
        DRAFT_DELETE_WORD_BACKWARD,
        DRAFT_DELETE_WORD_FORWARD,
        DRAFT_MOVE_WORD_BACKWARD,
        DRAFT_MOVE_WORD_FORWARD
    }

    record Action(ActionType type, int key, int index, String text) {
        static Action passThrough() { return new Action(ActionType.PASS_THROUGH, 0, -1, ""); }
        static Action consume() { return new Action(ActionType.CONSUME, 0, -1, ""); }
        static Action dismissPanel() { return new Action(ActionType.DISMISS_PANEL, 0, -1, ""); }
        static Action step(int key, int index) { return new Action(ActionType.STEP, key, index, ""); }
        static Action pressSpace() { return new Action(ActionType.PRESS_SPACE, 0, -1, ""); }
        static Action punctuation(String text) { return new Action(ActionType.PUNCTUATION, 0, -1, text); }
        static Action flushRaw() { return new Action(ActionType.FLUSH_RAW, 0, -1, ""); }
        static Action backspace() { return new Action(ActionType.BACKSPACE, 0, -1, ""); }
        static Action enter() { return new Action(ActionType.ENTER, 0, -1, ""); }
        static Action reset() { return new Action(ActionType.RESET, 0, -1, ""); }
        static Action switchLanguage() { return new Action(ActionType.SWITCH_LANGUAGE, 0, -1, ""); }
        static Action finishRecording() { return new Action(ActionType.FINISH_RECORDING, 0, -1, ""); }
        static Action confirmVoice() { return new Action(ActionType.CONFIRM_VOICE, 0, -1, ""); }
        static Action cancelVoice() { return new Action(ActionType.CANCEL_VOICE, 0, -1, ""); }
        static Action replaceDraft(String text) { return new Action(ActionType.REPLACE_DRAFT, 0, -1, text); }
        static Action moveDraftCursor(int keyCode) { return new Action(ActionType.MOVE_DRAFT_CURSOR, keyCode, -1, ""); }
        static Action forwardDeleteDraft() { return new Action(ActionType.FORWARD_DELETE_DRAFT, 0, -1, ""); }
        static Action draftSelectAll() { return new Action(ActionType.DRAFT_SELECT_ALL, 0, -1, ""); }
        static Action draftCopy() { return new Action(ActionType.DRAFT_COPY, 0, -1, ""); }
        static Action draftCut() { return new Action(ActionType.DRAFT_CUT, 0, -1, ""); }
        static Action draftPaste() { return new Action(ActionType.DRAFT_PASTE, 0, -1, ""); }
        static Action draftDeleteWordBackward() { return new Action(ActionType.DRAFT_DELETE_WORD_BACKWARD, 0, -1, ""); }
        static Action draftDeleteWordForward() { return new Action(ActionType.DRAFT_DELETE_WORD_FORWARD, 0, -1, ""); }
        static Action draftMoveWordBackward() { return new Action(ActionType.DRAFT_MOVE_WORD_BACKWARD, 0, -1, ""); }
        static Action draftMoveWordForward() { return new Action(ActionType.DRAFT_MOVE_WORD_FORWARD, 0, -1, ""); }
    }

    record Context(
            InputPolicy policy,
            boolean chinese,
            boolean rimeBlocked,
            boolean composing,
            boolean hasPending,
            int candidateCount,
            boolean chineseMarks,
            boolean afterDigit,
            boolean hasRecording,
            boolean hasTranscript,
            boolean listening,
            boolean showingPanel,
            boolean engineReady
    ) {
        boolean directOnly() {
            return policy != null && policy.directOnly();
        }
    }

    private final Set<Integer> interceptedKeys = new HashSet<>();
    private int pendingShiftKeyCode;
    private boolean doubleQuoteOpen;
    private boolean singleQuoteOpen;
    private boolean softKeyboardRequested;
    private boolean pendingHardwareWindowReopen;

    void reset() {
        interceptedKeys.clear();
        pendingShiftKeyCode = 0;
        pendingHardwareWindowReopen = false;
        resetQuotes();
    }

    void resetQuotes() {
        doubleQuoteOpen = false;
        singleQuoteOpen = false;
    }

    boolean isSoftKeyboardRequested() {
        return softKeyboardRequested;
    }

    void clearSoftKeyboardRequest() {
        softKeyboardRequested = false;
        pendingHardwareWindowReopen = false;
    }

    boolean isPendingHardwareWindowReopen() {
        return pendingHardwareWindowReopen;
    }

    void clearPendingHardwareWindowReopen() {
        pendingHardwareWindowReopen = false;
    }

    static boolean isExplicitShowRequest(int flags, boolean configChange) {
        return !configChange
                && (flags & (InputMethod.SHOW_EXPLICIT | InputMethod.SHOW_FORCED)) != 0;
    }

    static boolean shouldResetSoftKeyboardRequest(boolean restarting, boolean sameField, boolean policyChanged) {
        return !restarting || !sameField || policyChanged;
    }

    boolean requestWindowReopenIfNeeded(ActionType actionType, boolean inputViewShown,
                                        boolean directOnly, boolean composing, boolean hasPending,
                                        Runnable requestShow) {
        if (pendingHardwareWindowReopen
                || !shouldRequestShowWindow(actionType, inputViewShown, directOnly, composing, hasPending)) {
            return false;
        }
        pendingHardwareWindowReopen = true;
        requestShow.run();
        return true;
    }

    boolean onShowInputRequested(int flags, boolean configChange,
                                 BooleanSupplier superCall, Runnable refreshView) {
        boolean hardwareReopen = pendingHardwareWindowReopen
                && !configChange
                && (flags & InputMethod.SHOW_FORCED) == 0;
        if (hardwareReopen) {
            pendingHardwareWindowReopen = false;
        }
        boolean explicit = !hardwareReopen && isExplicitShowRequest(flags, configChange);
        boolean previous = softKeyboardRequested;
        if (explicit) {
            softKeyboardRequested = true;
            pendingHardwareWindowReopen = false;
        }
        boolean shown = superCall.getAsBoolean();
        if (!shown) {
            softKeyboardRequested = previous;
            return false;
        }
        if (explicit) {
            refreshView.run();
        }
        return true;
    }

    static boolean isHardwareKeyboardActive(int hardKeyboardHidden) {
        return hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO;
    }

    static boolean shouldShowInputView(boolean hardwareKeyboardActive, boolean directOnly,
                                       boolean composing, boolean hasPending,
                                       boolean hasRecording, boolean hasTranscript,
                                       boolean softKeyboardRequested) {
        if (!hardwareKeyboardActive) return true;
        if (softKeyboardRequested) return true;
        return composing || hasPending || hasRecording || hasTranscript || !directOnly;
    }

    static boolean shouldCollapseSoftKeys(boolean hardwareKeyboardActive,
                                          boolean softKeyboardRequested,
                                          boolean showingPanel) {
        return showingPanel || (hardwareKeyboardActive && !softKeyboardRequested);
    }

    static boolean shouldRequestShowWindow(ActionType actionType, boolean inputViewShown,
                                           boolean directOnly, boolean composing, boolean hasPending) {
        if (actionType == null || inputViewShown || directOnly) return false;
        return switch (actionType) {
            case SWITCH_LANGUAGE -> true;
            case STEP, PRESS_SPACE, PUNCTUATION, FLUSH_RAW, BACKSPACE, ENTER -> composing || hasPending;
            case PASS_THROUGH, CONSUME, DISMISS_PANEL, RESET, FINISH_RECORDING, CONFIRM_VOICE,
                    CANCEL_VOICE, REPLACE_DRAFT, MOVE_DRAFT_CURSOR, FORWARD_DELETE_DRAFT,
                    DRAFT_SELECT_ALL, DRAFT_COPY, DRAFT_CUT,
                    DRAFT_PASTE, DRAFT_DELETE_WORD_BACKWARD, DRAFT_DELETE_WORD_FORWARD,
                    DRAFT_MOVE_WORD_BACKWARD, DRAFT_MOVE_WORD_FORWARD -> false;
        };
    }

    static boolean shouldDismissPanel(ActionType actionType) {
        if (actionType == null) return false;
        return switch (actionType) {
            case PASS_THROUGH, CONSUME -> false;
            case DISMISS_PANEL, STEP, PRESS_SPACE, PUNCTUATION, FLUSH_RAW, BACKSPACE, ENTER, RESET,
                    SWITCH_LANGUAGE, FINISH_RECORDING, CONFIRM_VOICE, CANCEL_VOICE, REPLACE_DRAFT,
                    MOVE_DRAFT_CURSOR, FORWARD_DELETE_DRAFT,
                    DRAFT_SELECT_ALL, DRAFT_COPY, DRAFT_CUT, DRAFT_PASTE,
                    DRAFT_DELETE_WORD_BACKWARD, DRAFT_DELETE_WORD_FORWARD,
                    DRAFT_MOVE_WORD_BACKWARD, DRAFT_MOVE_WORD_FORWARD -> true;
        };
    }

    static boolean shouldDismissPanelOnPassthrough(int keyCode, int unicodeChar, int metaState) {
        if (hasShortcutModifier(metaState) || isShiftKey(keyCode) || isNonShiftModifierKey(keyCode)) {
            return false;
        }
        return isPrintableChar(unicodeChar)
                || keyCode == KeyEvent.KEYCODE_SPACE
                || isEnterKey(keyCode)
                || keyCode == KeyEvent.KEYCODE_DEL
                || keyCode == KeyEvent.KEYCODE_FORWARD_DEL;
    }

    static boolean hasShortcutModifier(int metaState) {
        return (metaState & SHORTCUT_META_MASK) != 0;
    }

    static boolean isPrintableChar(int unicodeChar) {
        if (unicodeChar <= 0) return false;
        if ((unicodeChar & KeyCharacterMap.COMBINING_ACCENT) != 0) return false;
        return !Character.isISOControl(unicodeChar);
    }

    Action onKeyDown(Context ctx, int keyCode, int unicodeChar, int metaState, int repeatCount) {
        if (ctx == null) return Action.passThrough();
        if (hasShortcutModifier(metaState)) {
            pendingShiftKeyCode = 0;
            if ((metaState & SYSTEM_SHORTCUT_META_MASK) != 0) {
                return Action.passThrough();
            }
            if (isShiftKey(keyCode) || isNonShiftModifierKey(keyCode)) {
                return Action.passThrough();
            }
            if (ctx.directOnly() || ctx.rimeBlocked()) {
                return Action.passThrough();
            }
            return routeCtrlShortcutKeyDown(ctx, keyCode, (metaState & KeyEvent.META_SHIFT_ON) != 0);
        }
        if (isShiftKey(keyCode)) {
            if (!ctx.directOnly() && !ctx.rimeBlocked() && !ctx.hasRecording() && repeatCount == 0) {
                pendingShiftKeyCode = keyCode;
            } else {
                pendingShiftKeyCode = 0;
            }
            return Action.passThrough();
        }
        pendingShiftKeyCode = 0;
        if (isNonShiftModifierKey(keyCode)) {
            return Action.passThrough();
        }
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (repeatCount > 0 && interceptedKeys.contains(keyCode)) return Action.consume();
            if (ctx.showingPanel()) return intercept(keyCode, Action.dismissPanel());
        }
        if (ctx.directOnly() || ctx.rimeBlocked()) {
            return Action.passThrough();
        }

        boolean shiftPressed = (metaState & KeyEvent.META_SHIFT_ON) != 0;
        if (shiftPressed && keyCode == KeyEvent.KEYCODE_SPACE && !ctx.hasRecording()) {
            return intercept(keyCode, repeatCount == 0 ? Action.switchLanguage() : Action.consume());
        }

        if (ctx.hasRecording()) {
            return routeRecordingKeyDown(ctx, keyCode, unicodeChar);
        }
        if (ctx.hasPending()) {
            return routePendingKeyDown(ctx, keyCode, unicodeChar);
        }
        if (ctx.composing()) {
            return routeComposingKeyDown(ctx, keyCode, unicodeChar, shiftPressed);
        }
        if (ctx.hasTranscript()) {
            return routeTranscriptKeyDown(ctx, keyCode, unicodeChar);
        }
        return routeIdleKeyDown(ctx, keyCode, unicodeChar);
    }

    Action onKeyUp(Context ctx, int keyCode, int metaState) {
        if (interceptedKeys.remove(keyCode)) {
            return Action.consume();
        }
        if (pendingShiftKeyCode != 0 && keyCode == pendingShiftKeyCode) {
            pendingShiftKeyCode = 0;
            if (ctx != null && !ctx.directOnly() && !ctx.rimeBlocked()
                    && !ctx.hasRecording() && !hasShortcutModifier(metaState)) {
                return Action.switchLanguage();
            }
        }
        return Action.passThrough();
    }

    private Action routeCtrlShortcutKeyDown(Context ctx, int keyCode, boolean shiftPressed) {
        if (!isCtrlEditingShortcutKey(keyCode) && !isDraftCursorKey(keyCode)) {
            return Action.passThrough();
        }
        if (ctx.hasRecording() || ctx.hasPending() || ctx.composing()) {
            return intercept(keyCode, Action.consume());
        }
        if (ctx.hasTranscript()) {
            if (shiftPressed) {
                return intercept(keyCode, Action.consume());
            }
            return switch (keyCode) {
                case KeyEvent.KEYCODE_A -> intercept(keyCode, Action.draftSelectAll());
                case KeyEvent.KEYCODE_C -> intercept(keyCode, Action.draftCopy());
                case KeyEvent.KEYCODE_X -> intercept(keyCode, Action.draftCut());
                case KeyEvent.KEYCODE_V -> intercept(keyCode, Action.draftPaste());
                case KeyEvent.KEYCODE_DEL -> intercept(keyCode, Action.draftDeleteWordBackward());
                case KeyEvent.KEYCODE_FORWARD_DEL -> intercept(keyCode, Action.draftDeleteWordForward());
                case KeyEvent.KEYCODE_DPAD_LEFT -> intercept(keyCode, Action.draftMoveWordBackward());
                case KeyEvent.KEYCODE_DPAD_RIGHT -> intercept(keyCode, Action.draftMoveWordForward());
                case KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END ->
                        intercept(keyCode, Action.moveDraftCursor(keyCode));
                case KeyEvent.KEYCODE_Z, KeyEvent.KEYCODE_Y,
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN ->
                        intercept(keyCode, Action.consume());
                default -> Action.passThrough();
            };
        }
        return Action.passThrough();
    }

    private static boolean isCtrlEditingShortcutKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_A
                || keyCode == KeyEvent.KEYCODE_C
                || keyCode == KeyEvent.KEYCODE_X
                || keyCode == KeyEvent.KEYCODE_V
                || keyCode == KeyEvent.KEYCODE_Z
                || keyCode == KeyEvent.KEYCODE_Y
                || keyCode == KeyEvent.KEYCODE_DEL
                || keyCode == KeyEvent.KEYCODE_FORWARD_DEL;
    }

    private Action routeRecordingKeyDown(Context ctx, int keyCode, int unicodeChar) {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            return intercept(keyCode, Action.cancelVoice());
        }
        if (isEnterKey(keyCode)) {
            return intercept(keyCode, ctx.listening() ? Action.finishRecording() : Action.consume());
        }
        if (keyCode == KeyEvent.KEYCODE_SPACE || keyCode == KeyEvent.KEYCODE_DEL
                || isNavigationOrEditKey(keyCode) || isPrintableChar(unicodeChar)) {
            return intercept(keyCode, Action.consume());
        }
        return Action.passThrough();
    }

    private Action routePendingKeyDown(Context ctx, int keyCode, int unicodeChar) {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            return intercept(keyCode, Action.reset());
        }
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            return intercept(keyCode, Action.backspace());
        }
        if (isEnterKey(keyCode)) {
            return intercept(keyCode, Action.flushRaw());
        }
        if (keyCode == KeyEvent.KEYCODE_SPACE) {
            return intercept(keyCode, Action.pressSpace());
        }
        if (isAsciiLetter(unicodeChar)) {
            return intercept(keyCode, Action.step(unicodeChar, -1));
        }
        if (isPrintableChar(unicodeChar)) {
            String mapped = mapPunctuation(unicodeChar, ctx.chineseMarks(), false);
            return intercept(keyCode, Action.punctuation(mapped));
        }
        return Action.passThrough();
    }

    private Action routeComposingKeyDown(Context ctx, int keyCode, int unicodeChar, boolean shiftPressed) {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            return intercept(keyCode, Action.reset());
        }
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            return intercept(keyCode, Action.step(Rime.BACKSPACE, -1));
        }
        if (keyCode == KeyEvent.KEYCODE_FORWARD_DEL) {
            return intercept(keyCode, ctx.engineReady() ? Action.step(Rime.DELETE, -1) : Action.consume());
        }
        if (isEnterKey(keyCode)) {
            return intercept(keyCode, Action.flushRaw());
        }
        if (keyCode == KeyEvent.KEYCODE_SPACE) {
            return intercept(keyCode, Action.pressSpace());
        }
        if (keyCode == KeyEvent.KEYCODE_MOVE_HOME) {
            return intercept(keyCode, ctx.engineReady() ? Action.step(Rime.HOME, -1) : Action.consume());
        }
        if (keyCode == KeyEvent.KEYCODE_MOVE_END) {
            return intercept(keyCode, ctx.engineReady() ? Action.step(Rime.END, -1) : Action.consume());
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            return intercept(keyCode, ctx.engineReady() ? Action.step(Rime.LEFT, -1) : Action.consume());
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            return intercept(keyCode, ctx.engineReady() ? Action.step(Rime.RIGHT, -1) : Action.consume());
        }
        if (keyCode == KeyEvent.KEYCODE_PAGE_UP) {
            return intercept(keyCode, ctx.engineReady() ? Action.step(Rime.PREVIOUS, -1) : Action.consume());
        }
        if (keyCode == KeyEvent.KEYCODE_PAGE_DOWN) {
            return intercept(keyCode, ctx.engineReady() ? Action.step(Rime.NEXT, -1) : Action.consume());
        }
        if (ctx.engineReady()) {
            if (unicodeChar == '-'
                    || (unicodeChar == 0 && keyCode == KeyEvent.KEYCODE_MINUS && !shiftPressed)) {
                return intercept(keyCode, Action.step(Rime.PREVIOUS, -1));
            }
            if (unicodeChar == '='
                    || (unicodeChar == 0 && keyCode == KeyEvent.KEYCODE_EQUALS && !shiftPressed)) {
                return intercept(keyCode, Action.step(Rime.NEXT, -1));
            }
        }
        if (unicodeChar >= '1' && unicodeChar <= '9') {
            int index = unicodeChar - '1';
            if (index < ctx.candidateCount()) {
                return intercept(keyCode, Action.step(0, index));
            }
            return intercept(keyCode, Action.consume());
        }
        if (isAsciiLetter(unicodeChar) || unicodeChar == '\'') {
            return intercept(keyCode, Action.step(unicodeChar, -1));
        }
        if (isPrintableChar(unicodeChar)) {
            String mapped = mapPunctuation(unicodeChar, ctx.chineseMarks(), false);
            return intercept(keyCode, Action.punctuation(mapped));
        }
        if (isNavigationOrEditKey(keyCode)) {
            return intercept(keyCode, Action.consume());
        }
        return Action.passThrough();
    }

    private Action routeTranscriptKeyDown(Context ctx, int keyCode, int unicodeChar) {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE) {
            return intercept(keyCode, Action.cancelVoice());
        }
        if (isEnterKey(keyCode)) {
            return intercept(keyCode, Action.confirmVoice());
        }
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            return intercept(keyCode, Action.replaceDraft(""));
        }
        if (keyCode == KeyEvent.KEYCODE_FORWARD_DEL) {
            return intercept(keyCode, Action.forwardDeleteDraft());
        }
        if (isDraftCursorKey(keyCode)) {
            return intercept(keyCode, Action.moveDraftCursor(keyCode));
        }
        if (keyCode == KeyEvent.KEYCODE_SPACE) {
            return intercept(keyCode, Action.pressSpace());
        }
        if (isAsciiLetter(unicodeChar)) {
            if (ctx.chinese()) {
                return intercept(keyCode, Action.step(unicodeChar, -1));
            }
            return intercept(keyCode, Action.replaceDraft(String.valueOf((char) unicodeChar)));
        }
        if (isPrintableChar(unicodeChar)) {
            if (ctx.chineseMarks()) {
                String mapped = mapChinesePunctuation(unicodeChar, ctx.afterDigit());
                if (mapped != null) {
                    return intercept(keyCode, Action.punctuation(mapped));
                }
            }
            return intercept(keyCode, Action.replaceDraft(new String(Character.toChars(unicodeChar))));
        }
        if (isNavigationOrEditKey(keyCode)) {
            return intercept(keyCode, Action.consume());
        }
        return Action.passThrough();
    }

    private Action routeIdleKeyDown(Context ctx, int keyCode, int unicodeChar) {
        if (!ctx.chinese()) {
            return Action.passThrough();
        }
        if (isAsciiLetter(unicodeChar)) {
            return intercept(keyCode, Action.step(unicodeChar, -1));
        }
        if (ctx.chineseMarks() && isPrintableChar(unicodeChar)) {
            String mapped = mapChinesePunctuation(unicodeChar, ctx.afterDigit());
            if (mapped != null) {
                return intercept(keyCode, Action.punctuation(mapped));
            }
        }
        return Action.passThrough();
    }

    private Action intercept(int keyCode, Action action) {
        interceptedKeys.add(keyCode);
        return action;
    }

    private String mapPunctuation(int unicodeChar, boolean chineseMarks, boolean afterDigit) {
        if (chineseMarks) {
            String mapped = mapChinesePunctuation(unicodeChar, afterDigit);
            if (mapped != null) return mapped;
        }
        return new String(Character.toChars(unicodeChar));
    }

    private String mapChinesePunctuation(int unicodeChar, boolean afterDigit) {
        return switch (unicodeChar) {
            case ',' -> "，";
            case '.' -> afterDigit ? null : "。";
            case '?' -> "？";
            case '!' -> "！";
            case ':' -> "：";
            case ';' -> "；";
            case '(' -> "（";
            case ')' -> "）";
            case '<' -> "《";
            case '>' -> "》";
            case '[' -> "【";
            case ']' -> "】";
            case '\\' -> "、";
            case '^' -> "……";
            case '_' -> "——";
            case '$' -> "￥";
            case '~' -> "～";
            case '"' -> {
                String quote = doubleQuoteOpen ? "”" : "“";
                doubleQuoteOpen = !doubleQuoteOpen;
                yield quote;
            }
            case '\'' -> {
                String quote = singleQuoteOpen ? "’" : "‘";
                singleQuoteOpen = !singleQuoteOpen;
                yield quote;
            }
            default -> null;
        };
    }

    private static boolean isAsciiLetter(int unicodeChar) {
        return (unicodeChar >= 'a' && unicodeChar <= 'z')
                || (unicodeChar >= 'A' && unicodeChar <= 'Z');
    }

    private static boolean isShiftKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT;
    }

    private static boolean isNonShiftModifierKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_CTRL_LEFT
                || keyCode == KeyEvent.KEYCODE_CTRL_RIGHT
                || keyCode == KeyEvent.KEYCODE_ALT_LEFT
                || keyCode == KeyEvent.KEYCODE_ALT_RIGHT
                || keyCode == KeyEvent.KEYCODE_META_LEFT
                || keyCode == KeyEvent.KEYCODE_META_RIGHT
                || keyCode == KeyEvent.KEYCODE_SYM
                || keyCode == KeyEvent.KEYCODE_FUNCTION;
    }

    private static boolean isEnterKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    private static boolean isDraftCursorKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_UP
                || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                || keyCode == KeyEvent.KEYCODE_MOVE_HOME
                || keyCode == KeyEvent.KEYCODE_MOVE_END;
    }

    private static boolean isNavigationOrEditKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_UP
                || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                || keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                || keyCode == KeyEvent.KEYCODE_MOVE_HOME
                || keyCode == KeyEvent.KEYCODE_MOVE_END
                || keyCode == KeyEvent.KEYCODE_PAGE_UP
                || keyCode == KeyEvent.KEYCODE_PAGE_DOWN
                || keyCode == KeyEvent.KEYCODE_TAB
                || keyCode == KeyEvent.KEYCODE_FORWARD_DEL;
    }
}
