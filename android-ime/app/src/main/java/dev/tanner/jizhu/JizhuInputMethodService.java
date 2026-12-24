package dev.tanner.jizhu;

import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.Manifest;
import android.content.pm.PackageManager;
import android.inputmethodservice.InputMethodService;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static dev.tanner.jizhu.Ui.*;

public final class JizhuInputMethodService extends InputMethodService {
    private static final String[] LETTERS = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
    private static final String[] SYMBOLS = {"1234567890", "@#%&_+-=/", "()*:;?!"};
    private static final String[] MORE_SYMBOLS = {"1234567890", "'\"\\<>[]{}~", "$^|`…￥·"};
    private static final String[] CHINESE_SYMBOLS = {SYMBOLS[0], SYMBOLS[1], "（）*：；？！"};
    private static final String[] MORE_CHINESE_SYMBOLS = {SYMBOLS[0], "“”‘’、《》【】～", MORE_SYMBOLS[2]};
    private Ui ui;
    private LinearLayout keys;
    private LinearLayout letterRows;
    private LinearLayout symbolRows;
    private Button[] letterKeys;
    private Button[][] symbolKeys;
    private Button shiftKey;
    private Button moreSymbolsKey;
    private Button symbolsKey;
    private Button langKey;
    private LinearLayout toolbar;
    private TextView modeLabel;
    private Button voiceButton;
    private LinearLayout candidates;
    private final List<Button> candidatePool = new ArrayList<>();
    private int activeCandidates;
    private HorizontalScrollView strip;
    private LinearLayout candidateBar;
    private Button previous;
    private Button next;
    private Button cancel;
    private Button comma;
    private Button period;
    private Button apostropheKey;
    private Button enterKey;
    private final SelectionTracker selection = new SelectionTracker();
    private boolean latin;
    private boolean afterDigit;
    private LinearLayout preeditBar;
    private HorizontalScrollView preeditScroll;
    private TextView preedit;
    private TextView preeditHint;
    private Rime.State state = Rime.IDLE;
    private String engineVersion;
    private boolean rimeBlocked;
    private boolean loading = true;
    private boolean destroyed;
    private String session;
    private boolean preferChinese = true;
    private InputPolicy policy = InputPolicy.DEFAULT;
    private InputPolicy.FieldKey activeField;
    private boolean fieldChinese = true;
    private boolean passwordField;
    private boolean symbols;
    private boolean moreSymbols;
    private boolean chineseSymbols;
    private boolean shift;
    private boolean locked;
    private final ImeLayout.SpacebarGesture spacebar = new ImeLayout.SpacebarGesture();
    private final KeyTouch.SpaceKeyState spaceKeyState = new KeyTouch.SpaceKeyState();
    private Ui.KeyButton spaceKey;
    private final Runnable scrollPreedit = this::scrollPreeditToCaret;
    private int touchSlop;
    private PopupWindow keyPreviewPopup;
    private TextView keyPreviewText;
    private View keyPreviewAnchor;
    private final int[] keyPreviewLocation = new int[2];
    private final List<Runnable> letterRowResetters = new ArrayList<>();
    private final List<Runnable> symbolRowResetters = new ArrayList<>();
    private final List<Runnable> controlRowResetters = new ArrayList<>();
    private Runnable[][] symbolKeyResetters;
    private Runnable apostropheResetter;
    private Runnable cancelShiftLongPress;
    private final Runnable settlePendingKeys = () -> settleBeforeKeyDown(null);
    private final Ui.KeyPreview keyPreview = new Ui.KeyPreview() {
        @Override public void show(View key) { showKeyPreview(key); }
        @Override public void hide(View key) { hideKeyPreview(key); }
    };
    private String pending = "";
    private String pendingInput = "";
    private Dictation recording;
    private Dictation.Result transcript;
    private String suggestion;
    private EditText draft;
    private boolean listening;
    private final DictationState dictation = new DictationState();

    @Override public void onCreate() {
        super.onCreate();
        ui = new Ui(this);
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        Rime.prepare(getApplicationContext(), version -> {
            if (destroyed) return;
            engineVersion = version;
            loading = false;
            if (version != null) {
                boolean ready = clearRime(latin);
                // Reuse the visible composition. A field change or cancellation already cleared it.
                if (ready && chinese() && pending.isEmpty()) {
                    for (char letter : state.input().toCharArray()) state = Rime.step(letter, -1);
                } else if (!ready && state.active()) {
                    flushRaw();
                }
            }
            if (keys != null) updateKeyboard();
            refresh();
        });
        JizhuEventReporter.get(this).retry();
    }

    @Override public void onStartInput(EditorInfo info, boolean restarting) {
        super.onStartInput(info, restarting);
        int inputType = info == null ? InputType.TYPE_NULL : info.inputType;
        InputPolicy previousPolicy = policy;
        InputPolicy.FieldKey previousField = activeField;
        InputPolicy nextPolicy = InputPolicy.classify(info);
        InputPolicy.FieldKey nextField = InputPolicy.FieldKey.of(info);
        fieldChinese = nextPolicy.resolveFieldChinese(
                preferChinese, restarting, previousPolicy, previousField, nextField, fieldChinese);
        policy = nextPolicy;
        activeField = nextField;
        boolean sameField = DictationState.isSameKnownField(previousField, nextField);
        boolean policyChanged = !nextPolicy.equals(previousPolicy);
        boolean numeric = InputPolicy.isNumericClass(inputType);
        passwordField = policy.directOnly() && KeyTouch.isPasswordInputType(inputType);
        session = UUID.randomUUID().toString();
        selection.reset(info == null ? -1 : info.initialSelStart, info == null ? -1 : info.initialSelEnd);
        shift = locked = moreSymbols = false;
        symbols = numeric;
        cancelKeyInteractions();
        if (DictationState.shouldCancelOnStartInput(restarting, policy.directOnly(), sameField)) {
            cancelVoice();
        } else if (DictationState.shouldClearCompositionOnStartInput(
                restarting, policy.directOnly(), sameField, recording != null, transcript != null, policyChanged)) {
            snapshotDraft();
            if (policy.noLearning()) suggestion = null;
            reset();
        } else if (policy.noLearning() && suggestion != null) {
            suggestion = null;
            refresh();
        }
        if (keys != null) updateKeyboard();
    }

    @Override public void onUpdateSelection(int oldStart, int oldEnd, int start, int end,
                                            int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldStart, oldEnd, start, end, candidatesStart, candidatesEnd);
        if (start == oldStart && end == oldEnd) return;
        boolean ownEdit = selection.onUpdateSelection(oldStart, oldEnd, start, end);
        if (!policy.directOnly() && !ownEdit) cancelVoice();
    }

    @Override public void onFinishInputView(boolean finishingInput) {
        cancelKeyInteractions();
        switch (DictationState.finishViewAction(finishingInput, recording != null, transcript != null)) {
            case CANCEL_ALL -> cancelVoice();
            case STOP_RECORDING -> stopRecording();
            case PRESERVE -> snapshotDraft();
            case NONE -> reset();
        }
        super.onFinishInputView(finishingInput);
    }

    @Override public void onFinishInput() {
        cancelKeyInteractions();
        cancelVoice();
        activeField = null;
        super.onFinishInput();
    }

    private boolean clearRime(boolean english) {
        if (engineVersion == null) {
            rimeBlocked = false;
            return false;
        }
        boolean ok = Rime.clear(english, policy.noLearning());
        rimeBlocked = !ok;
        return ok;
    }

    private void reset() {
        latin = afterDigit = false;
        boolean wasBlocked = rimeBlocked;
        clearRime(false);
        if (wasBlocked != rimeBlocked && keys != null) updateKeyboard();
        clearPreview();
    }

    private void clearPreview() {
        state = Rime.IDLE;
        pending = pendingInput = "";
        refresh();
    }

    @Override public boolean onEvaluateFullscreenMode() { return false; }

    private void applyKeyboardInsets(View root, WindowInsets insets) {
        int left = 0, right = 0, bottom = 0;
        if (insets != null) {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                // Android can draw the IME switcher in a caption bar above the gesture area.
                var edges = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                left = edges.left;
                right = edges.right;
                bottom = edges.bottom;
            } else {
                left = insets.getSystemWindowInsetLeft();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    var cutout = insets.getDisplayCutout();
                    if (cutout != null) {
                        left = Math.max(left, cutout.getSafeInsetLeft());
                        right = Math.max(right, cutout.getSafeInsetRight());
                    }
                }
            }
        }
        int sidePadding = ui.dp(ImeLayout.ROOT_HORIZONTAL_PADDING_DP);
        root.setPadding(sidePadding + left, 0, sidePadding + right, ui.dp(5) + bottom);
    }

    @Override public View onCreateInputView() {
        snapshotDraft();
        cancelKeyInteractions();
        letterRowResetters.clear();
        symbolRowResetters.clear();
        controlRowResetters.clear();
        symbolKeyResetters = null;
        apostropheResetter = null;
        cancelShiftLongPress = null;
        spaceKey = null;
        candidatePool.clear();
        activeCandidates = 0;
        var root = ui.column();
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        // After rotation the window may have received insets before this view existed.
        applyKeyboardInsets(root, getWindow().getWindow().getDecorView().getRootWindowInsets());
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            applyKeyboardInsets(v, insets);
            return insets;
        });
        root.setBackgroundColor(getColor(R.color.jizhu_cream));
        draft = new EditText(this);
        draft.setShowSoftInputOnFocus(false);
        draft.setSaveEnabled(false);
        draft.setTextSize(18);
        draft.setTextColor(INK);
        draft.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
        draft.setMaxLines(3);
        draft.setBackground(ui.surface(PAPER, 10));
        draft.setVisibility(View.GONE);
        applyDraftState();
        root.addView(draft, -1, -2);
        boolean landscape = isLandscape();
        toolbar = ui.row();
        toolbar.setPadding(ui.dp(8), 0, ui.dp(4), 0);
        initToolbar();
        root.addView(toolbar, -1, ui.dp(ImeLayout.toolbarHeightDp(landscape)));
        preeditBar = ui.row();
        preeditBar.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        preeditScroll = new HorizontalScrollView(this);
        preeditScroll.setHorizontalScrollBarEnabled(false);
        preeditScroll.setFillViewport(true);
        preedit = ui.label("", 14);
        preedit.setTextColor(MUTED);
        preedit.setSingleLine();
        preeditScroll.addView(preedit, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.MATCH_PARENT));
        View.OnLayoutChangeListener relayout = (v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol)) scrollPreeditToCaret();
        };
        preedit.addOnLayoutChangeListener(relayout);
        preeditScroll.addOnLayoutChangeListener(relayout);
        preeditBar.addView(preeditScroll, new LinearLayout.LayoutParams(0, -1, 1));
        preeditHint = ui.label("", 12);
        preeditHint.setTextColor(MUTED);
        preeditHint.setSingleLine();
        preeditHint.setEllipsize(TextUtils.TruncateAt.END);
        preeditHint.setMaxWidth(ui.dp(150));
        preeditHint.setPadding(ui.dp(8), 0, 0, 0);
        preeditHint.setVisibility(View.GONE);
        preeditBar.addView(preeditHint, -2, -1);
        root.addView(preeditBar, -1, ui.dp(ImeLayout.preeditBarHeightDp(landscape)));
        candidateBar = ui.row();
        strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        candidates = ui.row();
        strip.addView(candidates, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.MATCH_PARENT));
        candidateBar.addView(strip, new LinearLayout.LayoutParams(0, -1, 1));
        previous = ui.button("‹", 0, 24, v -> step(Rime.PREVIOUS, -1));
        next = ui.button("›", 0, 24, v -> step(Rime.NEXT, -1));
        cancel = ui.button("×", 0, 19, v -> reset());
        previous.setContentDescription("上一页");
        next.setContentDescription("下一页");
        cancel.setContentDescription("取消组词");
        for (Button button : new Button[]{previous, next, cancel}) {
            candidateBar.addView(button, ui.dp(ImeLayout.CANDIDATE_ACTION_WIDTH_DP), -1);
        }
        root.addView(candidateBar, -1, ui.dp(ImeLayout.candidateBarHeightDp(landscape)));
        keys = ui.column();
        keys.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { cancelKeyInteractions(); }
        });
        root.addView(keys);
        initKeyPreview();
        initKeys();
        updateKeyboard();
        refresh();
        return root;
    }

    private void initKeyPreview() {
        dismissKeyPreview();
        keyPreviewText = ui.label("", 28);
        keyPreviewText.setGravity(Gravity.CENTER);
        keyPreviewText.setTypeface(Typeface.SANS_SERIF, Typeface.BOLD);
        keyPreviewText.setTextColor(INK);
        keyPreviewText.setBackground(ui.surface(PAPER, 12, 1, BORDER));
        keyPreviewText.setElevation(ui.dp(6));
        keyPreviewPopup = new PopupWindow(keyPreviewText,
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false);
        keyPreviewPopup.setTouchable(false);
        keyPreviewPopup.setFocusable(false);
        keyPreviewPopup.setClippingEnabled(false);
        keyPreviewPopup.setBackgroundDrawable(null);
        keyPreviewPopup.setElevation(ui.dp(6));
    }

    private void showKeyPreview(View key) {
        if (passwordField || keyPreviewPopup == null || keyPreviewText == null || keys == null) return;
        if (keys.getWindowToken() == null || !key.isAttachedToWindow()) return;
        if (!(key instanceof Button button)) return;
        CharSequence label = button.getText();
        if (label == null || label.length() == 0) return;
        keyPreviewText.setText(label);
        keyPreviewAnchor = key;
        key.getLocationInWindow(keyPreviewLocation);
        int popupWidth = Math.max(key.getWidth() + ui.dp(12), ui.dp(48));
        int popupHeight = Math.max(key.getHeight() + ui.dp(12), ui.dp(56));
        View rootView = keys.getRootView();
        int windowWidth = rootView != null && rootView.getWidth() > 0 ? rootView.getWidth() : keys.getWidth();
        KeyTouch.PreviewPosition pos = KeyTouch.previewPosition(
                keyPreviewLocation[0], keyPreviewLocation[1],
                key.getWidth(), key.getHeight(),
                popupWidth, popupHeight, ui.dp(6), windowWidth);
        if (keyPreviewPopup.isShowing()) {
            keyPreviewPopup.update(pos.x(), pos.y(), popupWidth, popupHeight);
        } else {
            keyPreviewPopup.setWidth(popupWidth);
            keyPreviewPopup.setHeight(popupHeight);
            keyPreviewPopup.showAtLocation(keys, Gravity.NO_GRAVITY, pos.x(), pos.y());
        }
    }

    private void hideKeyPreview(View key) {
        if (keyPreviewAnchor == key) dismissKeyPreview();
    }

    private void dismissKeyPreview() {
        keyPreviewAnchor = null;
        if (keyPreviewPopup != null && keyPreviewPopup.isShowing()) {
            keyPreviewPopup.dismiss();
        }
    }

    private void cancelResetters(List<Runnable> resetters) {
        for (int i = 0; i < resetters.size(); i++) {
            resetters.get(i).run();
        }
    }

    private void cancelKeyInteractions() {
        dismissKeyPreview();
        cancelResetters(letterRowResetters);
        cancelResetters(symbolRowResetters);
        cancelResetters(controlRowResetters);
    }

    private void settleBeforeKeyDown(View activeKey) {
        if (activeKey != spaceKey && spaceKey != null
                && spaceKeyState.settleOnOtherKeyDown(spacebar.isSliding())) {
            spacebar.onCancel();
            spaceKey.setPressed(false);
            pressSpace();
        }
        if (activeKey != shiftKey && cancelShiftLongPress != null) {
            cancelShiftLongPress.run();
        }
    }

    private boolean chinese() { return fieldChinese && !policy.directOnly() && !rimeBlocked; }

    private void initKeys() {
        letterRows = ui.column();
        letterKeys = new Button[26];
        int letterIndex = 0;
        for (int row = 0; row < LETTERS.length; row++) {
            LinearLayout line = ui.row();
            if (row == 1) {
                int row1Pad = ui.dp(ImeLayout.ROW1_HORIZONTAL_PADDING_DP);
                line.setPadding(row1Pad, 0, row1Pad, 0);
            }
            if (row == 2) {
                shiftKey = addKey(line, "↑", ImeLayout.SHIFT_KEY_WEIGHT, ROSE, null);
                shiftKey.setContentDescription("切换大小写");
                int shiftDrift = Math.max(touchSlop * 2, ui.dp(KeyTouch.BACKSPACE_DRIFT_SLOP_DP));
                Ui.ShiftHandle shiftHandle = ui.attachShiftKey(shiftKey, () -> {
                    shift = !shift;
                    locked = false;
                    updateShift();
                }, () -> {
                    shift = locked = true;
                    updateShift();
                }, shiftDrift, ViewConfiguration.getLongPressTimeout(), () -> settleBeforeKeyDown(shiftKey));
                letterRowResetters.add(shiftHandle.reset());
                cancelShiftLongPress = shiftHandle.onOtherKeyDown();
            }
            for (char keyChar : LETTERS[row].toCharArray()) {
                Button key = addTouchDownKey(line, String.valueOf(keyChar), ImeLayout.LETTER_KEY_WEIGHT,
                        PAPER, true, letterRowResetters,
                        v -> pressLetter((Button) v));
                letterKeys[letterIndex++] = key;
            }
            if (row == 2) addBackspace(line, letterRowResetters);
            letterRows.addView(line);
        }

        symbolRows = ui.column();
        symbolKeys = new Button[SYMBOLS.length][];
        symbolKeyResetters = new Runnable[SYMBOLS.length][];
        for (int row = 0; row < SYMBOLS.length; row++) {
            LinearLayout line = ui.row();
            if (row == 1) {
                int row1Pad = ui.dp(ImeLayout.ROW1_HORIZONTAL_PADDING_DP);
                line.setPadding(row1Pad, 0, row1Pad, 0);
            }
            if (row == 2) {
                moreSymbolsKey = addTouchDownKey(line, "#+=", ImeLayout.SHIFT_KEY_WEIGHT, ROSE, false,
                        symbolRowResetters, v -> {
                    moreSymbols = !moreSymbols;
                    updateSymbolKeys();
                });
            }
            String template = row == 1 ? MORE_SYMBOLS[1] : SYMBOLS[row];
            symbolKeys[row] = new Button[template.length()];
            symbolKeyResetters[row] = new Runnable[template.length()];
            for (int col = 0; col < template.length(); col++) {
                symbolKeys[row][col] = addTouchDownKey(line, String.valueOf(template.charAt(col)),
                        ImeLayout.LETTER_KEY_WEIGHT, PAPER, true, symbolRowResetters,
                        v -> punctuation(((Button) v).getText().toString()));
                symbolKeyResetters[row][col] = symbolRowResetters.get(symbolRowResetters.size() - 1);
            }
            if (row == 2) addBackspace(line, symbolRowResetters);
            symbolRows.addView(line);
        }

        var controls = ui.row();
        symbolsKey = addTouchDownKey(controls, "123", ImeLayout.SYMBOLS_KEY_WEIGHT, ROSE, false,
                controlRowResetters, v -> toggleSymbols());
        langKey = addTouchDownKey(controls, "中", ImeLayout.LANG_KEY_WEIGHT, ROSE, false, controlRowResetters, v -> {
            if (policy.directOnly() || !flushRaw()) return;
            fieldChinese = !fieldChinese;
            if (policy.persistsLanguagePreference()) preferChinese = fieldChinese;
            symbols = moreSymbols = shift = locked = false;
            updateKeyboard();
            reset();
        });
        comma = addTouchDownKey(controls, ",", ImeLayout.COMMA_KEY_WEIGHT, PAPER, true, controlRowResetters,
                v -> punctuation(comma.getText().toString()));
        spaceKey = addKey(controls, "空格", ImeLayout.SPACE_KEY_WEIGHT, PAPER, v -> {
            if (!spaceKeyState.shouldRunClick()) return;
            settleBeforeKeyDown(spaceKey);
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            pressSpace();
        });
        spaceKey.setTextColor(MUTED);
        spaceKey.setTouchHandler(this::slideSpace);
        Runnable resetSpace = () -> {
            spacebar.onCancel();
            if (spaceKeyState.onCancel()) spaceKey.setPressed(false);
        };
        spaceKey.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { resetSpace.run(); }
        });
        controlRowResetters.add(resetSpace);
        period = addTouchDownKey(controls, ".", ImeLayout.PERIOD_KEY_WEIGHT, PAPER, true, controlRowResetters,
                v -> punctuation(period.getText().toString()));
        apostropheKey = addTouchDownKey(controls, "'", ImeLayout.APOSTROPHE_KEY_WEIGHT, ROSE, true,
                controlRowResetters, v -> {
            if (state.active()) step('\'', -1);
            else commit("'");
        });
        apostropheResetter = controlRowResetters.get(controlRowResetters.size() - 1);
        apostropheKey.setContentDescription("分词撇号");
        enterKey = addTouchDownKey(controls, "", ImeLayout.ENTER_KEY_WEIGHT, INK, false, controlRowResetters,
                v -> enter());

        keys.addView(letterRows);
        keys.addView(symbolRows);
        keys.addView(controls);
    }

    private void addBackspace(LinearLayout line, List<Runnable> resetters) {
        var back = ui.keyIconButton(R.drawable.ic_backspace, "退格", ROSE, null);
        back.setBackground(ui.ripple(ROSE, 10, 1, BORDER));
        int driftSlop = Math.max(touchSlop * 2, ui.dp(KeyTouch.BACKSPACE_DRIFT_SLOP_DP));
        resetters.add(ui.attachRepeatingKey(back, this::backspace, driftSlop, settlePendingKeys));
        line.addView(back, ui.cell(ImeLayout.BACKSPACE_KEY_WEIGHT, keyHeight()));
    }

    private void pressLetter(Button key) {
        String text = key.getText().toString();
        if (text.isEmpty()) return;
        if (chinese()) step(text.charAt(0), -1);
        else commit(text);
        if (shift && !locked) {
            shift = false;
            updateShift();
        }
    }

    private void updateShift() {
        int index = 0;
        for (String row : LETTERS) {
            for (int i = 0; i < row.length(); i++) {
                char key = row.charAt(i);
                letterKeys[index++].setText(String.valueOf(shift ? Character.toUpperCase(key) : key));
            }
        }
        shiftKey.setText(locked ? "⇪" : shift ? "⇧" : "↑");
        int shiftState = locked ? 2 : shift ? 1 : 0;
        if (!(shiftKey.getTag() instanceof Integer current && current == shiftState)) {
            if (locked) {
                shiftKey.setTextColor(GOLD);
                shiftKey.setBackground(ui.ripple(INK, 10));
            } else if (shift) {
                shiftKey.setTextColor(INK);
                shiftKey.setBackground(ui.ripple(GOLD, 10, 2, GOLD_BORDER));
            } else {
                shiftKey.setTextColor(INK);
                shiftKey.setBackground(ui.ripple(ROSE, 10, 1, BORDER));
            }
            shiftKey.setTag(shiftState);
        }
        shiftKey.setContentDescription(locked ? "大写锁定" : "切换大小写");
    }

    private void updateSymbolKeys() {
        chineseSymbols = chineseMarks();
        String[] layout = chineseSymbols
                ? (moreSymbols ? MORE_CHINESE_SYMBOLS : CHINESE_SYMBOLS)
                : (moreSymbols ? MORE_SYMBOLS : SYMBOLS);
        moreSymbolsKey.setText(moreSymbols ? "123" : "#+=");
        for (int row = 0; row < symbolKeys.length; row++) {
            String chars = layout[row];
            Button[] buttons = symbolKeys[row];
            for (int col = 0; col < buttons.length; col++) {
                Button key = buttons[col];
                if (col < chars.length()) {
                    key.setText(String.valueOf(chars.charAt(col)));
                    if (key.getVisibility() != View.VISIBLE) key.setVisibility(View.VISIBLE);
                } else if (key.getVisibility() != View.GONE) {
                    if (symbolKeyResetters != null && symbolKeyResetters[row][col] != null) {
                        symbolKeyResetters[row][col].run();
                    }
                    key.setVisibility(View.GONE);
                }
            }
        }
    }

    private void updateKeyboard() {
        if (symbols && letterRows.getVisibility() != View.GONE) {
            cancelResetters(letterRowResetters);
        }
        if (!symbols && symbolRows.getVisibility() != View.GONE) {
            cancelResetters(symbolRowResetters);
        }
        boolean showApostrophe = ImeLayout.showApostropheKey(chinese(), symbols);
        if (!showApostrophe && apostropheKey.getVisibility() != View.GONE && apostropheResetter != null) {
            apostropheResetter.run();
        }
        letterRows.setVisibility(symbols ? View.GONE : View.VISIBLE);
        symbolRows.setVisibility(symbols ? View.VISIBLE : View.GONE);
        if (symbols) updateSymbolKeys();
        else updateShift();
        symbolsKey.setText(symbols ? "ABC" : "123");
        langKey.setVisibility(policy.directOnly() ? View.GONE : View.VISIBLE);
        langKey.setText(chinese() ? "中" : "英");
        apostropheKey.setVisibility(showApostrophe ? View.VISIBLE : View.GONE);
        float spaceWeight = ImeLayout.spaceKeyWeight(showApostrophe);
        var spaceParams = (LinearLayout.LayoutParams) spaceKey.getLayoutParams();
        if (spaceParams.weight != spaceWeight) {
            spaceParams.weight = spaceWeight;
            spaceKey.setLayoutParams(spaceParams);
        }
        updateControls();
    }

    private void pressSpace() {
        if (!pending.isEmpty()) flushRaw();
        else if (state.active() && state.words().length > 0) step(' ', 0);
        else if (state.active()) submit(state.input() + " ", "");
        else commit(" ");
    }

    private void applySpaceSteps(int steps) {
        if (steps == 0 || engineVersion == null || !state.active()) return;
        int direction = steps < 0 ? Rime.LEFT : Rime.RIGHT;
        for (int i = 0; i < Math.abs(steps); i++) {
            state = Rime.step(direction, -1);
        }
        refresh();
    }

    private boolean slideSpace(View key, MotionEvent event) {
        if (!key.isEnabled()) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            boolean canSlide = engineVersion != null && state.active() && pending.isEmpty();
            KeyTouch.SpaceDownAction down = spaceKeyState.onDown(canSlide);
            if (down == KeyTouch.SpaceDownAction.NONE) return true;
            settleBeforeKeyDown(key);
            key.drawableHotspotChanged(event.getX(), event.getY());
            key.setPressed(true);
            key.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            key.playSoundEffect(SoundEffectConstants.CLICK);
            if (down == KeyTouch.SpaceDownAction.DISPATCH_NOW) {
                pressSpace();
            } else {
                spacebar.onDown(event.getX());
            }
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (spaceKeyState.isSlideActive()) {
                var update = spacebar.onMoveOrUp(event.getX(), event.getY(), key.getHeight(),
                        touchSlop, ui.dp(14), false);
                applySpaceSteps(update.steps());
            }
            return spaceKeyState.isActive();
        }
        if (action == MotionEvent.ACTION_UP) {
            boolean click = false;
            if (spaceKeyState.isSlideActive()) {
                var update = spacebar.onMoveOrUp(event.getX(), event.getY(), key.getHeight(),
                        touchSlop, ui.dp(14), true);
                applySpaceSteps(update.steps());
                click = update.click();
            }
            if (spaceKeyState.onUp()) key.setPressed(false);
            if (click) pressSpace();
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            spacebar.onCancel();
            if (spaceKeyState.onCancel()) key.setPressed(false);
            return true;
        }
        return false;
    }

    private boolean isLandscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private int keyHeight() {
        Configuration config = getResources().getConfiguration();
        return ImeLayout.keyHeightDp(config.orientation == Configuration.ORIENTATION_LANDSCAPE, config.screenHeightDp);
    }

    private Ui.KeyButton addKey(LinearLayout line, String title, float weight, int color, View.OnClickListener click) {
        int size = title.length() == 1 ? 21 : 15;
        Ui.KeyButton key = ui.keyButton(title, color, size, click);
        if (color == PAPER) key.setElevation(ui.dp(1));
        if (color != INK) key.setBackground(ui.ripple(color, 10, 1, BORDER));
        line.addView(key, ui.cell(weight, keyHeight()));
        return key;
    }

    private Button addTouchDownKey(LinearLayout line, String title, float weight, int color,
                                   boolean preview, List<Runnable> resetters, View.OnClickListener click) {
        Ui.KeyButton key = addKey(line, title, weight, color, null);
        resetters.add(ui.attachTouchDown(key, click, preview ? keyPreview : null, settlePendingKeys));
        return key;
    }

    private void toggleSymbols() {
        symbols = !symbols;
        moreSymbols = false;
        shift = locked;
        updateKeyboard();
        refresh();
    }

    private boolean chineseMarks() {
        if (!chinese()) return false;
        if (!pendingInput.isEmpty()) return !state.kind().equals("english");
        if (!state.active()) return true;
        return state.words().length > 0 && !state.words()[0].equals(state.input());
    }

    private void updateControls() {
        enterKey.setText(enterLabel());
        boolean fullWidth = chineseMarks();
        comma.setText(fullWidth ? "，" : ",");
        boolean decimal = afterDigit && !state.active() && pending.isEmpty();
        period.setText(fullWidth && !decimal ? "。" : ".");
    }

    private void step(int key, int index) {
        if (!pending.isEmpty() && !flushRaw()) return;
        String input = state.input();
        if (engineVersion == null) {
            state = state.editRaw(key);
            refresh();
            return;
        }
        state = Rime.step(key, index);
        if (state.commit().isEmpty()) {
            refresh();
            return;
        }
        String mark = index >= 0 && key != 0 && key != ' ' ? String.valueOf((char) key) : "";
        submit(state.commit() + mark, input);
    }

    private boolean flushRaw() {
        return pending.isEmpty() ? submit(state.input(), "") : submit(pending, pendingInput);
    }

    private boolean submit(String text, String input) {
        if (text.isEmpty()) return true;
        if (!commit(text)) {
            pending = text;
            pendingInput = input;
            refresh();
            return false;
        }
        if (!input.isEmpty()) {
            latin = state.kind().equals("english");
            if (!policy.noLearning() && transcript == null) {
                EditorInfo info = getCurrentInputEditorInfo();
                JizhuEventReporter.get(this).accepted(session, info == null ? null : info.packageName,
                        input, state, engineVersion);
            }
        } else if (state.active()) {
            latin = true;
            boolean wasBlocked = rimeBlocked;
            clearRime(true);
            if (wasBlocked != rimeBlocked && keys != null) updateKeyboard();
        } else if (pending.isEmpty()) {
            // Standalone punctuation leaves the existing candidates and language context alone.
            return true;
        }
        clearPreview();
        return true;
    }

    private boolean commit(String text) {
        if (transcript != null) {
            replaceDraft(text);
        } else {
            var connection = getCurrentInputConnection();
            if (connection == null || !connection.commitText(text, 1)) return false;
            selection.onCommit(text.length());
        }
        boolean digit = chinese() && !text.isEmpty() && Character.isDigit(text.charAt(text.length() - 1));
        if (afterDigit != digit) {
            afterDigit = digit;
            updateControls();
        }
        return true;
    }

    private void punctuation(String text) {
        if (!chinese()) {
            commit(text);
        } else if (!pending.isEmpty()) {
            if (!pending.endsWith(text)) pending += text;
            flushRaw();
        } else if (!state.active()) submit(text, "");
        else if (state.words().length == 0) submit(state.input() + text, "");
        else step(text.charAt(0), 0);
    }

    private void backspace() {
        if (!pending.isEmpty()) reset();
        else if (state.active()) step(Rime.BACKSPACE, -1);
        else if (transcript != null) replaceDraft("");
        else {
            var connection = getCurrentInputConnection();
            if (connection == null) return;
            if (selection.hasSelection()) commit("");
            else {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL);
                selection.onKeyBackspace();
            }
        }
    }

    private String enterLabel() {
        if (!pending.isEmpty()) return "重试";
        if (state.active()) return "原文";
        if (transcript != null) return "确认";
        EditorInfo info = getCurrentInputEditorInfo();
        if (info == null || (info.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return "换行";
        return switch (info.imeOptions & EditorInfo.IME_MASK_ACTION) {
            case EditorInfo.IME_ACTION_DONE -> "完成";
            case EditorInfo.IME_ACTION_NEXT -> "下一项";
            case EditorInfo.IME_ACTION_SEARCH -> "搜索";
            case EditorInfo.IME_ACTION_SEND -> "发送";
            case EditorInfo.IME_ACTION_GO -> "前往";
            default -> "换行";
        };
    }

    private void enter() {
        if (state.active() || !pending.isEmpty()) flushRaw();
        else if (transcript != null) confirmVoice();
        else if (!sendDefaultEditorAction(true)) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
            selection.onEnter();
        }
    }

    private void replaceDraft(String text) {
        if (draft == null) return;
        suggestion = null;
        int from = Math.min(draft.getSelectionStart(), draft.getSelectionEnd());
        int to = Math.max(draft.getSelectionStart(), draft.getSelectionEnd());
        if (from < 0) from = to = draft.length();
        if (from == to && from > 0 && text.isEmpty()) {
            from = SelectionTracker.previousGraphemeStart(draft.getText(), from);
        }
        draft.getText().replace(from, to, text);
        draft.setSelection(from + text.length());
        snapshotDraft();
        refresh();
    }

    private void snapshotDraft() {
        if (draft == null || !DictationState.isActive(recording != null, transcript != null)) return;
        CharSequence text = draft.getText();
        dictation.snapshot(text == null ? "" : text, draft.getSelectionStart(), draft.getSelectionEnd());
    }

    private void applyDraftState() {
        if (draft == null || !DictationState.isActive(recording != null, transcript != null)) return;
        draft.setText(dictation.text());
        int start = dictation.selectionStart();
        int end = dictation.selectionEnd();
        if (start == end) draft.setSelection(start);
        else draft.setSelection(start, end);
    }

    private static int toAndroidVisibility(DictationState.Visibility visibility) {
        return switch (visibility) {
            case VISIBLE -> View.VISIBLE;
            case INVISIBLE -> View.INVISIBLE;
            case GONE -> View.GONE;
        };
    }

    private void syncDraftViews() {
        DictationState.ViewState viewState = DictationState.viewState(recording != null, transcript != null);
        if (draft != null) {
            draft.setVisibility(toAndroidVisibility(viewState.draftVisibility()));
            draft.setEnabled(viewState.draftEnabled());
        }
        if (keys != null) {
            keys.setVisibility(toAndroidVisibility(viewState.keysVisibility()));
        }
    }

    private void startVoice() {
        if (policy.directOnly() || recording != null) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            android.widget.Toast.makeText(this, "请先允许使用麦克风", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        recording = new Dictation();
        listening = false;
        cancelKeyInteractions();
        dictation.setText("正在加载离线模型…");
        if (draft != null) draft.setText(dictation.text());
        refresh();
        recording.start(getApplicationContext(), partial -> {
            dictation.setText(partial);
            if (draft != null) {
                draft.setText(partial);
                draft.setSelection(draft.length());
            }
            if (!listening) {
                listening = true;
                refresh();
            }
        }, result -> {
            if (result.text().isEmpty()) {
                voiceError("没有听清，请再试一次");
                return;
            }
            recording = null;
            transcript = result;
            dictation.setText(result.text());
            if (draft != null) {
                draft.setText(result.text());
                draft.setSelection(draft.length());
            }
            if (keys != null) updateKeyboard();
            refresh();
            if (!policy.noLearning()) {
                EditorInfo info = getCurrentInputEditorInfo();
                JizhuEventReporter.get(this).suggest(info == null ? null : info.packageName, result.text(), match -> {
                    if (policy.noLearning() || transcript != result || draft == null
                            || !draft.getText().toString().equals(result.text())) return;
                    suggestion = match;
                    refresh();
                });
            }
        }, () -> voiceError("听写启动失败，请检查麦克风和设备存储"));
    }

    private void voiceError(String message) {
        cancelVoice();
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void stopRecording() {
        if (recording != null) recording.cancel();
        recording = null;
        listening = false;
        if (transcript == null) {
            dictation.clear();
            if (draft != null) draft.setText("");
            reset();
        } else {
            refresh();
        }
    }

    private void cancelVoice() {
        if (recording != null) recording.cancel();
        recording = null;
        listening = false;
        boolean editing = transcript != null;
        transcript = null;
        suggestion = null;
        dictation.clear();
        if (draft != null) {
            draft.setText("");
            if (editing && keys != null) updateKeyboard();
        }
        reset();
    }

    private void confirmVoice() {
        String edited = (draft != null ? draft.getText().toString() : dictation.text()).trim();
        if (edited.isEmpty()) {
            voiceError("已取消空白听写");
            return;
        }
        var connection = getCurrentInputConnection();
        if (connection == null || !connection.commitText(edited, 1)) {
            android.widget.Toast.makeText(this, "写入失败，请重试", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        selection.onCommit(edited.length());
        if (!policy.noLearning()) {
            EditorInfo info = getCurrentInputEditorInfo();
            JizhuEventReporter.get(this).dictated(info == null ? null : info.packageName, transcript, edited);
        }
        cancelVoice();
    }

    private void choice(String text, int color, View.OnClickListener action) {
        Button button;
        if (activeCandidates < candidatePool.size()) {
            button = candidatePool.get(activeCandidates);
            button.setText(text);
            ui.setButtonColor(button, color);
            button.setOnClickListener(action);
            button.setEnabled(true);
            if (button.getVisibility() != View.VISIBLE) button.setVisibility(View.VISIBLE);
            button.setPressed(false);
            button.jumpDrawablesToCurrentState();
        } else {
            button = ui.button(text, color, 18, action);
            button.setPadding(ui.dp(13), 0, ui.dp(13), 0);
            var params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, ui.dp(ImeLayout.candidateBarHeightDp(isLandscape())));
            params.setMargins(ui.dp(2), 0, ui.dp(2), 0);
            candidates.addView(button, params);
            candidatePool.add(button);
        }
        activeCandidates++;
    }

    private void setPreeditText(String text, String hint) {
        preedit.setText(text);
        if (hint == null || hint.isEmpty()) {
            preeditHint.setText("");
            preeditHint.setVisibility(View.GONE);
        } else {
            preeditHint.setText(hint);
            preeditHint.setVisibility(View.VISIBLE);
        }
        preeditScroll.removeCallbacks(scrollPreedit);
        preeditScroll.post(scrollPreedit);
    }

    private void scrollPreeditToCaret() {
        if (preedit == null || preeditScroll == null) return;
        int viewport = preeditScroll.getWidth();
        int content = preedit.getWidth();
        if (viewport <= 0 || content <= viewport) {
            preeditScroll.scrollTo(0, 0);
            return;
        }
        CharSequence raw = preedit.getText();
        String text = raw == null ? "" : raw.toString();
        int caretIndex = text.indexOf('│');
        int offset = caretIndex >= 0 ? caretIndex : text.length();
        float caretX;
        var layout = preedit.getLayout();
        if (layout != null && offset <= layout.getText().length()) {
            caretX = layout.getPrimaryHorizontal(offset) + preedit.getPaddingLeft();
        } else {
            caretX = preedit.getPaint().measureText(text, 0, Math.min(offset, text.length())) + preedit.getPaddingLeft();
        }
        int target = ImeLayout.caretScrollX(preeditScroll.getScrollX(), viewport, content, caretX, ui.dp(24));
        preeditScroll.scrollTo(target, 0);
    }

    private void refresh() {
        syncDraftViews();
        if (candidates == null) return;
        activeCandidates = 0;
        strip.scrollTo(0, 0);
        boolean idle = recording == null && pending.isEmpty() && !state.active() && transcript == null;
        toolbar.setVisibility(idle ? View.VISIBLE : View.GONE);
        preeditBar.setVisibility(idle ? View.GONE : View.VISIBLE);
        candidateBar.setVisibility(idle ? View.GONE : View.VISIBLE);
        cancel.setVisibility(state.active() || !pending.isEmpty() ? View.VISIBLE : View.GONE);
        previous.setVisibility(pending.isEmpty() && (state.previous() || state.next()) ? View.VISIBLE : View.GONE);
        next.setVisibility(previous.getVisibility());
        previous.setEnabled(state.previous());
        next.setEnabled(state.next());
        previous.setAlpha(state.previous() ? 1f : 0.3f);
        next.setAlpha(state.next() ? 1f : 0.3f);
        if (symbols && chineseSymbols != chineseMarks()) updateSymbolKeys();
        updateControls();
        if (recording != null) {
            setPreeditText("离线听写", "");
            if (listening) choice("说完了", GOLD, v -> {
                v.setEnabled(false);
                recording.finish();
            });
            choice("取消", ROSE, v -> cancelVoice());
        } else if (!pending.isEmpty()) {
            setPreeditText("写入失败，点文字重试", "");
            choice(pending, GOLD, v -> flushRaw());
        } else if (state.active()) {
            String hint = engineVersion != null ? state.hint() : loading ? "加载中，空格直输" : "词库加载失败，原文直输";
            setPreeditText(state.preedit(), hint);
            for (int i = 0; i < state.words().length; ++i) {
                final int index = i;
                choice(state.words()[i], i == 0 ? GOLD : 0, v -> step(0, index));
            }
            if (!Arrays.asList(state.words()).contains(state.input())) {
                choice(state.input(), ROSE, v -> flushRaw());
            }
        } else if (transcript != null) {
            setPreeditText("点文字可修改", "");
            choice("确认上屏", GOLD, v -> confirmVoice());
            if (suggestion != null && draft != null) {
                boolean original = draft.getText().toString().equals(transcript.text());
                choice(original ? "常用改法" : "还原原文", ROSE, v -> {
                    if (draft == null) return;
                    draft.setText(original ? suggestion : transcript.text());
                    draft.setSelection(draft.length());
                    snapshotDraft();
                    refresh();
                });
            }
            choice("重说", PAPER, v -> {
                cancelVoice();
                startVoice();
            });
            choice("取消", ROSE, v -> cancelVoice());
        } else {
            updateToolbar();
        }
        for (int i = activeCandidates; i < candidatePool.size(); i++) {
            Button unused = candidatePool.get(i);
            if (unused.getVisibility() != View.GONE) {
                unused.setVisibility(View.GONE);
                unused.setOnClickListener(null);
            }
        }
    }

    private void initToolbar() {
        var mark = new android.widget.ImageView(this);
        mark.setImageResource(R.drawable.ic_jizhu_icon);
        toolbar.addView(mark, ui.dp(31), ui.dp(31));
        modeLabel = ui.label("", 15);
        modeLabel.setPadding(ui.dp(5), 0, 0, 0);
        toolbar.addView(modeLabel, new LinearLayout.LayoutParams(0, -2, 1));
        toolbar.addView(ui.iconButton(R.drawable.ic_keyboard, "切换键盘", 0,
                v -> getSystemService(InputMethodManager.class).showInputMethodPicker()),
                ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP), ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        toolbar.addView(ui.iconButton(R.drawable.ic_settings, "设置", 0, v ->
                startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))),
                ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP), ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        voiceButton = ui.button("听写", GOLD, 15, v -> startVoice());
        ui.icon(voiceButton, R.drawable.ic_mic);
        voiceButton.setPadding(ui.dp(15), 0, ui.dp(15), 0);
        toolbar.addView(voiceButton, -2, ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
    }

    private void updateToolbar() {
        modeLabel.setText(policy.modeLabel(
                fieldChinese && !policy.directOnly(), engineVersion != null, loading, rimeBlocked));
        voiceButton.setVisibility(policy.directOnly() ? View.GONE : View.VISIBLE);
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (shouldReleaseVoiceModel(level)) Dictation.releaseModel();
    }

    @SuppressWarnings("deprecation") // Keep RUNNING_LOW/CRITICAL for API 26-33 alongside BACKGROUND on API 34+.
    static boolean shouldReleaseVoiceModel(int level) {
        return level >= TRIM_MEMORY_BACKGROUND
                || level == TRIM_MEMORY_RUNNING_LOW
                || level == TRIM_MEMORY_RUNNING_CRITICAL;
    }

    @Override public void onDestroy() {
        destroyed = true;
        cancelKeyInteractions();
        cancelVoice();
        Dictation.releaseModel();
        super.onDestroy();
    }
}
