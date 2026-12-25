package dev.tanner.jizhu;

import android.view.View;

final class DictationState {
    enum Visibility {
        VISIBLE,
        INVISIBLE,
        GONE
    }

    record ViewState(Visibility draftVisibility, boolean draftEnabled, Visibility keysVisibility) {}

    enum FinishViewAction {
        CANCEL_ALL,
        STOP_RECORDING,
        PRESERVE,
        NONE
    }

    private String text = "";
    private int selectionStart;
    private int selectionEnd;

    String text() {
        return text;
    }

    int selectionStart() {
        return selectionStart;
    }

    int selectionEnd() {
        return selectionEnd;
    }

    void snapshot(CharSequence draftText, int start, int end) {
        String normalized = draftText == null ? "" : draftText.toString();
        text = normalized;
        int length = normalized.length();
        selectionStart = clampSelection(start, length);
        selectionEnd = clampSelection(end, length);
    }

    void setText(CharSequence draftText) {
        String normalized = draftText == null ? "" : draftText.toString();
        text = normalized;
        selectionStart = normalized.length();
        selectionEnd = normalized.length();
    }

    void clear() {
        text = "";
        selectionStart = 0;
        selectionEnd = 0;
    }

    static int clampSelection(int index, int length) {
        int max = Math.max(0, length);
        if (index < 0) return max;
        return Math.min(index, max);
    }

    static boolean isActive(boolean hasRecording, boolean hasTranscript) {
        return hasRecording || hasTranscript;
    }

    static ViewState viewState(boolean hasRecording, boolean hasTranscript) {
        if (hasRecording) {
            return new ViewState(Visibility.VISIBLE, false, Visibility.INVISIBLE);
        }
        if (hasTranscript) {
            return new ViewState(Visibility.VISIBLE, true, Visibility.VISIBLE);
        }
        return new ViewState(Visibility.GONE, false, Visibility.VISIBLE);
    }

    static boolean hasKnownFieldIdentity(InputPolicy.FieldKey field) {
        if (field == null) return false;
        boolean hasFieldId = field.fieldId() != 0 && field.fieldId() != View.NO_ID;
        boolean hasFieldName = field.fieldName() != null && !field.fieldName().isBlank();
        return hasFieldId || hasFieldName;
    }

    static boolean isSameKnownField(InputPolicy.FieldKey previousField, InputPolicy.FieldKey currentField) {
        return hasKnownFieldIdentity(previousField) && previousField.equals(currentField);
    }

    static boolean shouldCancelOnStartInput(boolean restarting, boolean direct, boolean sameField) {
        return !restarting || direct || !sameField;
    }

    static boolean shouldClearCompositionOnStartInput(boolean restarting, boolean direct, boolean sameField,
                                                      boolean hasRecording, boolean hasTranscript,
                                                      boolean policyChanged) {
        return shouldCancelOnStartInput(restarting, direct, sameField)
                || !isActive(hasRecording, hasTranscript)
                || policyChanged;
    }

    static boolean shouldPreserveOnUiModeConfigRestart(boolean uiModeOnlyConfigChange, boolean restarting,
                                                       boolean direct, boolean policyChanged) {
        return uiModeOnlyConfigChange && restarting && !direct && !policyChanged;
    }

    static boolean shouldPreserveOnFinishInputView(boolean uiModeOnlyConfigChange, boolean finishingInput) {
        return uiModeOnlyConfigChange && !finishingInput;
    }

    static FinishViewAction finishViewAction(boolean finishingInput, boolean hasRecording, boolean hasTranscript) {
        if (finishingInput) return FinishViewAction.CANCEL_ALL;
        if (hasRecording) return FinishViewAction.STOP_RECORDING;
        if (hasTranscript) return FinishViewAction.PRESERVE;
        return FinishViewAction.NONE;
    }
}
