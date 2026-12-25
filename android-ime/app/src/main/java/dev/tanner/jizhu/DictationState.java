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

    enum ErrorAction {
        RETRY,
        GRANT_PERMISSION
    }

    record ErrorPrompt(Dictation.FailureReason reason, String message, ErrorAction primaryAction, String primaryLabel) {}

    private String text = "";
    private int selectionStart;
    private int selectionEnd;
    private Dictation.FailureReason error;

    String text() {
        return text;
    }

    int selectionStart() {
        return selectionStart;
    }

    int selectionEnd() {
        return selectionEnd;
    }

    Dictation.FailureReason error() {
        return error;
    }

    boolean hasError() {
        return error != null;
    }

    void setError(Dictation.FailureReason reason) {
        error = reason == null ? Dictation.FailureReason.UNKNOWN : reason;
    }

    void clearError() {
        error = null;
    }

    void snapshot(CharSequence draftText, int start, int end) {
        String normalized = draftText == null ? "" : draftText.toString();
        text = normalized;
        int length = normalized.length();
        selectionStart = clampSelection(start, length);
        selectionEnd = clampSelection(end, length);
        error = null;
    }

    void setText(CharSequence draftText) {
        String normalized = draftText == null ? "" : draftText.toString();
        text = normalized;
        selectionStart = normalized.length();
        selectionEnd = normalized.length();
        error = null;
    }

    void clear() {
        text = "";
        selectionStart = 0;
        selectionEnd = 0;
        error = null;
    }

    static ErrorPrompt errorPrompt(Dictation.FailureReason reason) {
        Dictation.FailureReason effective = reason == null ? Dictation.FailureReason.UNKNOWN : reason;
        return switch (effective) {
            case PERMISSION_DENIED -> new ErrorPrompt(
                    effective, "需要麦克风权限才能离线听写", ErrorAction.GRANT_PERMISSION, "去授权");
            case MICROPHONE_UNAVAILABLE -> new ErrorPrompt(
                    effective, "麦克风不可用或正被其他应用占用", ErrorAction.RETRY, "重试");
            case AUDIO_READ_FAILED -> new ErrorPrompt(
                    effective, "录音读取中断，请重试", ErrorAction.RETRY, "重试");
            case MODEL_LOAD_FAILED -> new ErrorPrompt(
                    effective, "离线语音模型加载失败", ErrorAction.RETRY, "重试");
            case STORAGE_FAILED -> new ErrorPrompt(
                    effective, "设备存储异常，无法加载离线语音", ErrorAction.RETRY, "重试");
            case EMPTY_SPEECH -> new ErrorPrompt(
                    effective, "没有听清，请重新听写", ErrorAction.RETRY, "重试");
            case DECODING_FAILED -> new ErrorPrompt(
                    effective, "语音识别出错，请重试", ErrorAction.RETRY, "重试");
            case UNKNOWN -> new ErrorPrompt(
                    effective, "听写失败，请重试", ErrorAction.RETRY, "重试");
        };
    }

    static int clampSelection(int index, int length) {
        int max = Math.max(0, length);
        if (index < 0) return max;
        return Math.min(index, max);
    }

    static boolean isActive(boolean hasRecording, boolean hasTranscript) {
        return hasRecording || hasTranscript;
    }

    static boolean isActive(boolean hasRecording, boolean hasTranscript, boolean hasError) {
        return hasRecording || hasTranscript || hasError;
    }

    static ViewState viewState(boolean hasRecording, boolean hasTranscript) {
        return viewState(hasRecording, hasTranscript, false);
    }

    static ViewState viewState(boolean hasRecording, boolean hasTranscript, boolean hasError) {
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

    static boolean shouldOpenAppSettingsForMicPermission(boolean granted, boolean hasRequested, boolean showRationale) {
        return !granted && hasRequested && !showRationale;
    }

    static boolean nextMicPermissionRequested(boolean granted, boolean requested) {
        return !granted && requested;
    }
}
