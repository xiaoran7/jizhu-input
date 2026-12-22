package dev.tanner.jizhu;

import android.content.Intent;
import android.Manifest;
import android.content.pm.PackageManager;
import android.inputmethodservice.InputMethodService;
import android.text.InputType;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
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
    private KeyPreview keyPreview;
    private LinearLayout keys;
    private LinearLayout letterRows;
    private LinearLayout symbolRows;
    private Button[] letterKeys;
    private Button[][] symbolKeys;
    private Button apostropheKey;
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
    private Button enterKey;
    private int expectedCursor;
    private boolean hasSelection;
    private boolean latin;
    private boolean afterDigit;
    private TextView preedit;
    private Rime.State state = Rime.IDLE;
    private String engineVersion;
    private boolean loading = true;
    private boolean destroyed;
    private String session;
    private boolean preferChinese = true;
    private boolean direct;
    private boolean symbols;
    private boolean moreSymbols;
    private boolean chineseSymbols;
    private boolean shift;
    private boolean locked;
    private float spaceOrigin;
    private boolean sliding;
    private String pending = "";
    private String pendingInput = "";
    private Dictation recording;
    private Dictation.Result transcript;
    private String suggestion;
    private EditText draft;
    private boolean listening;

    @Override public void onCreate() {
        super.onCreate();
        ui = new Ui(this);
        Rime.prepare(getApplicationContext(), version -> {
            if (destroyed) return;
            engineVersion = version;
            loading = false;
            if (version != null) {
                Rime.clear(latin);
                // Reuse the visible composition. A field change or cancellation already cleared it.
                if (chinese() && pending.isEmpty()) {
                    for (char letter : state.input().toCharArray()) state = Rime.step(letter, -1);
                }
            }
            refresh();
        });
        JizhuEventReporter.get(this).retry();
    }

    @Override public void onStartInput(EditorInfo info, boolean restarting) {
        super.onStartInput(info, restarting);
        int kind = info.inputType & InputType.TYPE_MASK_CLASS;
        int variation = info.inputType & InputType.TYPE_MASK_VARIATION;
        boolean numeric = kind == InputType.TYPE_CLASS_NUMBER || kind == InputType.TYPE_CLASS_PHONE
                || kind == InputType.TYPE_CLASS_DATETIME;
        direct = kind != InputType.TYPE_CLASS_TEXT || switch (variation) {
            case InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
                 InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
                 InputType.TYPE_TEXT_VARIATION_FILTER, InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT -> false;
            default -> true;
        }
                || (info.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0;
        session = UUID.randomUUID().toString();
        expectedCursor = Math.min(info.initialSelStart, info.initialSelEnd);
        hasSelection = info.initialSelStart != info.initialSelEnd;
        shift = locked = moreSymbols = false;
        symbols = numeric;
        cancelVoice();
        if (keys != null) updateKeyboard();
    }

    @Override public void onUpdateSelection(int oldStart, int oldEnd, int start, int end,
                                            int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldStart, oldEnd, start, end, candidatesStart, candidatesEnd);
        if (start == oldStart && end == oldEnd) return;
        boolean ownCommit = !hasSelection && start == end && start == expectedCursor;
        hasSelection = start != end;
        expectedCursor = Math.min(start, end);
        if (!direct && !ownCommit) cancelVoice();
    }

    @Override public void onFinishInputView(boolean finishingInput) {
        dismissPreview();
        cancelVoice();
        super.onFinishInputView(finishingInput);
    }

    @Override public void onFinishInput() {
        dismissPreview();
        cancelVoice();
        super.onFinishInput();
    }

    private void dismissPreview() {
        if (keyPreview != null) keyPreview.dismiss();
    }

    private void reset() {
        latin = afterDigit = false;
        if (engineVersion != null) Rime.clear(false);
        clearPreview();
    }

    private void clearPreview() {
        state = Rime.IDLE;
        pending = pendingInput = "";
        refresh();
    }

    @Override public boolean onEvaluateFullscreenMode() { return false; }

    private void applyKeyboardInsets(View root, WindowInsets insets) {
        int bottom = 0;
        if (insets != null) {
            // Android can draw the IME switcher in a caption bar above the gesture area.
            bottom = android.os.Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(WindowInsets.Type.systemBars()).bottom
                    : insets.getSystemWindowInsetBottom();
        }
        root.setPadding(ui.dp(4), 0, ui.dp(4), ui.dp(5) + bottom);
    }

    @Override public View onCreateInputView() {
        dismissPreview();
        keyPreview = new KeyPreview(ui);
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
        root.addView(draft, -1, -2);
        toolbar = ui.row();
        toolbar.setPadding(ui.dp(8), 0, ui.dp(4), 0);
        initToolbar();
        root.addView(toolbar, -1, ui.dp(64));
        preedit = ui.label("", 14);
        preedit.setTextColor(MUTED);
        preedit.setSingleLine();
        preedit.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        preedit.setEllipsize(android.text.TextUtils.TruncateAt.START);
        root.addView(preedit, -1, ui.dp(22));
        candidateBar = ui.row();
        strip = new HorizontalScrollView(this);
        strip.setHorizontalScrollBarEnabled(false);
        candidates = ui.row();
        strip.addView(candidates);
        candidateBar.addView(strip, new LinearLayout.LayoutParams(0, -1, 1));
        previous = ui.button("‹", 0, 24, v -> step(Rime.PREVIOUS, -1));
        next = ui.button("›", 0, 24, v -> step(Rime.NEXT, -1));
        cancel = ui.button("×", 0, 19, v -> reset());
        previous.setContentDescription("上一页");
        next.setContentDescription("下一页");
        cancel.setContentDescription("取消组词");
        for (Button button : new Button[]{previous, next, cancel}) {
            candidateBar.addView(button, ui.dp(38), -1);
        }
        root.addView(candidateBar, -1, ui.dp(42));
        keys = ui.column();
        root.addView(keys);
        initKeys();
        updateKeyboard();
        refresh();
        return root;
    }

    private boolean chinese() { return preferChinese && !direct; }

    private void initKeys() {
        letterRows = ui.column();
        letterKeys = new Button[26];
        int letterIndex = 0;
        for (int row = 0; row < LETTERS.length; row++) {
            LinearLayout line = ui.row();
            if (row == 1) line.setPadding(ui.dp(16), 0, ui.dp(16), 0);
            if (row == 2) {
                apostropheKey = addCharKey(line, "'", 1.5f, ROSE, () -> {
                    if (state.active()) step('\'', -1);
                    else commit("'");
                });
                shiftKey = add(line, "↑", 1.2f, ROSE, v -> {
                    shift = !shift;
                    locked = false;
                    updateShift();
                });
                shiftKey.setContentDescription("切换大小写");
                shiftKey.setOnLongClickListener(v -> {
                    shift = locked = true;
                    updateShift();
                    return true;
                });
                Ui.hapticOnPress(shiftKey);
            }
            for (char keyChar : LETTERS[row].toCharArray()) {
                Button key = addCharKey(line, String.valueOf(keyChar), 1, PAPER, null);
                ui.bindKeyTouch(key, keyPreview, () -> pressLetter(key));
                letterKeys[letterIndex++] = key;
            }
            if (row == 2) addBackspace(line);
            letterRows.addView(line);
        }

        symbolRows = ui.column();
        symbolKeys = new Button[SYMBOLS.length][];
        for (int row = 0; row < SYMBOLS.length; row++) {
            LinearLayout line = ui.row();
            if (row == 1) line.setPadding(ui.dp(16), 0, ui.dp(16), 0);
            if (row == 2) {
                moreSymbolsKey = add(line, "#+=", 1.5f, ROSE, v -> {
                    moreSymbols = !moreSymbols;
                    updateSymbolKeys();
                });
                Ui.hapticOnPress(moreSymbolsKey);
            }
            int count = row == 1 ? MORE_SYMBOLS[1].length() : SYMBOLS[row].length();
            symbolKeys[row] = new Button[count];
            for (int col = 0; col < count; col++) {
                Button key = addCharKey(line, "", 1, PAPER, null);
                ui.bindKeyTouch(key, keyPreview, () -> punctuation(key.getText().toString()));
                symbolKeys[row][col] = key;
            }
            if (row == 2) addBackspace(line);
            symbolRows.addView(line);
        }

        var controls = ui.row();
        symbolsKey = add(controls, "123", 1.5f, ROSE, v -> toggleSymbols());
        Ui.hapticOnPress(symbolsKey);
        langKey = add(controls, "中", 1.25f, ROSE, v -> {
            if (!flushRaw()) return;
            preferChinese = !preferChinese;
            symbols = moreSymbols = shift = locked = false;
            updateKeyboard();
            reset();
        });
        Ui.hapticOnPress(langKey);
        comma = addCharKey(controls, ",", 1, PAPER, () -> punctuation(comma.getText().toString()));
        var space = add(controls, "空格", 3.5f, PAPER, v -> {
            if (!pending.isEmpty()) flushRaw();
            else if (state.active() && state.words().length > 0) step(' ', 0);
            else if (state.active()) submit(state.input() + " ", "");
            else commit(" ");
        });
        space.setTextColor(MUTED);
        space.setOnTouchListener(this::slideSpace);
        period = addCharKey(controls, ".", 1, PAPER, () -> punctuation(period.getText().toString()));
        enterKey = add(controls, "", 1.85f, INK, v -> enter());
        Ui.hapticOnPress(enterKey);

        keys.addView(letterRows);
        keys.addView(symbolRows);
        keys.addView(controls);
    }

    private void addBackspace(LinearLayout line) {
        var back = ui.iconButton(R.drawable.ic_backspace, "退格", ROSE, v -> backspace());
        Runnable repeat = new Runnable() {
            @Override public void run() {
                if (!back.isShown() || !back.isPressed()) return;
                backspace();
                back.postDelayed(this, 65);
            }
        };
        back.setOnLongClickListener(v -> {
            repeat.run();
            return true;
        });
        back.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) v.removeCallbacks(repeat);
            return false;
        });
        line.addView(back, ui.cell(1.5f, keyHeight()));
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
        ui.setButtonColor(shiftKey, shift ? GOLD : ROSE);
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
                    key.setVisibility(View.GONE);
                }
            }
        }
    }

    private void updateKeyboard() {
        letterRows.setVisibility(symbols ? View.GONE : View.VISIBLE);
        symbolRows.setVisibility(symbols ? View.VISIBLE : View.GONE);
        apostropheKey.setVisibility(chinese() ? View.VISIBLE : View.GONE);
        if (symbols) updateSymbolKeys();
        else updateShift();
        symbolsKey.setText(symbols ? "ABC" : "123");
        langKey.setVisibility(direct ? View.GONE : View.VISIBLE);
        langKey.setText(chinese() ? "中" : "英");
        updateControls();
    }

    private boolean slideSpace(View key, MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) key.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        if (engineVersion == null || !state.active() || !pending.isEmpty()) return false;
        if (action == MotionEvent.ACTION_DOWN) {
            spaceOrigin = event.getX();
            sliding = false;
            key.setPressed(true);
        } else if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            int distance = ui.dp(14);
            int delta = (int) ((event.getX() - spaceOrigin) / distance);
            if (delta != 0) {
                sliding = true;
                spaceOrigin += delta * distance;
                for (int i = 0; i < Math.abs(delta); i++) {
                    state = Rime.step(delta < 0 ? Rime.LEFT : Rime.RIGHT, -1);
                }
                refresh();
            }
            if (action == MotionEvent.ACTION_UP && !sliding && event.getY() >= 0 && event.getY() < key.getHeight()) {
                key.performClick();
            }
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) key.setPressed(false);
        return true;
    }

    private int keyHeight() {
        return getResources().getConfiguration().orientation == 2 ? 34 : 48;
    }

    private Button add(LinearLayout line, String title, float weight, int color, View.OnClickListener click) {
        int size = title.length() == 1 ? 21 : 15;
        Button key = ui.button(title, color, size, click);
        if (color == PAPER) key.setElevation(ui.dp(1));
        line.addView(key, ui.cell(weight, keyHeight()));
        return key;
    }

    private Button addCharKey(LinearLayout line, String title, float weight, int color, Runnable action) {
        Button key = ui.button(title, color, 21, null);
        if (color == PAPER) key.setElevation(ui.dp(1));
        if (action != null) ui.bindKeyTouch(key, keyPreview, action);
        line.addView(key, ui.cell(weight, keyHeight()));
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
            if (!direct && transcript == null) {
                JizhuEventReporter.get(this).accepted(session, getCurrentInputEditorInfo().packageName,
                        input, state, engineVersion);
            }
        } else if (state.active()) {
            latin = true;
            if (engineVersion != null) Rime.clear(true);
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
            if (expectedCursor >= 0) expectedCursor += text.length();
            hasSelection = false;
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
            if (hasSelection) commit("");
            else if (!connection.deleteSurroundingTextInCodePoints(1, 0)) sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL);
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
        else if (!sendDefaultEditorAction(true)) sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
    }

    private void replaceDraft(String text) {
        suggestion = null;
        int from = Math.min(draft.getSelectionStart(), draft.getSelectionEnd());
        int to = Math.max(draft.getSelectionStart(), draft.getSelectionEnd());
        if (from < 0) from = to = draft.length();
        if (from == to && from > 0 && text.isEmpty()) {
            from = Character.offsetByCodePoints(draft.getText(), from, -1);
        }
        draft.getText().replace(from, to, text);
        draft.setSelection(from + text.length());
        refresh();
    }

    private void startVoice() {
        if (direct || recording != null) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            android.widget.Toast.makeText(this, "请先允许使用麦克风", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        recording = new Dictation();
        listening = false;
        dismissPreview();
        draft.setText("正在加载离线模型…");
        draft.setVisibility(View.VISIBLE);
        draft.setEnabled(false);
        keys.setVisibility(View.INVISIBLE);
        refresh();
        recording.start(getApplicationContext(), partial -> {
            draft.setText(partial);
            draft.setSelection(draft.length());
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
            draft.setEnabled(true);
            draft.setText(result.text());
            draft.setSelection(draft.length());
            keys.setVisibility(View.VISIBLE);
            updateKeyboard();
            refresh();
            JizhuEventReporter.get(this).suggest(getCurrentInputEditorInfo().packageName, result.text(), match -> {
                if (transcript != result || !draft.getText().toString().equals(result.text())) return;
                suggestion = match;
                refresh();
            });
        }, () -> voiceError("听写启动失败，请检查麦克风和设备存储"));
    }

    private void voiceError(String message) {
        cancelVoice();
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void cancelVoice() {
        if (recording != null) recording.cancel();
        recording = null;
        boolean editing = transcript != null;
        transcript = null;
        suggestion = null;
        if (draft != null) {
            draft.setText("");
            draft.setVisibility(View.GONE);
            keys.setVisibility(View.VISIBLE);
            if (editing) updateKeyboard();
        }
        reset();
    }

    private void confirmVoice() {
        String edited = draft.getText().toString().trim();
        if (edited.isEmpty()) {
            voiceError("已取消空白听写");
            return;
        }
        var connection = getCurrentInputConnection();
        if (connection == null || !connection.commitText(edited, 1)) {
            android.widget.Toast.makeText(this, "写入失败，请重试", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        JizhuEventReporter.get(this).dictated(getCurrentInputEditorInfo().packageName, transcript, edited);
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
        } else {
            button = ui.button(text, color, 18, action);
            button.setPadding(ui.dp(13), 0, ui.dp(13), 0);
            var params = ui.cell(0, 36);
            params.width = LinearLayout.LayoutParams.WRAP_CONTENT;
            candidates.addView(button, params);
            candidatePool.add(button);
        }
        activeCandidates++;
    }

    private void refresh() {
        if (candidates == null) return;
        activeCandidates = 0;
        strip.scrollTo(0, 0);
        boolean idle = recording == null && pending.isEmpty() && !state.active() && transcript == null;
        toolbar.setVisibility(idle ? View.VISIBLE : View.GONE);
        preedit.setVisibility(idle ? View.GONE : View.VISIBLE);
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
            preedit.setText("离线听写");
            if (listening) choice("说完了", GOLD, v -> {
                v.setEnabled(false);
                recording.finish();
            });
            choice("取消", ROSE, v -> cancelVoice());
        } else if (!pending.isEmpty()) {
            preedit.setText("写入失败，点文字重试");
            choice(pending, GOLD, v -> flushRaw());
        } else if (state.active()) {
            String hint = engineVersion != null ? state.hint() : loading ? "加载中，空格直输" : "词库加载失败，原文直输";
            preedit.setText(state.preedit() + "  " + hint);
            for (int i = 0; i < state.words().length; ++i) {
                final int index = i;
                choice(state.words()[i], i == 0 ? GOLD : 0, v -> step(0, index));
            }
            if (!Arrays.asList(state.words()).contains(state.input())) {
                choice(state.input(), ROSE, v -> flushRaw());
            }
        } else if (transcript != null) {
            preedit.setText("点文字可修改");
            choice("确认上屏", GOLD, v -> confirmVoice());
            if (suggestion != null) {
                boolean original = draft.getText().toString().equals(transcript.text());
                choice(original ? "常用改法" : "还原原文", ROSE, v -> {
                    draft.setText(original ? suggestion : transcript.text());
                    draft.setSelection(draft.length());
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
                v -> getSystemService(InputMethodManager.class).showInputMethodPicker()), ui.dp(46), ui.dp(46));
        toolbar.addView(ui.iconButton(R.drawable.ic_settings, "设置", 0, v ->
                startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))),
                ui.dp(46), ui.dp(46));
        voiceButton = ui.button("听写", GOLD, 15, v -> startVoice());
        ui.icon(voiceButton, R.drawable.ic_mic);
        voiceButton.setPadding(ui.dp(15), 0, ui.dp(15), 0);
        toolbar.addView(voiceButton, -2, ui.dp(42));
    }

    private void updateToolbar() {
        String mode = direct ? "直接输入" : chinese() ? "简体拼音" : "英文";
        if (chinese() && engineVersion == null) mode = loading ? "正在加载拼音词库…" : "拼音词库加载失败";
        modeLabel.setText(mode);
        voiceButton.setVisibility(direct ? View.GONE : View.VISIBLE);
    }

    @Override public void onDestroy() {
        destroyed = true;
        dismissPreview();
        cancelVoice();
        super.onDestroy();
    }
}
