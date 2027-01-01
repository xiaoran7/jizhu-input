package dev.tanner.jizhu;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.Configuration;
import android.Manifest;
import android.content.pm.PackageManager;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.IBinder;
import android.text.Editable;
import android.text.InputType;
import android.text.Layout;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Window;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

public final class JizhuInputMethodService extends InputMethodService {
    private static final String[] LETTERS = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};
    private static final String[] SYMBOLS = {"1234567890", "@#%&_+-=/", "()*:;?!"};
    private static final String[] MORE_SYMBOLS = {"1234567890", "'\"\\<>[]{}~", "$^|`…￥·"};
    private static final String[] CHINESE_SYMBOLS = {SYMBOLS[0], SYMBOLS[1], "（）*：；？！"};
    private static final String[] MORE_CHINESE_SYMBOLS = {SYMBOLS[0], "“”‘’、《》【】～", MORE_SYMBOLS[2]};
    private Ui ui;
    private Configuration lastConfig;
    private boolean nightMode;
    private boolean preservingUiModeComposition;
    private Symbols panel;
    private boolean showingPanel;
    private final List<TextView> hints = new ArrayList<>();
    private LinearLayout keys;
    private LinearLayout letterRows;
    private LinearLayout symbolRows;
    private LinearLayout controls;
    private LinearLayout numericRows;
    private Button[] letterKeys;
    private Button[][] symbolKeys;
    private Button shiftKey;
    private Button moreSymbolsKey;
    private Button symbolsKey;
    private Button langKey;
    private LinearLayout toolbar;
    private TextView modeLabel;
    private View voiceButton;
    private CandidateStrip candidateStrip;
    private Button comma;
    private Button period;
    private Button enterKey;
    private Button numericEnterKey;
    private final SelectionTracker selection = new SelectionTracker();
    private boolean latin;
    private final SelectionTracker.DecimalPeriodState decimalPeriod = new SelectionTracker.DecimalPeriodState();
    private Rime.State state = Rime.IDLE;
    private String engineVersion;
    private boolean rimeBlocked;
    private boolean loading = true;
    private Rime.Status rimeStatus = Rime.status();
    private boolean rimeRecoveryPromptVisible;
    private boolean rimeRecoveryDismissed;
    private final java.util.function.Consumer<Rime.Status> rimeStatusListener = this::onRimeStatusChanged;
    private boolean destroyed;
    private String session;
    private boolean preferChinese = true;
    private InputPolicy policy = InputPolicy.DEFAULT;
    private InputPolicy.FieldKey activeField;
    private boolean fieldChinese = true;
    private boolean passwordField;
    private InputPolicy.LayerState layer = InputPolicy.LayerState.DEFAULT;
    private InputPolicy.NumericVariant builtNumericVariant;
    private boolean chineseSymbols;
    private boolean shift;
    private boolean locked;
    private final ImeLayout.SpacebarGesture spacebar = new ImeLayout.SpacebarGesture();
    private final KeyTouch.SpaceKeyState spaceKeyState = new KeyTouch.SpaceKeyState();
    private Ui.KeyButton spaceKey;
    private int touchSlop;
    private final List<Runnable> letterRowResetters = new ArrayList<>();
    private final List<Runnable> symbolRowResetters = new ArrayList<>();
    private final List<Runnable> controlRowResetters = new ArrayList<>();
    private final List<Runnable> numericRowResetters = new ArrayList<>();
    private Runnable[][] symbolKeyResetters;
    private Runnable cancelShiftLongPress;
    private final Runnable settlePendingKeys = () -> settleBeforeKeyDown(null);
    private KeyPreviewPopup keyPreview;
    private String pending = "";
    private String pendingInput = "";
    private Dictation recording;
    private Dictation.Result transcript;
    private String suggestion;
    private EditText draft;
    private DictationPanel dictationPanel;
    private final DictationState dictation = new DictationState();
    private final HardwareKeyRouter hardwareKeys = new HardwareKeyRouter();

    @Override public void onCreate() {
        super.onCreate();
        Configuration initialConfig = getResources().getConfiguration();
        lastConfig = new Configuration(initialConfig);
        nightMode = ImePalette.isNightMode(initialConfig.uiMode);
        ui = new Ui(this, ImePalette.of(nightMode));
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        Rime.addStatusListener(rimeStatusListener);
        Rime.retryPrepare(getApplicationContext(), false, status -> {
            if (status.ready() && engineVersion == null) onRimeStatusChanged(status);
        });
        JizhuEventReporter.get(this).retry();
    }

    private void onRimeStatusChanged(Rime.Status status) {
        if (destroyed || status == null) return;
        boolean wasReady = engineVersion != null && !rimeBlocked;
        rimeStatus = status;
        loading = status.loading();
        if (status.ready()) {
            engineVersion = status.version();
            rimeRecoveryPromptVisible = false;
            rimeRecoveryDismissed = false;
            if (!wasReady) {
                boolean ready = clearRime(latin);
                JizhuEventReporter.get(this).setHabitListener(this::applyHabits);
                // Reuse the visible composition. A field change or cancellation already cleared it.
                if (ready && !policy.directOnly() && pending.isEmpty()) {
                    String rawInput = state.input();
                    state = Rime.IDLE;
                    for (char letter : rawInput.toCharArray()) state = Rime.step(letter, -1);
                } else if (!ready && state.active()) {
                    flushRaw();
                }
            }
        } else if (status.loading()) {
            engineVersion = null;
            rimeBlocked = false;
            rimeRecoveryPromptVisible = false;
        } else if (status.isBlocked()) {
            engineVersion = status.version();
            rimeBlocked = true;
            rimeRecoveryDismissed = false;
        } else {
            engineVersion = null;
            rimeBlocked = false;
            rimeRecoveryDismissed = false;
        }
        if (keys != null) updateKeyboard();
        refresh();
    }

    private void triggerRimeRecovery(boolean forceRedeploy) {
        rimeRecoveryPromptVisible = false;
        rimeRecoveryDismissed = false;
        Rime.retryPrepare(getApplicationContext(), forceRedeploy, null);
    }

    private void dismissRimeRecoveryPrompt() {
        rimeRecoveryPromptVisible = false;
        rimeRecoveryDismissed = true;
        refresh();
    }

    private void openRimeSettings() {
        startActivity(new Intent(this, MainActivity.class)
                .putExtra(MainActivity.EXTRA_RIME_RECOVERY, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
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
        passwordField = policy.directOnly() && KeyTouch.isPasswordInputType(inputType);
        cancelKeyInteractions();
        if (DictationState.shouldPreserveOnUiModeConfigRestart(
                preservingUiModeComposition, restarting, policy.directOnly(), policyChanged)) {
            snapshotDraft();
            if (keys != null) updateKeyboard();
            return;
        }
        session = UUID.randomUUID().toString();
        selection.reset(info == null ? -1 : info.initialSelStart, info == null ? -1 : info.initialSelEnd);
        boolean wasShowingPanel = panelOpen();
        showingPanel = shift = locked = false;
        if (HardwareKeyRouter.shouldResetSoftKeyboardRequest(restarting, sameField, policyChanged)) {
            hardwareKeys.clearSoftKeyboardRequest();
        }
        layer = layer.onStartInput(inputType, preservingUiModeComposition, restarting, policyChanged);
        hardwareKeys.reset();
        if (DictationState.shouldCancelOnStartInput(restarting, policy.directOnly(), sameField)) {
            cancelVoice();
            syncIdleDecimalPeriod();
        } else if (DictationState.shouldClearCompositionOnStartInput(
                restarting, policy.directOnly(), sameField, recording != null, transcript != null, policyChanged)) {
            snapshotDraft();
            if (policy.noLearning()) suggestion = null;
            reset();
            syncIdleDecimalPeriod();
        } else {
            boolean clearingSuggestion = policy.noLearning() && suggestion != null;
            if (clearingSuggestion) suggestion = null;
            if (DictationState.shouldRefreshOnPreservedStartInput(clearingSuggestion, wasShowingPanel)) {
                refresh();
            }
        }
        updateInputViewShown();
        if (keys != null) updateKeyboard();
    }

    @Override public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        hardwareKeys.clearPendingHardwareWindowReopen();
        if (!policy.noLearning()) JizhuEventReporter.get(this).refreshHabits();
    }

    private void applyHabits(DreamHabits habits) {
        var updated = Rime.setHabits(habits.triples);
        if (updated.active() && pending.isEmpty()) {
            state = updated;
            refresh();
        }
    }

    @Override public void onUpdateSelection(int oldStart, int oldEnd, int start, int end,
                                            int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldStart, oldEnd, start, end, candidatesStart, candidatesEnd);
        if (start == oldStart && end == oldEnd) return;
        boolean ownEdit = selection.onUpdateSelection(oldStart, oldEnd, start, end);
        if (!policy.directOnly() && !ownEdit) {
            cancelVoice();
            syncIdleDecimalPeriod();
        } else if (ownEdit && start == end) {
            boolean allowRead = canReadIdleChineseContext();
            var connection = allowRead ? getCurrentInputConnection() : null;
            if (decimalPeriod.onOwnSelectionUpdate(
                    allowRead,
                    connection == null ? null : () -> connection.getTextBeforeCursor(1, 0),
                    selection.hasPending())) {
                updateControls();
            }
        }
    }

    @Override public void onFinishInputView(boolean finishingInput) {
        cancelKeyInteractions();
        if (DictationState.shouldPreserveOnFinishInputView(preservingUiModeComposition, finishingInput)) {
            snapshotDraft();
        } else {
            hardwareKeys.reset();
            hardwareKeys.clearSoftKeyboardRequest();
            switch (DictationState.finishViewAction(finishingInput, recording != null, transcript != null)) {
                case CANCEL_ALL -> cancelVoice();
                case STOP_RECORDING -> stopRecording();
                case PRESERVE -> snapshotDraft();
                case NONE -> reset();
            }
        }
        super.onFinishInputView(finishingInput);
    }

    @Override public void onFinishInput() {
        cancelKeyInteractions();
        hardwareKeys.reset();
        hardwareKeys.clearSoftKeyboardRequest();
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
        if (ok) Rime.setEnglishMode(!fieldChinese);
        boolean wasBlocked = rimeBlocked;
        rimeBlocked = !ok;
        if (!ok) {
            Rime.reportSessionBlocked(policy.noLearning());
        } else if (wasBlocked) {
            Rime.reportSessionRecovered();
        }
        return ok;
    }

    private void reset() {
        cancelKeyInteractions();
        latin = false;
        decimalPeriod.reset();
        if (transcript != null) {
            syncDraftDecimalPeriod();
        }
        dictation.clearError();
        hardwareKeys.resetQuotes();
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

    @Override public boolean onEvaluateInputViewShown() {
        if (super.onEvaluateInputViewShown()) return true;
        return HardwareKeyRouter.shouldShowInputView(
                isHardwareKeyboardActive(),
                policy.directOnly(),
                state.active(),
                !pending.isEmpty(),
                recording != null,
                transcript != null,
                hardwareKeys.isSoftKeyboardRequested());
    }

    @Override public boolean onShowInputRequested(int flags, boolean configChange) {
        return hardwareKeys.onShowInputRequested(
                flags,
                configChange,
                () -> super.onShowInputRequested(flags, configChange),
                this::refresh);
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (event == null) return super.onKeyDown(keyCode, null);
        int unicodeChar = event.getUnicodeChar();
        int metaState = event.getMetaState();
        HardwareKeyRouter.Action action = hardwareKeys.onKeyDown(
                hardwareKeyContext(),
                keyCode,
                unicodeChar,
                metaState,
                event.getRepeatCount());
        if (action.type() == HardwareKeyRouter.ActionType.PASS_THROUGH) {
            if (panelOpen() && HardwareKeyRouter.shouldDismissPanelOnPassthrough(
                    keyCode, unicodeChar, metaState)) {
                dismissPanel();
            }
            updateAfterDigitOnPassthrough(keyCode, unicodeChar, metaState);
            return super.onKeyDown(keyCode, event);
        }
        dispatchHardwareAction(action);
        return true;
    }

    @Override public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (event == null) return super.onKeyUp(keyCode, null);
        HardwareKeyRouter.Action action = hardwareKeys.onKeyUp(
                hardwareKeyContext(),
                keyCode,
                event.getMetaState());
        if (action.type() == HardwareKeyRouter.ActionType.PASS_THROUGH) {
            return super.onKeyUp(keyCode, event);
        }
        dispatchHardwareAction(action);
        return true;
    }

    private boolean isHardwareKeyboardActive() {
        Configuration config = getResources().getConfiguration();
        return config != null && HardwareKeyRouter.isHardwareKeyboardActive(config.hardKeyboardHidden);
    }

    private HardwareKeyRouter.Context hardwareKeyContext() {
        return new HardwareKeyRouter.Context(
                policy,
                chinese(),
                rimeBlocked,
                state.active(),
                !pending.isEmpty(),
                state.words().length,
                chineseMarks(),
                decimalPeriod.isAfterDigit(),
                recording != null,
                transcript != null,
                dictation.isListening(),
                panelOpen(),
                engineVersion != null);
    }

    private void updateAfterDigitOnPassthrough(int keyCode, int unicodeChar, int metaState) {
        if (!chinese() || state.active() || !pending.isEmpty() || recording != null || transcript != null) {
            return;
        }
        boolean allowRead = canReadIdleChineseContext();
        if (trackIdlePassthrough(
                selection,
                decimalPeriod,
                keyCode,
                unicodeChar,
                metaState,
                allowRead,
                allowRead ? this::textBeforeCursorForBackspace : null)) {
            updateControls();
        }
    }

    private CharSequence textBeforeCursorForBackspace() {
        var connection = getCurrentInputConnection();
        return connection == null ? null : connection.getTextBeforeCursor(SelectionTracker.KEY_BACKSPACE_MAX, 0);
    }

    static boolean trackIdlePassthrough(SelectionTracker selection,
                                        SelectionTracker.DecimalPeriodState decimalPeriod,
                                        int keyCode,
                                        int unicodeChar,
                                        int metaState,
                                        boolean allowContextRead,
                                        Supplier<CharSequence> textBeforeCursor) {
        if (HardwareKeyRouter.hasShortcutModifier(metaState)) {
            return false;
        }
        if (keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            selection.onEnter();
            return decimalPeriod.onEnter();
        }
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            boolean replacingSelection = selection.hasSelection();
            selection.onKeyBackspace();
            return decimalPeriod.onIdleBackspace(allowContextRead, textBeforeCursor, replacingSelection);
        }
        if (keyCode == KeyEvent.KEYCODE_SPACE) {
            selection.onCommit(1);
            return decimalPeriod.onPassthrough(false);
        }
        if (HardwareKeyRouter.isPrintableChar(unicodeChar)) {
            boolean digit = unicodeChar >= '0' && unicodeChar <= '9';
            selection.onCommit(Character.charCount(unicodeChar));
            return decimalPeriod.onPassthrough(digit);
        }
        return false;
    }

    private boolean panelOpen() {
        return showingPanel || (panel != null && panel.root.getVisibility() == View.VISIBLE);
    }

    private void dismissPanel() {
        if (!panelOpen()) return;
        showingPanel = false;
        refresh();
    }

    private void dispatchHardwareAction(HardwareKeyRouter.Action action) {
        if (action.type() == HardwareKeyRouter.ActionType.DISMISS_PANEL) {
            dismissPanel();
        } else {
            boolean panelDismissed = panelOpen() && HardwareKeyRouter.shouldDismissPanel(action.type());
            if (panelDismissed) {
                showingPanel = false;
            }
            switch (action.type()) {
                case PASS_THROUGH, CONSUME, DISMISS_PANEL -> {}
                case STEP -> step(action.key(), action.index());
                case PRESS_SPACE -> pressSpace();
                case PUNCTUATION -> punctuation(action.text());
                case FLUSH_RAW -> flushRaw();
                case BACKSPACE -> backspace();
                case ENTER -> enter();
                case RESET -> reset();
                case SWITCH_LANGUAGE -> switchLanguage();
                case FINISH_RECORDING -> finishRecording();
                case CONFIRM_VOICE -> confirmVoice();
                case CANCEL_VOICE -> cancelVoice();
                case REPLACE_DRAFT -> replaceDraft(action.text());
                case MOVE_DRAFT_CURSOR -> moveDraftCursor(action.key());
                case FORWARD_DELETE_DRAFT -> forwardDeleteDraft();
                case DRAFT_SELECT_ALL -> draftSelectAll();
                case DRAFT_COPY -> draftCopy();
                case DRAFT_CUT -> draftCut();
                case DRAFT_PASTE -> draftPaste();
                case DRAFT_DELETE_WORD_BACKWARD -> draftDeleteWord(false);
                case DRAFT_DELETE_WORD_FORWARD -> draftDeleteWord(true);
                case DRAFT_MOVE_WORD_BACKWARD -> draftMoveWord(false);
                case DRAFT_MOVE_WORD_FORWARD -> draftMoveWord(true);
            }
            if (panelDismissed && panel != null && panel.root.getVisibility() == View.VISIBLE) {
                refresh();
            }
        }
        hardwareKeys.requestWindowReopenIfNeeded(
                action.type(),
                isInputViewShown(),
                policy.directOnly(),
                state.active(),
                !pending.isEmpty(),
                this::requestShowHardwareWindow);
    }

    @SuppressWarnings("deprecation")
    private void requestShowHardwareWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            requestShowSelf(0);
            return;
        }
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        Window imeWindow = getWindow() != null ? getWindow().getWindow() : null;
        IBinder token = imeWindow != null ? imeWindow.getAttributes().token : null;
        if (imm != null && token != null) {
            imm.showSoftInputFromInputMethod(token, 0);
        } else {
            hardwareKeys.clearPendingHardwareWindowReopen();
            updateInputViewShown();
        }
    }

    private void applyKeyboardInsets(View root, WindowInsets insets) {
        WindowInsetsHelper.Edges edges = WindowInsetsHelper.keyboardInsets(insets);
        int sidePadding = ui.dp(ImeLayout.ROOT_HORIZONTAL_PADDING_DP);
        root.setPadding(sidePadding + edges.left(), 0, sidePadding + edges.right(), ui.dp(5) + edges.bottom());
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        int diff = lastConfig == null ? 0 : lastConfig.diff(newConfig);
        lastConfig = new Configuration(newConfig);
        boolean uiModeOnly = ImePalette.isUiModeOnlyConfigDiff(diff);
        if (!uiModeOnly) {
            hardwareKeys.reset();
            hardwareKeys.clearSoftKeyboardRequest();
        }
        boolean previousPreserving = preservingUiModeComposition;
        preservingUiModeComposition = uiModeOnly;
        try {
            super.onConfigurationChanged(newConfig);
        } finally {
            preservingUiModeComposition = previousPreserving;
        }
        boolean nextNight = ImePalette.isNightMode(newConfig.uiMode);
        if (nextNight != nightMode) {
            nightMode = nextNight;
            if (keys != null) {
                setInputView(buildInputView(ImePalette.of(nightMode)));
            } else {
                ui = new Ui(this, ImePalette.of(nightMode));
            }
        }
        updateInputViewShown();
        refresh();
    }

    @Override public View onCreateInputView() {
        return buildInputView(ImePalette.from(this));
    }

    private View buildInputView(ImePalette palette) {
        snapshotDraft();
        cancelKeyInteractions();
        nightMode = palette.night;
        ui = new Ui(this, palette);
        letterRowResetters.clear();
        symbolRowResetters.clear();
        controlRowResetters.clear();
        numericRowResetters.clear();
        symbolKeyResetters = null;
        builtNumericVariant = null;
        numericEnterKey = null;
        cancelShiftLongPress = null;
        spaceKey = null;
        showingPanel = false;
        var root = ui.column();
        Window imeWindow = getWindow() != null ? getWindow().getWindow() : null;
        WindowInsetsHelper.applyNavigationBarAppearance(root, imeWindow, !palette.night);
        // After rotation the window may have received insets before this view existed.
        applyKeyboardInsets(root, imeWindow != null ? imeWindow.getDecorView().getRootWindowInsets() : null);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            applyKeyboardInsets(v, insets);
            return insets;
        });
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, palette.rootGradient()));
        boolean landscape = isLandscape();
        int toolbarHeightDp = ImeLayout.toolbarHeightDp(landscape);
        int candidateHeightDp = ImeLayout.candidateBarHeightDp(landscape);
        draft = new EditText(this) {
            @Override protected void onSelectionChanged(int selStart, int selEnd) {
                super.onSelectionChanged(selStart, selEnd);
                if (this == draft && transcript != null
                        && decimalPeriod.syncCursor(chinese(), getText(), selStart, selEnd)) {
                    updateControls();
                }
            }
        };
        draft.setShowSoftInputOnFocus(false);
        draft.setSaveEnabled(false);
        ui.applyImeTextSize(draft, 18, candidateHeightDp);
        draft.setTextColor(palette.ink);
        draft.setPadding(ui.dp(10), ui.dp(6), ui.dp(10), ui.dp(6));
        draft.setMaxLines(3);
        draft.setBackground(ui.surface(palette.paper, 10));
        draft.setVisibility(View.GONE);
        applyDraftState();
        root.addView(draft, -1, -2);
        toolbar = ui.row();
        toolbar.setPadding(ui.dp(8), 0, ui.dp(4), 0);
        initToolbar(landscape);
        root.addView(toolbar, -1, ui.dp(toolbarHeightDp));
        candidateStrip = new CandidateStrip(ui, root, landscape, key -> step(key, -1), this::reset,
                this::cancelKeyInteractions, settlePendingKeys);
        keys = ui.column();
        keys.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { cancelKeyInteractions(); }
        });
        root.addView(keys);
        int keyHeightDp = keyHeight();
        keyPreview = new KeyPreviewPopup(ui, keys, keyHeightDp, () -> passwordField);
        initKeys();
        int keysHeight = 4 * (ui.dp(keyHeightDp) + 2 * ui.dp(3));
        dictationPanel = new DictationPanel(ui, landscape, keyHeightDp, this::finishRecording, this::cancelVoice);
        root.addView(dictationPanel.root, -1, keysHeight);
        int panelHeightDp = toolbarHeightDp + 4 * (keyHeightDp + 6);
        panel = new Symbols(ui, panelHeightDp, this::punctuation, this::dismissPanel);
        int height = ui.dp(toolbarHeightDp) + keysHeight;
        root.addView(panel.root, -1, height);
        updateKeyboard();
        refresh();
        return root;
    }

    private void cancelResetters(List<Runnable> resetters) {
        for (int i = 0; i < resetters.size(); i++) {
            resetters.get(i).run();
        }
    }

    private void cancelKeyInteractions() {
        if (keyPreview != null) keyPreview.dismiss();
        cancelResetters(letterRowResetters);
        cancelResetters(symbolRowResetters);
        cancelResetters(controlRowResetters);
        cancelResetters(numericRowResetters);
    }

    private void settleBeforeKeyDown(View activeKey) {
        ui.settleHintedKey();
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

    private boolean canReadIdleChineseContext() {
        return chinese()
                && !policy.noLearning()
                && !passwordField
                && !state.active()
                && pending.isEmpty()
                && recording == null
                && transcript == null;
    }

    private void syncIdleDecimalPeriod() {
        boolean allowRead = canReadIdleChineseContext();
        boolean hasSelection = selection.hasSelection();
        var connection = (allowRead && !hasSelection) ? getCurrentInputConnection() : null;
        if (decimalPeriod.syncBeforeCursor(
                allowRead,
                hasSelection,
                connection == null ? null : () -> connection.getTextBeforeCursor(1, 0))) {
            updateControls();
        }
    }

    private void initKeys() {
        letterRows = ui.column();
        letterKeys = new Button[26];
        hints.clear();
        int letterIndex = 0;
        for (int row = 0; row < LETTERS.length; row++) {
            LinearLayout line = ui.row();
            if (row == 1) {
                int row1Pad = ui.dp(ImeLayout.ROW1_HORIZONTAL_PADDING_DP);
                line.setPadding(row1Pad, 0, row1Pad, 0);
            }
            if (row == 2) {
                shiftKey = addKey(line, "↑", ImeLayout.SHIFT_KEY_WEIGHT, ui.palette.action, null);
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
                Button key = ui.imeKeyButton("", ui.palette.key, 21, keyHeight(), null);
                hints.add(hinted(line, key, letterRowResetters, v -> pressLetter(keyChar)));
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
                moreSymbolsKey = addTouchDownKey(line, "#+=", ImeLayout.SHIFT_KEY_WEIGHT, ui.palette.action, false,
                        symbolRowResetters, v -> {
                    layer = layer.toggleMoreSymbols();
                    updateSymbolKeys();
                });
            }
            String template = row == 1 ? MORE_SYMBOLS[1] : SYMBOLS[row];
            symbolKeys[row] = new Button[template.length()];
            symbolKeyResetters[row] = new Runnable[template.length()];
            for (int col = 0; col < template.length(); col++) {
                symbolKeys[row][col] = addTouchDownKey(line, String.valueOf(template.charAt(col)),
                        ImeLayout.LETTER_KEY_WEIGHT, ui.palette.key, true, symbolRowResetters,
                        v -> punctuation(((Button) v).getText().toString()));
                symbolKeyResetters[row][col] = symbolRowResetters.get(symbolRowResetters.size() - 1);
            }
            if (row == 2) addBackspace(line, symbolRowResetters);
            symbolRows.addView(line);
        }

        controls = ui.row();
        addTouchDownKey(controls, "符", ImeLayout.SYMBOLS_KEY_WEIGHT, ui.palette.action, false, controlRowResetters,
                v -> openPanel(chineseMarks() ? Symbols.Category.CHINESE : Symbols.Category.ENGLISH));
        symbolsKey = addTouchDownKey(controls, "123", ImeLayout.SYMBOLS_KEY_WEIGHT, ui.palette.action, false,
                controlRowResetters, v -> toggleSymbols());
        comma = addTouchDownKey(controls, ",", ImeLayout.COMMA_KEY_WEIGHT, ui.palette.key, true,
                controlRowResetters, v -> punctuation(comma.getText().toString()));
        spaceKey = addKey(controls, "", ImeLayout.SPACE_KEY_WEIGHT, ui.palette.key, v -> {
            if (!spaceKeyState.shouldRunClick()) return;
            settleBeforeKeyDown(spaceKey);
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            pressSpace();
        });
        spaceKey.setContentDescription("空格");
        ui.keyIcon(spaceKey, R.drawable.ic_wave, ui.palette.keyHint);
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
        period = addTouchDownKey(controls, ".", ImeLayout.PERIOD_KEY_WEIGHT, ui.palette.key, true,
                controlRowResetters, v -> punctuation(period.getText().toString()));
        langKey = addTouchDownKey(controls, "中/英", ImeLayout.LANG_KEY_WEIGHT, ui.palette.action, false,
                controlRowResetters, v -> switchLanguage());
        enterKey = addTouchDownKey(controls, "", ImeLayout.ENTER_KEY_WEIGHT, ui.palette.action, false,
                controlRowResetters, v -> enter());
        numericRows = ui.column();
        keys.addView(letterRows);
        keys.addView(symbolRows);
        keys.addView(controls);
        keys.addView(numericRows);
    }

    private void rebuildNumericRows(InputPolicy.NumericVariant variant) {
        cancelResetters(numericRowResetters);
        numericRowResetters.clear();
        numericRows.removeAllViews();
        numericEnterKey = null;
        builtNumericVariant = variant;
        if (variant == null || variant == InputPolicy.NumericVariant.NONE) return;

        boolean pin = variant == InputPolicy.NumericVariant.PIN;
        boolean extended = variant == InputPolicy.NumericVariant.PHONE
                || variant == InputPolicy.NumericVariant.DATETIME;
        float digitWeight = extended ? ImeLayout.NUMERIC_DIGIT_KEY_WEIGHT : ImeLayout.NUMERIC_EQUAL_KEY_WEIGHT;
        float actionWeight = extended ? ImeLayout.NUMERIC_ACTION_KEY_WEIGHT : ImeLayout.NUMERIC_EQUAL_KEY_WEIGHT;
        float auxWeight = ImeLayout.NUMERIC_AUX_KEY_WEIGHT;
        boolean preview = !pin;

        String[] digitRows = {"123", "456", "789"};
        String[] leftAux = switch (variant) {
            case PHONE -> new String[]{"+", "-", "*", "#"};
            case DATETIME -> new String[]{"/", "-", ":", " "};
            default -> null;
        };

        for (int row = 0; row < digitRows.length; row++) {
            LinearLayout line = ui.row();
            if (leftAux != null) {
                addNumericCharKey(line, leftAux[row], auxWeight, preview);
            }
            for (int col = 0; col < digitRows[row].length(); col++) {
                addNumericCharKey(line, String.valueOf(digitRows[row].charAt(col)), digitWeight, preview);
            }
            if (!pin) {
                if (row == 0) {
                    addBackspace(line, actionWeight, numericRowResetters);
                } else if (row == 1) {
                    addTouchDownKey(line, "符", actionWeight, ui.palette.action, false, numericRowResetters,
                            v -> openPanel(chineseMarks() ? Symbols.Category.CHINESE : Symbols.Category.ENGLISH));
                } else {
                    addTouchDownKey(line, "ABC", actionWeight, ui.palette.action, false, numericRowResetters,
                            v -> exitNumericPad());
                }
            }
            numericRows.addView(line);
        }

        LinearLayout bottom = ui.row();
        if (pin) {
            addBackspace(bottom, digitWeight, numericRowResetters);
            addNumericCharKey(bottom, "0", digitWeight, false);
            numericEnterKey = addTouchDownKey(bottom, "", actionWeight, ui.palette.action, false,
                    numericRowResetters, v -> enter());
        } else {
            if (leftAux != null) {
                addNumericCharKey(bottom, leftAux[3], auxWeight, preview);
            }
            String bottomLeft = switch (variant) {
                case NUMBER_SIGNED, NUMBER_SIGNED_DECIMAL -> "-";
                case DATETIME -> ",";
                default -> " ";
            };
            String bottomRight = switch (variant) {
                case NUMBER_DECIMAL, NUMBER_SIGNED_DECIMAL, DATETIME -> ".";
                case NUMBER_SIGNED -> "+";
                default -> ",";
            };
            addNumericCharKey(bottom, bottomLeft, digitWeight, preview);
            addNumericCharKey(bottom, "0", digitWeight, preview);
            addNumericCharKey(bottom, bottomRight, digitWeight, preview);
            numericEnterKey = addTouchDownKey(bottom, "", actionWeight, ui.palette.action, false,
                    numericRowResetters, v -> enter());
        }
        numericRows.addView(bottom);
    }

    private void addNumericCharKey(LinearLayout line, String text, float weight, boolean preview) {
        if (text.equals(" ")) {
            Button space = addTouchDownKey(line, "", weight, ui.palette.action, false,
                    numericRowResetters, v -> commit(" "));
            ui.keyIcon(space, R.drawable.ic_wave, ui.palette.keyHint);
            space.setContentDescription("空格");
            return;
        }
        addTouchDownKey(line, text, weight, ui.palette.key, preview, numericRowResetters, v -> punctuation(text));
    }

    private void exitNumericPad() {
        layer = layer.exitNumericPad();
        shift = locked;
        updateKeyboard();
        refresh();
    }

    private void openSettings(boolean dream) {
        startActivity(new Intent(this, MainActivity.class).putExtra("dream", dream)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void openPanel(Symbols.Category first) {
        dictation.clearError();
        cancelKeyInteractions();
        showingPanel = true;
        panel.open(first);
        refresh();
    }

    private void switchLanguage() {
        if (policy.directOnly() || !flushRaw()) return;
        fieldChinese = !fieldChinese;
        if (policy.persistsLanguagePreference()) preferChinese = fieldChinese;
        layer = layer.resetToLetters();
        shift = locked = false;
        reset();
        syncIdleDecimalPeriod();
        if (keys != null) updateKeyboard();
    }

    private TextView hinted(LinearLayout line, Button key, List<Runnable> resetters,
                            View.OnClickListener tap) {
        var cell = new FrameLayout(this);
        key.setTextColor(ui.palette.text);
        key.setPadding(0, ui.dp(4), 0, 0);
        cell.setBackground(ui.surface(ui.palette.key, 7));
        cell.setElevation(ui.dp(1));
        key.setBackground(ui.ripple(0, 7));
        cell.addView(key, -1, -1);
        boolean landscape = isLandscape();
        var hint = ui.imeLabel("", landscape ? 8 : 10, landscape ? 13 : 16);
        hint.setTextColor(ui.palette.keyHint);
        hint.setGravity(Gravity.CENTER);
        cell.addView(hint, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        int driftSlop = Math.max(touchSlop * 2, ui.dp(KeyTouch.BACKSPACE_DRIFT_SLOP_DP));
        resetters.add(ui.attachHintedKey(key, tap, keyPreview, driftSlop, settlePendingKeys));
        key.setOnLongClickListener(v -> {
            String mark = hint.getText().toString();
            if (mark.equals("'") && state.active()) step('\'', -1);
            else punctuation(mark);
            return true;
        });
        line.addView(cell, ui.cell(1, keyHeight()));
        return hint;
    }

    private void addBackspace(LinearLayout line, List<Runnable> resetters) {
        addBackspace(line, ImeLayout.BACKSPACE_KEY_WEIGHT, resetters);
    }

    private void addBackspace(LinearLayout line, float weight, List<Runnable> resetters) {
        var back = ui.keyIconButton(R.drawable.ic_backspace, "退格", ui.palette.action, ui.palette.text, null);
        back.setBackground(ui.ripple(ui.palette.action, 10, 1, ui.palette.border));
        int driftSlop = Math.max(touchSlop * 2, ui.dp(KeyTouch.BACKSPACE_DRIFT_SLOP_DP));
        resetters.add(ui.attachRepeatingKey(back, this::backspace, driftSlop, settlePendingKeys));
        line.addView(back, ui.cell(weight, keyHeight()));
    }

    private void pressLetter(char letter) {
        dismissVoiceError();
        char typed = shift ? Character.toUpperCase(letter) : letter;
        if (policy.directOnly() || rimeBlocked) commit(String.valueOf(typed));
        else step(typed, -1);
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
                letterKeys[index].setText(String.valueOf(chinese() || shift ? Character.toUpperCase(key) : key));
                hints.get(index).setText(String.valueOf(ImeLayout.hints(chinese()).charAt(index)));
                index++;
            }
        }
        if (locked) shiftKey.setText("⇪");
        else if (chinese() && !shift) shiftKey.setText("ab");
        else ui.keyIcon(shiftKey, R.drawable.ic_shift, shift ? ui.palette.onShiftActive : ui.palette.text);
        ui.setButtonColor(shiftKey, shift ? ui.palette.shiftActive : ui.palette.action);
        shiftKey.setTextColor(shift ? ui.palette.onShiftActive : ui.palette.text);
        shiftKey.setContentDescription(locked ? "大写锁定" : "切换大小写");
    }

    private void updateSymbolKeys() {
        chineseSymbols = chineseMarks();
        boolean more = layer.moreSymbols();
        String[] layout = chineseSymbols
                ? (more ? MORE_CHINESE_SYMBOLS : CHINESE_SYMBOLS)
                : (more ? MORE_SYMBOLS : SYMBOLS);
        moreSymbolsKey.setText(more ? "123" : "#+=");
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
        boolean showNumeric = layer.showNumeric();
        boolean showSymbols = layer.showSymbols();
        if (showNumeric) {
            if (letterRows.getVisibility() != View.GONE) cancelResetters(letterRowResetters);
            if (symbolRows.getVisibility() != View.GONE) cancelResetters(symbolRowResetters);
            if (controls.getVisibility() != View.GONE) cancelResetters(controlRowResetters);
            if (builtNumericVariant != layer.variant()) rebuildNumericRows(layer.variant());
        } else {
            if (numericRows.getVisibility() != View.GONE) cancelResetters(numericRowResetters);
            if (showSymbols && letterRows.getVisibility() != View.GONE) {
                cancelResetters(letterRowResetters);
            }
            if (!showSymbols && symbolRows.getVisibility() != View.GONE) {
                cancelResetters(symbolRowResetters);
            }
        }
        numericRows.setVisibility(showNumeric ? View.VISIBLE : View.GONE);
        letterRows.setVisibility(layer.showLetters() ? View.VISIBLE : View.GONE);
        symbolRows.setVisibility(showSymbols ? View.VISIBLE : View.GONE);
        controls.setVisibility(showNumeric ? View.GONE : View.VISIBLE);
        if (!showNumeric) {
            if (showSymbols) updateSymbolKeys();
            else updateShift();
        }
        symbolsKey.setText(showSymbols ? "ABC" : "123");
        langKey.setVisibility(policy.directOnly() ? View.GONE : View.VISIBLE);
        langKey.setText(languageLabel());
        updateControls();
    }

    private CharSequence languageLabel() {
        var label = new SpannableString("中/英");
        int active = chinese() ? 0 : 2;
        label.setSpan(new ForegroundColorSpan(ui.palette.langInactive), 0, 3, 0);
        label.setSpan(new ForegroundColorSpan(ui.palette.text), active, active + 1, 0);
        label.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), active, active + 1, 0);
        return label;
    }

    private void pressSpace() {
        dismissVoiceError();
        if (!pending.isEmpty()) flushRaw();
        else if (state.spaceSelectsCandidate(chinese())) step(' ', 0);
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
            KeyTouch.SpaceDownAction down = spaceKeyState.onDown(
                    () -> settleBeforeKeyDown(key),
                    () -> engineVersion != null && state.active() && pending.isEmpty());
            if (down == KeyTouch.SpaceDownAction.NONE) return true;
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
        int heightDp = keyHeight();
        Ui.KeyButton key = ui.imeKeyButton(title, color, size, heightDp, click);
        key.setTextColor(ui.palette.text);
        key.setElevation(ui.dp(1));
        key.setBackground(ui.ripple(color, 7));
        line.addView(key, ui.cell(weight, heightDp));
        return key;
    }

    private Button addTouchDownKey(LinearLayout line, String title, float weight, int color,
                                   boolean preview, List<Runnable> resetters, View.OnClickListener click) {
        Ui.KeyButton key = addKey(line, title, weight, color, null);
        resetters.add(ui.attachTouchDown(key, click, preview ? keyPreview : null, settlePendingKeys));
        return key;
    }

    private void toggleSymbols() {
        dictation.clearError();
        layer = layer.toggleSymbols();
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

    private void syncEnterKey(Button key, InputPolicy.EnterAction action) {
        if (key == null) return;
        if (!TextUtils.equals(action.label(), key.getContentDescription())) {
            if (action.useIcon()) ui.keyIcon(key, R.drawable.ic_enter, ui.palette.text);
            else key.setText(action.label());
            key.setContentDescription(action.label());
        }
    }

    private void updateControls() {
        if (enterKey == null || comma == null || period == null) return;
        InputPolicy.EnterAction action = enterAction();
        syncEnterKey(enterKey, action);
        syncEnterKey(numericEnterKey, action);
        boolean fullWidth = chineseMarks();
        comma.setText(fullWidth ? "，" : ",");
        boolean decimal = decimalPeriod.isAfterDigit() && !state.active() && pending.isEmpty();
        period.setText(fullWidth && !decimal ? "。" : ".");
    }

    private void step(int key, int index) {
        step(key, index, "");
    }

    private void step(int key, int index, String suffix) {
        if (!pending.isEmpty() && !flushRaw()) return;
        String input = state.input();
        if (engineVersion == null) {
            Rime.State next = state.editRaw(key);
            if (next != state) {
                state = next;
                refresh();
            }
            return;
        }
        state = Rime.step(key, index);
        if (state.commit().isEmpty()) {
            refresh();
            return;
        }
        boolean implicitEnglish = key != 0 && state.kind().equals("english");
        submit(state.commit() + suffix, implicitEnglish ? "" : input);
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
        } else if (pending.isEmpty() && state.commit().isEmpty()) {
            // Standalone punctuation leaves the existing candidates and language context alone.
            return true;
        }
        clearPreview();
        return true;
    }

    private boolean commit(String text) {
        if (transcript != null) {
            replaceDraft(text);
            return true;
        }
        var connection = getCurrentInputConnection();
        if (connection == null || !connection.commitText(text, 1)) return false;
        boolean replacingSelection = selection.hasSelection();
        selection.onCommit(text.length());
        if (decimalPeriod.onCommit(chinese(), text,
                replacingSelection && text.isEmpty() && canReadIdleChineseContext())) {
            updateControls();
        }
        return true;
    }

    private void punctuation(String text) {
        dismissVoiceError();
        if (policy.directOnly() || rimeBlocked) {
            commit(text);
        } else if (!pending.isEmpty()) {
            if (!pending.endsWith(text)) pending += text;
            flushRaw();
        } else if (!state.active()) submit(text, "");
        else if (!chinese() || state.words().length == 0) submit(state.input() + text, "");
        else step(text.charAt(0), 0, text);
    }

    private void backspace() {
        dismissVoiceError();
        if (!pending.isEmpty()) reset();
        else if (state.active()) step(Rime.BACKSPACE, -1);
        else if (transcript != null) replaceDraft("");
        else {
            var connection = getCurrentInputConnection();
            if (connection == null) return;
            if (selection.hasSelection()) commit("");
            else {
                boolean allowRead = canReadIdleChineseContext();
                if (decimalPeriod.onIdleBackspace(
                        allowRead,
                        () -> connection.getTextBeforeCursor(SelectionTracker.KEY_BACKSPACE_MAX, 0))) {
                    updateControls();
                }
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL);
                selection.onKeyBackspace();
            }
        }
    }

    private InputPolicy.EnterAction enterAction() {
        return InputPolicy.resolveEnterAction(
                state.active(), !pending.isEmpty(), transcript != null, getCurrentInputEditorInfo());
    }

    private void enter() {
        dismissVoiceError();
        switch (enterAction().kind()) {
            case FLUSH_RAW -> flushRaw();
            case CONFIRM_VOICE -> confirmVoice();
            case NEWLINE_KEY -> sendEnterKey();
            case EDITOR_ACTION -> {
                if (decimalPeriod.onEnter()) updateControls();
                if (!sendDefaultEditorAction(true)) sendEnterKey();
            }
        }
    }

    private void sendEnterKey() {
        if (decimalPeriod.onEnter()) updateControls();
        sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER);
        selection.onEnter();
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
        syncDraftDecimalPeriod();
        refresh();
    }

    private void moveDraftCursor(int keyCode) {
        if (draft == null) return;
        Editable text = draft.getText();
        int length = text == null ? 0 : text.length();
        int from = Math.min(draft.getSelectionStart(), draft.getSelectionEnd());
        int to = Math.max(draft.getSelectionStart(), draft.getSelectionEnd());
        if (from < 0) {
            from = to = length;
        } else {
            from = Math.min(from, length);
            to = Math.min(to, length);
        }
        int target;
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT ->
                    target = from != to ? from : SelectionTracker.previousGraphemeStart(text, from);
            case KeyEvent.KEYCODE_DPAD_RIGHT ->
                    target = from != to ? to : SelectionTracker.nextGraphemeEnd(text, to);
            case KeyEvent.KEYCODE_MOVE_HOME -> target = 0;
            case KeyEvent.KEYCODE_MOVE_END -> target = length;
            case KeyEvent.KEYCODE_DPAD_UP -> {
                Layout layout = draft.getLayout();
                if (layout == null) {
                    target = 0;
                } else {
                    int line = layout.getLineForOffset(from);
                    if (line <= 0) {
                        target = 0;
                    } else {
                        target = layout.getOffsetForHorizontal(line - 1, layout.getPrimaryHorizontal(from));
                    }
                }
            }
            case KeyEvent.KEYCODE_DPAD_DOWN -> {
                Layout layout = draft.getLayout();
                if (layout == null) {
                    target = length;
                } else {
                    int line = layout.getLineForOffset(to);
                    if (line >= layout.getLineCount() - 1) {
                        target = length;
                    } else {
                        target = layout.getOffsetForHorizontal(line + 1, layout.getPrimaryHorizontal(to));
                    }
                }
            }
            default -> {
                return;
            }
        }
        draft.setSelection(Math.max(0, Math.min(target, length)));
        snapshotDraft();
    }

    private void forwardDeleteDraft() {
        if (draft == null) return;
        Editable text = draft.getText();
        int length = text == null ? 0 : text.length();
        suggestion = null;
        int from = Math.min(draft.getSelectionStart(), draft.getSelectionEnd());
        int to = Math.max(draft.getSelectionStart(), draft.getSelectionEnd());
        if (from < 0) {
            from = to = length;
        } else {
            from = Math.min(from, length);
            to = Math.min(to, length);
        }
        if (from == to && to < length) {
            to = SelectionTracker.nextGraphemeEnd(text, to);
        }
        if (text != null && from < to) {
            text.delete(from, to);
        }
        draft.setSelection(Math.min(from, draft.length()));
        snapshotDraft();
        syncDraftDecimalPeriod();
        refresh();
    }

    private void syncDraftDecimalPeriod() {
        CharSequence text;
        int start;
        int end;
        if (draft != null) {
            text = draft.getText();
            start = draft.getSelectionStart();
            end = draft.getSelectionEnd();
            if (start < 0 || end < 0) {
                start = end = text == null ? 0 : text.length();
            }
        } else {
            text = dictation.text();
            start = dictation.selectionStart();
            end = dictation.selectionEnd();
        }
        if (decimalPeriod.syncCursor(chinese(), text, start, end)) {
            updateControls();
        }
    }

    private void draftSelectAll() {
        if (draft == null || transcript == null) return;
        draft.setSelection(0, draft.length());
        snapshotDraft();
    }

    private void draftCopy() {
        if (draft == null || transcript == null) return;
        CharSequence text = draft.getText();
        if (text == null) return;
        int from = Math.min(draft.getSelectionStart(), draft.getSelectionEnd());
        int to = Math.max(draft.getSelectionStart(), draft.getSelectionEnd());
        if (from < 0 || to <= from || to > text.length()) return;
        copyToClipboard(text.subSequence(from, to).toString());
    }

    private void draftCut() {
        if (draft == null || transcript == null) return;
        CharSequence text = draft.getText();
        if (text == null) return;
        int from = Math.min(draft.getSelectionStart(), draft.getSelectionEnd());
        int to = Math.max(draft.getSelectionStart(), draft.getSelectionEnd());
        if (from < 0 || to <= from || to > text.length()) return;
        copyToClipboard(text.subSequence(from, to).toString());
        suggestion = null;
        draft.getText().delete(from, to);
        draft.setSelection(from);
        snapshotDraft();
        refresh();
    }

    private void draftPaste() {
        if (draft == null || transcript == null) return;
        String text = readClipboardPlainText();
        if (text == null || text.isEmpty()) return;
        replaceDraft(text);
    }

    private void draftDeleteWord(boolean forward) {
        if (draft == null || transcript == null) return;
        CharSequence text = draft.getText();
        if (text == null) return;
        int length = text.length();
        int from = Math.min(draft.getSelectionStart(), draft.getSelectionEnd());
        int to = Math.max(draft.getSelectionStart(), draft.getSelectionEnd());
        if (from < 0) from = to = length;
        from = Math.min(from, length);
        to = Math.min(to, length);
        if (from == to) {
            if (forward) to = DictationState.nextWordEnd(text, to);
            else from = DictationState.previousWordStart(text, from);
        }
        if (from >= to) return;
        suggestion = null;
        draft.getText().delete(from, to);
        draft.setSelection(from);
        snapshotDraft();
        refresh();
    }

    private void draftMoveWord(boolean forward) {
        if (draft == null || transcript == null) return;
        CharSequence text = draft.getText();
        int length = text == null ? 0 : text.length();
        int from = Math.min(draft.getSelectionStart(), draft.getSelectionEnd());
        int to = Math.max(draft.getSelectionStart(), draft.getSelectionEnd());
        if (from < 0) {
            from = to = length;
        } else {
            from = Math.min(from, length);
            to = Math.min(to, length);
        }
        int target = forward
                ? DictationState.nextWordEnd(text, to)
                : DictationState.previousWordStart(text, from);
        draft.setSelection(Math.max(0, Math.min(target, length)));
        snapshotDraft();
        syncDraftDecimalPeriod();
    }

    private void copyToClipboard(String text) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) return;
        try {
            clipboard.setPrimaryClip(ClipData.newPlainText("jizhu_draft", text));
        } catch (RuntimeException ignored) {
        }
    }

    private String readClipboardPlainText() {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) return null;
        try {
            if (!clipboard.hasPrimaryClip()) return null;
            ClipData clip = clipboard.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return null;
            ClipData.Item item = clip.getItemAt(0);
            CharSequence text = item == null ? null : item.getText();
            return text == null || text.length() == 0 ? null : text.toString();
        } catch (RuntimeException ignored) {
            return null;
        }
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
        if (transcript != null) syncDraftDecimalPeriod();
    }

    private static int toAndroidVisibility(DictationState.Visibility visibility) {
        return switch (visibility) {
            case VISIBLE -> View.VISIBLE;
            case INVISIBLE -> View.INVISIBLE;
            case GONE -> View.GONE;
        };
    }

    private void syncDraftViews() {
        DictationState.ViewState viewState = DictationState.viewState(
                recording != null, transcript != null, dictation.hasError());
        if (draft != null) {
            draft.setVisibility(toAndroidVisibility(viewState.draftVisibility()));
            draft.setEnabled(viewState.draftEnabled());
        }
        boolean collapseKeys = HardwareKeyRouter.shouldCollapseSoftKeys(
                isHardwareKeyboardActive(), hardwareKeys.isSoftKeyboardRequested(), showingPanel);
        if (keys != null) {
            keys.setVisibility(collapseKeys ? View.GONE : toAndroidVisibility(viewState.keysVisibility()));
        }
        if (dictationPanel != null) {
            dictationPanel.root.setVisibility(
                    collapseKeys ? View.GONE : toAndroidVisibility(viewState.dictationPanelVisibility()));
        }
    }

    private void startVoice() {
        if (policy.directOnly() || recording != null) return;
        dictation.clearError();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            voiceError(Dictation.FailureReason.PERMISSION_DENIED);
            return;
        }
        Dictation activeSession = new Dictation();
        recording = activeSession;
        cancelKeyInteractions();
        dictation.beginLoading();
        if (draft != null) draft.setText(dictation.text());
        refresh();
        activeSession.start(getApplicationContext(), partial -> {
            if (recording != activeSession) return;
            dictation.setText(partial);
            if (draft != null) {
                draft.setText(partial);
                draft.setSelection(draft.length());
            }
            if (dictation.onListening()) {
                refresh();
            }
        }, progress -> {
            if (recording != activeSession) return;
            boolean phaseChanged = dictation.onProgress(progress.level(), progress.elapsedMs());
            if (dictationPanel != null) {
                dictationPanel.render(dictation.phase(), dictation.elapsedMs(), dictation.audioLevel());
            }
            if (phaseChanged) {
                refresh();
            } else if (dictation.consumeDisplayedSecondChanged() && candidateStrip != null) {
                candidateStrip.setPreeditText(
                        DictationState.recordingHeader(dictation.phase(), dictation.elapsedMs()), "");
            }
        }, result -> {
            if (recording != activeSession) return;
            if (result.text().isEmpty()) {
                voiceError(DictationState.emptyResultFailure(result.stopReason()));
                return;
            }
            recording = null;
            dictation.endRecording();
            transcript = result;
            dictation.setText(result.text());
            if (draft != null) {
                draft.setText(result.text());
                draft.setSelection(draft.length());
            }
            syncDraftDecimalPeriod();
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
        }, reason -> {
            if (recording != activeSession) return;
            voiceError(reason);
        });
    }

    private void finishRecording() {
        if (recording == null || !dictation.beginFinalizing()) return;
        recording.finish();
        if (dictationPanel != null) {
            dictationPanel.render(dictation.phase(), dictation.elapsedMs(), 0f);
        }
        refresh();
    }

    private void voiceError(Dictation.FailureReason reason) {
        cancelVoice();
        dictation.setError(reason);
        refresh();
    }

    private void dismissVoiceError() {
        if (!dictation.hasError()) return;
        dictation.clearError();
        refresh();
    }

    private void stopRecording() {
        if (recording != null) recording.cancel();
        recording = null;
        dictation.endRecording();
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
            voiceError(Dictation.FailureReason.EMPTY_SPEECH);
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
        if (decimalPeriod.onCommit(chinese(), edited, false)) {
            updateControls();
        }
    }

    private void refresh() {
        syncDraftViews();
        if (candidateStrip == null) return;
        boolean showRimeRecovery = rimeRecoveryPromptVisible && !loading && (engineVersion == null || rimeBlocked);
        boolean idle = recording == null && pending.isEmpty() && !state.active()
                && transcript == null && !dictation.hasError() && !showRimeRecovery;
        panel.root.setVisibility(showingPanel ? View.VISIBLE : View.GONE);
        toolbar.setVisibility(idle && !showingPanel ? View.VISIBLE : View.GONE);
        candidateStrip.begin(state, !idle && !showingPanel, chinese(), !pending.isEmpty());
        if (layer.showSymbols() && chineseSymbols != chineseMarks()) updateSymbolKeys();
        updateControls();
        if (recording != null) {
            candidateStrip.setPreeditText(
                    DictationState.recordingHeader(dictation.phase(), dictation.elapsedMs()), "");
            if (dictation.isListening()) {
                candidateStrip.choice("说完了", ui.palette.gold, v -> finishRecording());
            }
            candidateStrip.choice("取消", ui.palette.rose, v -> cancelVoice());
            if (dictationPanel != null) {
                dictationPanel.render(dictation.phase(), dictation.elapsedMs(), dictation.audioLevel());
            }
        } else if (!pending.isEmpty()) {
            candidateStrip.setPreeditText("写入失败，点文字重试", "");
            candidateStrip.choice(pending, ui.palette.gold, v -> flushRaw());
        } else if (state.active()) {
            RimeErrorPrompt.ActiveStripState activeStrip = RimeErrorPrompt.resolveActiveStrip(
                    state.hint(), engineVersion, loading, rimeBlocked, rimeStatus, rimeRecoveryDismissed);
            candidateStrip.setPreeditText(state.preedit(), activeStrip.hint());
            boolean hardwareKeyboard = isHardwareKeyboardActive();
            for (int i = 0; i < state.words().length; ++i) {
                final int index = i;
                candidateStrip.candidate(
                        state.words()[i], i, i == 0 ? ui.palette.gold : 0, hardwareKeyboard, v -> step(0, index));
            }
            if (!Arrays.asList(state.words()).contains(state.input())) {
                candidateStrip.rawInput(state.input(), ui.palette.rose, hardwareKeyboard, v -> flushRaw());
            }
            if (activeStrip.showRecoveryChoices()) {
                addRimeRecoveryChoices(activeStrip.recoveryPrompt());
            }
        } else if (transcript != null) {
            String stopNotice = DictationState.stopNotice(transcript.stopReason());
            if (stopNotice.isEmpty()) {
                candidateStrip.setPreeditText("点文字可修改", "");
            } else {
                candidateStrip.setPreeditText(stopNotice, "点文字可修改");
            }
            candidateStrip.choice("确认上屏", ui.palette.gold, v -> confirmVoice());
            if (suggestion != null && draft != null) {
                boolean original = draft.getText().toString().equals(transcript.text());
                candidateStrip.choice(original ? "常用改法" : "还原原文", ui.palette.rose, v -> {
                    if (draft == null) return;
                    draft.setText(original ? suggestion : transcript.text());
                    draft.setSelection(draft.length());
                    snapshotDraft();
                    syncDraftDecimalPeriod();
                    refresh();
                });
            }
            candidateStrip.choice("重说", ui.palette.paper, v -> {
                cancelVoice();
                startVoice();
            });
            candidateStrip.choice("取消", ui.palette.rose, v -> cancelVoice());
        } else if (dictation.hasError()) {
            DictationState.ErrorPrompt prompt = DictationState.errorPrompt(dictation.error());
            candidateStrip.setPreeditText(prompt.message(), "");
            if (prompt.primaryAction() == DictationState.ErrorAction.GRANT_PERMISSION) {
                candidateStrip.choice(prompt.primaryLabel(), ui.palette.gold, v -> {
                    dismissVoiceError();
                    startActivity(new Intent(this, MainActivity.class)
                            .putExtra(MainActivity.EXTRA_REQUEST_MICROPHONE, true)
                            .putExtra(MainActivity.EXTRA_MIC_RECOVERY, true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                });
            } else {
                candidateStrip.choice(prompt.primaryLabel(), ui.palette.gold, v -> {
                    dismissVoiceError();
                    startVoice();
                });
            }
            candidateStrip.choice("关闭", ui.palette.rose, v -> dismissVoiceError());
        } else if (showRimeRecovery) {
            RimeErrorPrompt.Prompt prompt = RimeErrorPrompt.ofStatus(rimeStatus, rimeBlocked);
            candidateStrip.setPreeditText(prompt.message(), "");
            addRimeRecoveryChoices(prompt);
        } else {
            updateToolbar();
        }
        candidateStrip.finish();
    }

    private void addRimeRecoveryChoices(RimeErrorPrompt.Prompt prompt) {
        if (prompt.primaryAction() == RimeErrorPrompt.Action.OPEN_SETTINGS) {
            candidateStrip.choice(prompt.primaryLabel(), ui.palette.gold, v -> {
                dismissRimeRecoveryPrompt();
                openRimeSettings();
            });
            candidateStrip.choice("重试", ui.palette.paper, v -> triggerRimeRecovery(false));
            candidateStrip.choice("修复词库", ui.palette.paper, v -> triggerRimeRecovery(true));
        } else if (prompt.primaryAction() == RimeErrorPrompt.Action.REPAIR) {
            candidateStrip.choice("修复词库", ui.palette.gold, v -> triggerRimeRecovery(true));
            candidateStrip.choice("重试", ui.palette.paper, v -> triggerRimeRecovery(false));
        } else {
            candidateStrip.choice("重试", ui.palette.gold, v -> triggerRimeRecovery(false));
            candidateStrip.choice("修复词库", ui.palette.paper, v -> triggerRimeRecovery(true));
        }
        candidateStrip.choice("关闭", ui.palette.rose, v -> dismissRimeRecoveryPrompt());
    }

    private void onToolbarModeClick() {
        switch (RimeErrorPrompt.resolveToolbarClick(
                policy.directOnly(), engineVersion != null, loading, rimeBlocked)) {
            case SWITCH_LANGUAGE -> switchLanguage();
            case SHOW_RECOVERY -> {
                rimeRecoveryPromptVisible = true;
                rimeRecoveryDismissed = false;
                refresh();
            }
            case NO_OP -> {}
        }
    }

    private void initToolbar(boolean landscape) {
        int toolSizeDp = landscape ? 38 : 43;
        var dream = ui.imeAutoSizeButton("✦", 0, 24, toolSizeDp, v -> openSettings(true));
        dream.setContentDescription("梦游设置");
        dream.setTextColor(ui.palette.onDream);
        dream.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, ui.palette.dreamGradient()));
        ((GradientDrawable) dream.getBackground()).setShape(GradientDrawable.OVAL);
        tool(dream);
        modeLabel = ui.imeAutoSizeButton("", 0, 16, toolSizeDp, v -> onToolbarModeClick());
        modeLabel.setContentDescription("切换中英文");
        tool(modeLabel, true);
        tool(ui.iconButton(R.drawable.ic_settings, "设置", 0, ui.palette.ink, v -> openSettings(false)));
        tool(ui.iconButton(R.drawable.ic_keyboard, "切换键盘", 0, ui.palette.ink,
                v -> getSystemService(InputMethodManager.class).showInputMethodPicker()));
        var face = ui.imeAutoSizeButton("☺︎", 0, 24, toolSizeDp, v -> openPanel(Symbols.Category.EMOJI));
        face.setContentDescription("表情");
        tool(face);
        voiceButton = ui.iconButton(R.drawable.ic_mic, "离线听写", 0, ui.palette.ink, v -> startVoice());
        tool(voiceButton);
        var hide = ui.imeAutoSizeButton("﹀", 0, 18, toolSizeDp, v -> requestHideSelf(0));
        hide.setContentDescription("收起键盘");
        tool(hide);
    }

    private void tool(View button) {
        tool(button, false);
    }

    private void tool(View button, boolean expandWidth) {
        var slot = new FrameLayout(this);
        int size = ui.dp(isLandscape() ? 38 : 43);
        if (!(button.getBackground() instanceof GradientDrawable)) {
            button.setBackground(ui.ripple(ui.palette.toolbarButton, 24));
        }
        int width = size;
        if (expandWidth) {
            width = FrameLayout.LayoutParams.WRAP_CONTENT;
            button.setMinimumWidth(size);
            if (button instanceof TextView textButton) {
                textButton.setMinWidth(size);
            }
            int padX = ui.dp(4);
            button.setPadding(padX, 0, padX, 0);
        }
        slot.addView(button, new FrameLayout.LayoutParams(width, size, Gravity.CENTER));
        toolbar.addView(slot, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private void updateToolbar() {
        modeLabel.setText(policy.toolbarModeLabel(chinese(), engineVersion != null, loading, rimeBlocked));
        modeLabel.setEnabled(!policy.directOnly() && !loading);
        modeLabel.setContentDescription(policy.modeLabel(fieldChinese, engineVersion != null, loading, rimeBlocked));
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
        Rime.removeStatusListener(rimeStatusListener);
        cancelKeyInteractions();
        JizhuEventReporter.get(this).setHabitListener(null);
        cancelVoice();
        Dictation.releaseModel();
        super.onDestroy();
    }
}
