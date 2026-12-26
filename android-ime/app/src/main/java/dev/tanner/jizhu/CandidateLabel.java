package dev.tanner.jizhu;

/** Pure-Java candidate and raw-input chip label formatter for hardware keyboard shortcuts. */
final class CandidateLabel {
    static final int MAX_INDEXED_CANDIDATES = 9;
    static final float HINT_RELATIVE_SIZE = 0.72f;
    static final String ENTER_CUE = "↵";

    record Label(String text, int hintStart, int hintEnd, String contentDescription) {
        boolean hasHint() {
            return hintEnd > hintStart;
        }
    }

    private CandidateLabel() {}

    static Label candidate(String text, int index, boolean hardwareKeyboardActive) {
        String safeText = text == null ? "" : text;
        if (!hardwareKeyboardActive || safeText.isEmpty() || index < 0 || index >= MAX_INDEXED_CANDIDATES) {
            return new Label(safeText, 0, 0, safeText);
        }
        int digit = index + 1;
        String prefix = digit + " ";
        String display = prefix + safeText;
        String description = safeText + "，按 " + digit + " 选择";
        return new Label(display, 0, prefix.length(), description);
    }

    static Label rawInput(String text, boolean hardwareKeyboardActive) {
        String safeText = text == null ? "" : text;
        if (safeText.isEmpty()) {
            return new Label("", 0, 0, "");
        }
        if (!hardwareKeyboardActive) {
            return new Label(safeText, 0, 0, "原文 " + safeText);
        }
        String suffix = " " + ENTER_CUE;
        String display = safeText + suffix;
        String description = safeText + "，按回车提交原文";
        return new Label(display, safeText.length(), display.length(), description);
    }
}
