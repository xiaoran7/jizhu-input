package dev.tanner.jizhu;

import android.view.View;

import java.util.Locale;

final class DictationState {
    static final int MAX_DURATION_SECONDS = Dictation.MAX_DURATION_SECONDS;
    static final int COUNTDOWN_WARNING_SECONDS = 10;
    static final int WARNING_START_SECONDS = MAX_DURATION_SECONDS - COUNTDOWN_WARNING_SECONDS;

    enum Visibility {
        VISIBLE,
        INVISIBLE,
        GONE
    }

    enum RecordingPhase {
        IDLE,
        LOADING,
        LISTENING,
        FINALIZING
    }

    record ViewState(
            Visibility draftVisibility,
            boolean draftEnabled,
            Visibility keysVisibility,
            Visibility dictationPanelVisibility) {}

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
    private RecordingPhase phase = RecordingPhase.IDLE;
    private long elapsedMs;
    private float audioLevel;
    private int lastDisplayedSecond = -1;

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

    RecordingPhase phase() {
        return phase;
    }

    boolean isListening() {
        return phase == RecordingPhase.LISTENING;
    }

    boolean isFinalizing() {
        return phase == RecordingPhase.FINALIZING;
    }

    long elapsedMs() {
        return elapsedMs;
    }

    float audioLevel() {
        return audioLevel;
    }

    void beginLoading() {
        phase = RecordingPhase.LOADING;
        elapsedMs = 0L;
        audioLevel = 0f;
        lastDisplayedSecond = -1;
        setText("正在加载离线模型…");
    }

    boolean onListening() {
        if (phase != RecordingPhase.LOADING) return false;
        phase = RecordingPhase.LISTENING;
        lastDisplayedSecond = elapsedSeconds(elapsedMs);
        return true;
    }

    boolean onProgress(float level, long elapsed) {
        if (phase == RecordingPhase.IDLE || phase == RecordingPhase.FINALIZING) return false;
        boolean phaseChanged = false;
        if (phase == RecordingPhase.LOADING) {
            phase = RecordingPhase.LISTENING;
            phaseChanged = true;
        }
        elapsedMs = Math.max(0L, elapsed);
        audioLevel = Math.max(0f, Math.min(1f, Float.isFinite(level) ? level : 0f));
        return phaseChanged;
    }

    boolean consumeDisplayedSecondChanged() {
        int currentSecond = elapsedSeconds(elapsedMs);
        if (currentSecond == lastDisplayedSecond) return false;
        lastDisplayedSecond = currentSecond;
        return true;
    }

    boolean beginFinalizing() {
        if (phase != RecordingPhase.LISTENING) return false;
        phase = RecordingPhase.FINALIZING;
        audioLevel = 0f;
        return true;
    }

    void endRecording() {
        phase = RecordingPhase.IDLE;
        elapsedMs = 0L;
        audioLevel = 0f;
        lastDisplayedSecond = -1;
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
        endRecording();
    }

    static int elapsedSeconds(long elapsedMs) {
        if (elapsedMs <= 0L) return 0;
        long seconds = elapsedMs / 1000L;
        return (int) Math.min(MAX_DURATION_SECONDS, seconds);
    }

    static int remainingSeconds(long elapsedMs) {
        return Math.max(0, MAX_DURATION_SECONDS - elapsedSeconds(elapsedMs));
    }

    static boolean isCountdownWarning(long elapsedMs) {
        return elapsedSeconds(elapsedMs) >= WARNING_START_SECONDS;
    }

    static String formatDuration(int totalSeconds) {
        int clamped = Math.max(0, totalSeconds);
        int minutes = clamped / 60;
        int seconds = clamped % 60;
        return String.format(Locale.US, "%02d:%02d", minutes, seconds);
    }

    static String formatTimer(long elapsedMs) {
        return formatDuration(elapsedSeconds(elapsedMs)) + " / " + formatDuration(MAX_DURATION_SECONDS);
    }

    static String countdownWarningText(long elapsedMs) {
        if (!isCountdownWarning(elapsedMs)) return "";
        return "还剩 " + remainingSeconds(elapsedMs) + " 秒";
    }

    static String recordingStatusLabel(RecordingPhase phase) {
        if (phase == null) return "离线听写";
        return switch (phase) {
            case LOADING -> "正在加载离线模型…";
            case LISTENING -> "正在听…";
            case FINALIZING -> "正在识别…";
            case IDLE -> "离线听写";
        };
    }

    static String recordingHeader(RecordingPhase phase, long elapsedMs) {
        if (phase == RecordingPhase.FINALIZING) return "正在识别…";
        if (phase == RecordingPhase.LOADING) return "离线听写 · 准备中";
        if (isCountdownWarning(elapsedMs)) {
            return countdownWarningText(elapsedMs) + " · " + formatTimer(elapsedMs);
        }
        return "离线听写 · " + formatTimer(elapsedMs);
    }

    static String stopNotice(Dictation.StopReason stopReason) {
        if (stopReason == null) return "";
        return switch (stopReason) {
            case USER_FINISHED -> "";
            case TIME_LIMIT_REACHED -> "已达 90 秒上限，已自动结束";
            case AUDIO_FOCUS_LOST -> "录音被其他应用打断，已保留部分内容";
        };
    }

    static Dictation.FailureReason emptyResultFailure(Dictation.StopReason stopReason) {
        if (stopReason == null) return Dictation.FailureReason.EMPTY_SPEECH;
        return switch (stopReason) {
            case AUDIO_FOCUS_LOST -> Dictation.FailureReason.AUDIO_INTERRUPTED;
            case TIME_LIMIT_REACHED -> Dictation.FailureReason.TIME_LIMIT_EMPTY;
            case USER_FINISHED -> Dictation.FailureReason.EMPTY_SPEECH;
        };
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
            case AUDIO_INTERRUPTED -> new ErrorPrompt(
                    effective, "录音被其他应用打断，请重试", ErrorAction.RETRY, "重试");
            case MODEL_LOAD_FAILED -> new ErrorPrompt(
                    effective, "离线语音模型加载失败", ErrorAction.RETRY, "重试");
            case STORAGE_FAILED -> new ErrorPrompt(
                    effective, "设备存储异常，无法加载离线语音", ErrorAction.RETRY, "重试");
            case EMPTY_SPEECH -> new ErrorPrompt(
                    effective, "没有听清，请重新听写", ErrorAction.RETRY, "重试");
            case TIME_LIMIT_EMPTY -> new ErrorPrompt(
                    effective, "已达 90 秒上限，未识别到内容", ErrorAction.RETRY, "重试");
            case DECODING_FAILED -> new ErrorPrompt(
                    effective, "语音识别出错，请重试", ErrorAction.RETRY, "重试");
            case UNKNOWN -> new ErrorPrompt(
                    effective, "听写失败，请重试", ErrorAction.RETRY, "重试");
        };
    }

    private static final int WORD_KIND_WHITESPACE = 0;
    private static final int WORD_KIND_CJK = 1;
    private static final int WORD_KIND_WORD = 2;
    private static final int WORD_KIND_OTHER = 3;

    static int clampSelection(int index, int length) {
        int max = Math.max(0, length);
        if (index < 0) return max;
        return Math.min(index, max);
    }

    static int previousWordStart(CharSequence text, int offset) {
        if (text == null || text.length() == 0 || offset <= 0) return 0;
        int pos = Math.min(offset, text.length());
        while (pos > 0) {
            int cp = Character.codePointBefore(text, pos);
            if (!Character.isWhitespace(cp)) break;
            pos -= Character.charCount(cp);
        }
        if (pos <= 0) return 0;
        int targetKind = wordCharKind(Character.codePointBefore(text, pos));
        while (pos > 0) {
            int cp = Character.codePointBefore(text, pos);
            if (wordCharKind(cp) != targetKind) break;
            pos -= Character.charCount(cp);
        }
        return pos;
    }

    static int nextWordEnd(CharSequence text, int offset) {
        if (text == null || text.length() == 0) return 0;
        int len = text.length();
        int pos = Math.max(0, Math.min(offset, len));
        if (pos >= len) return len;
        while (pos < len) {
            int cp = Character.codePointAt(text, pos);
            if (!Character.isWhitespace(cp)) break;
            pos += Character.charCount(cp);
        }
        if (pos >= len) return len;
        int targetKind = wordCharKind(Character.codePointAt(text, pos));
        while (pos < len) {
            int cp = Character.codePointAt(text, pos);
            if (wordCharKind(cp) != targetKind) break;
            pos += Character.charCount(cp);
        }
        return pos;
    }

    private static int wordCharKind(int codePoint) {
        if (Character.isWhitespace(codePoint)) return WORD_KIND_WHITESPACE;
        if (Character.isIdeographic(codePoint)) return WORD_KIND_CJK;
        if (Character.isLetterOrDigit(codePoint) || codePoint == '_') return WORD_KIND_WORD;
        return WORD_KIND_OTHER;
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
            return new ViewState(Visibility.VISIBLE, false, Visibility.GONE, Visibility.VISIBLE);
        }
        if (hasTranscript) {
            return new ViewState(Visibility.VISIBLE, true, Visibility.VISIBLE, Visibility.GONE);
        }
        return new ViewState(Visibility.GONE, false, Visibility.VISIBLE, Visibility.GONE);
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

    static boolean shouldRefreshOnPreservedStartInput(boolean clearingSuggestion, boolean showingPanel) {
        return clearingSuggestion || showingPanel;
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
