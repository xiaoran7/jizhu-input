package dev.tanner.jizhu;

import android.text.InputType;
import android.view.inputmethod.EditorInfo;

record InputPolicy(Mode mode, boolean noLearning) {
    enum Mode {
        CHINESE_DEFAULT,
        LATIN_DEFAULT_SWITCHABLE,
        DIRECT_ONLY
    }

    enum NumericVariant {
        NONE,
        NUMBER,
        NUMBER_DECIMAL,
        NUMBER_SIGNED,
        NUMBER_SIGNED_DECIMAL,
        PIN,
        PHONE,
        DATETIME
    }

    record LayerState(NumericVariant variant, boolean numericPad, boolean symbols, boolean moreSymbols) {
        static final LayerState DEFAULT = new LayerState(NumericVariant.NONE, false, false, false);

        static LayerState startInput(int inputType) {
            NumericVariant variant = numericVariant(inputType);
            return new LayerState(variant, variant != NumericVariant.NONE, false, false);
        }

        LayerState onStartInput(int inputType, boolean uiModeOnlyConfigChange, boolean restarting,
                                boolean policyChanged) {
            NumericVariant nextVariant = numericVariant(inputType);
            if (uiModeOnlyConfigChange && restarting && !policyChanged && nextVariant == variant) {
                return this;
            }
            return startInput(inputType);
        }

        boolean showNumeric() {
            return numericPad && variant != null && variant != NumericVariant.NONE;
        }

        boolean showSymbols() {
            return !showNumeric() && symbols;
        }

        boolean showLetters() {
            return !showNumeric() && !symbols;
        }

        LayerState exitNumericPad() {
            return new LayerState(variant, false, false, false);
        }

        LayerState toggleSymbols() {
            if (variant != null && variant != NumericVariant.NONE && !numericPad && !symbols) {
                return new LayerState(variant, true, false, false);
            }
            return new LayerState(variant, false, !symbols, false);
        }

        LayerState toggleMoreSymbols() {
            return new LayerState(variant, numericPad, symbols, !moreSymbols);
        }

        LayerState resetToLetters() {
            return new LayerState(variant, false, false, false);
        }
    }

    record FieldKey(String packageName, int fieldId, String fieldName) {
        static FieldKey of(EditorInfo info) {
            if (info == null) return null;
            return new FieldKey(info.packageName, info.fieldId, info.fieldName);
        }
    }

    enum EnterKind {
        FLUSH_RAW,
        CONFIRM_VOICE,
        EDITOR_ACTION,
        NEWLINE_KEY
    }

    record EnterAction(EnterKind kind, String label, boolean useIcon) {
        static final EnterAction RETRY = new EnterAction(EnterKind.FLUSH_RAW, "重试", false);
        static final EnterAction RAW = new EnterAction(EnterKind.FLUSH_RAW, "原文", false);
        static final EnterAction CONFIRM = new EnterAction(EnterKind.CONFIRM_VOICE, "确认", false);
        static final EnterAction NEWLINE = new EnterAction(EnterKind.NEWLINE_KEY, "换行", true);
        static final EnterAction DEFAULT_EDITOR_ACTION = new EnterAction(EnterKind.EDITOR_ACTION, "换行", true);
        static final EnterAction DONE = new EnterAction(EnterKind.EDITOR_ACTION, "完成", false);
        static final EnterAction NEXT = new EnterAction(EnterKind.EDITOR_ACTION, "下一项", false);
        static final EnterAction PREVIOUS = new EnterAction(EnterKind.EDITOR_ACTION, "上一项", false);
        static final EnterAction SEARCH = new EnterAction(EnterKind.EDITOR_ACTION, "搜索", false);
        static final EnterAction SEND = new EnterAction(EnterKind.EDITOR_ACTION, "发送", false);
        static final EnterAction GO = new EnterAction(EnterKind.EDITOR_ACTION, "前往", false);
    }

    static final InputPolicy DEFAULT = new InputPolicy(Mode.CHINESE_DEFAULT, false);

    static EnterAction resolveEnterAction(boolean composing, boolean hasPending, boolean hasTranscript,
                                          EditorInfo info) {
        if (hasPending) return EnterAction.RETRY;
        if (composing) return EnterAction.RAW;
        if (hasTranscript) return EnterAction.CONFIRM;
        if (info == null) return EnterAction.NEWLINE;
        return resolveEnterAction(false, false, false, info.inputType, info.imeOptions);
    }

    static EnterAction resolveEnterAction(boolean composing, boolean hasPending, boolean hasTranscript,
                                          int inputType, int imeOptions) {
        if (hasPending) return EnterAction.RETRY;
        if (composing) return EnterAction.RAW;
        if (hasTranscript) return EnterAction.CONFIRM;
        if ((imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return EnterAction.NEWLINE;
        return switch (imeOptions & EditorInfo.IME_MASK_ACTION) {
            case EditorInfo.IME_ACTION_NONE -> EnterAction.NEWLINE;
            case EditorInfo.IME_ACTION_DONE -> EnterAction.DONE;
            case EditorInfo.IME_ACTION_NEXT -> EnterAction.NEXT;
            case EditorInfo.IME_ACTION_PREVIOUS -> EnterAction.PREVIOUS;
            case EditorInfo.IME_ACTION_SEARCH -> EnterAction.SEARCH;
            case EditorInfo.IME_ACTION_SEND -> EnterAction.SEND;
            case EditorInfo.IME_ACTION_GO -> EnterAction.GO;
            case EditorInfo.IME_ACTION_UNSPECIFIED -> isMultilineText(inputType)
                    ? EnterAction.NEWLINE
                    : EnterAction.DEFAULT_EDITOR_ACTION;
            default -> EnterAction.DEFAULT_EDITOR_ACTION;
        };
    }

    private static boolean isMultilineText(int inputType) {
        if ((inputType & InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false;
        return (inputType & (InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE)) != 0;
    }

    static InputPolicy classify(EditorInfo info) {
        if (info == null) return classify(InputType.TYPE_NULL, 0);
        return classify(info.inputType, info.imeOptions);
    }

    static InputPolicy classify(int inputType, int imeOptions) {
        int kind = inputType & InputType.TYPE_MASK_CLASS;
        int variation = inputType & InputType.TYPE_MASK_VARIATION;
        boolean numberPassword = kind == InputType.TYPE_CLASS_NUMBER
                && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        boolean knownLearningVariation = false;
        Mode mode;
        if (kind != InputType.TYPE_CLASS_TEXT) {
            mode = Mode.DIRECT_ONLY;
        } else {
            switch (variation) {
                case InputType.TYPE_TEXT_VARIATION_PASSWORD,
                     InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                     InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> mode = Mode.DIRECT_ONLY;
                case InputType.TYPE_TEXT_VARIATION_URI,
                     InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                     InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> {
                    mode = Mode.LATIN_DEFAULT_SWITCHABLE;
                    knownLearningVariation = true;
                }
                case InputType.TYPE_TEXT_VARIATION_NORMAL,
                     InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
                     InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
                     InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
                     InputType.TYPE_TEXT_VARIATION_FILTER,
                     InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT,
                     InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
                     InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS,
                     InputType.TYPE_TEXT_VARIATION_PHONETIC -> {
                    mode = Mode.CHINESE_DEFAULT;
                    knownLearningVariation = true;
                }
                default -> mode = Mode.CHINESE_DEFAULT;
            }
        }
        boolean noLearning = mode == Mode.DIRECT_ONLY
                || !knownLearningVariation
                || numberPassword
                || (imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0;
        return new InputPolicy(mode, noLearning);
    }

    static NumericVariant numericVariant(int inputType) {
        int kind = inputType & InputType.TYPE_MASK_CLASS;
        return switch (kind) {
            case InputType.TYPE_CLASS_NUMBER -> {
                int variation = inputType & InputType.TYPE_MASK_VARIATION;
                if (variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) {
                    yield NumericVariant.PIN;
                }
                int flags = inputType & InputType.TYPE_MASK_FLAGS;
                boolean decimal = (flags & InputType.TYPE_NUMBER_FLAG_DECIMAL) != 0;
                boolean signed = (flags & InputType.TYPE_NUMBER_FLAG_SIGNED) != 0;
                if (signed && decimal) yield NumericVariant.NUMBER_SIGNED_DECIMAL;
                if (decimal) yield NumericVariant.NUMBER_DECIMAL;
                if (signed) yield NumericVariant.NUMBER_SIGNED;
                yield NumericVariant.NUMBER;
            }
            case InputType.TYPE_CLASS_PHONE -> NumericVariant.PHONE;
            case InputType.TYPE_CLASS_DATETIME -> NumericVariant.DATETIME;
            default -> NumericVariant.NONE;
        };
    }

    static boolean isNumericClass(int inputType) {
        return numericVariant(inputType) != NumericVariant.NONE;
    }

    boolean directOnly() {
        return mode == Mode.DIRECT_ONLY;
    }

    boolean defaultChinese(boolean preferChinese) {
        return mode == Mode.CHINESE_DEFAULT && preferChinese;
    }

    boolean resolveFieldChinese(boolean preferChinese, boolean restarting,
                                InputPolicy previousPolicy, FieldKey previousField,
                                FieldKey currentField, boolean previousFieldChinese) {
        if (restarting
                && !directOnly()
                && this.equals(previousPolicy)
                && previousField != null
                && previousField.equals(currentField)) {
            return previousFieldChinese;
        }
        return defaultChinese(preferChinese);
    }

    boolean persistsLanguagePreference() {
        return mode == Mode.CHINESE_DEFAULT;
    }

    String modeLabel(boolean chinese, boolean engineReady, boolean loading) {
        return modeLabel(chinese, engineReady, loading, false);
    }

    String modeLabel(boolean chinese, boolean engineReady, boolean loading, boolean engineBlocked) {
        if (directOnly()) return "直接输入";
        if (chinese && engineBlocked) return noLearning ? "无痕词库异常 · 直出" : "拼音词库异常 · 直出";
        if (chinese && !engineReady) return loading ? "正在加载拼音词库…" : "拼音词库加载失败";
        String base = chinese ? "简体拼音" : "英文";
        return noLearning ? base + " · 无痕" : base;
    }

    String toolbarModeLabel(boolean chinese, boolean engineReady, boolean loading, boolean engineBlocked) {
        if (directOnly()) return "直";
        if (!engineReady || engineBlocked) return loading ? "…" : "!";
        String base = chinese ? "中" : "英";
        return noLearning ? base + "·无痕" : base;
    }
}
