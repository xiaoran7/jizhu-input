package dev.tanner.jizhu;

import android.Manifest;
import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Typeface;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

public final class MainActivity extends Activity {
    static final String EXTRA_MIC_RECOVERY = "mic_recovery";
    static final String EXTRA_REQUEST_MICROPHONE = "request_microphone";
    static final String EXTRA_RIME_RECOVERY = "rime_recovery";
    private static final int REQUEST_RECORD_AUDIO = 1;
    private static final String PREF_MIC_REQUESTED = "mic_permission_requested";

    private Ui ui;
    private ScrollView scroll;
    private View trialPanelView;
    private View rimePanelView;
    private View syncPanelView;
    private TextView status;
    private Button keyboard;
    private Button microphone;
    private TextView micHint;
    private LinearLayout rimeBanner;
    private TextView rimeBannerText;
    private TextView rimeBannerDetail;
    private Button rimeRepairButton;
    private final java.util.function.Consumer<Rime.Status> rimeStatusListener = this::renderRimeStatus;
    private TextView unsavedBadge;
    private LinearLayout syncBanner;
    private TextView syncBannerText;
    private Button syncRetryButton;
    private TextView saveFeedback;
    private Switch share;
    private Switch english;
    private Switch dream;
    private Switch voice;
    private EditText address;
    private EditText token;
    private Button tokenVisibilityButton;
    private TextView tokenClearNotice;
    private Button saveButton;
    private JizhuEventReporter events;
    private SharedPreferences preferences;
    private SetupState.SyncForm syncForm;
    private final SetupState.BackGuard backGuard = new SetupState.BackGuard();
    private final SetupState.SaveVerification saveVerification = new SetupState.SaveVerification();
    private Api33Back api33Back;
    private AlertDialog unsavedDialog;
    private boolean updatingFields;
    private boolean micRecoveryHighlight;
    private final ContentObserver keyboardChanges = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { updateKeyboard(); }
    };

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private static final class Api33Back {
        private final OnBackInvokedCallback callback;

        Api33Back(Runnable onBack) {
            this.callback = onBack::run;
        }

        void register(Activity activity) {
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
        }

        void unregister(Activity activity) {
            activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(callback);
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new Ui(this);
        events = JizhuEventReporter.get(this);
        preferences = getSharedPreferences("jizhu_input", Context.MODE_PRIVATE);
        syncForm = new SetupState.SyncForm(events.settings());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            api33Back = new Api33Back(this::handleBackPressed);
        }
        int cream = getColor(R.color.jizhu_cream);
        WindowInsetsHelper.applyLegacySystemBarColors(getWindow(), cream);
        var root = new FrameLayout(this);
        root.setBackgroundColor(cream);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            WindowInsetsHelper.Edges edges = WindowInsetsHelper.activityInsets(insets);
            v.setPadding(edges.left(), edges.top(), edges.right(), edges.bottom());
            return insets;
        });
        scroll = new ScrollView(this);
        int width = getResources().getConfiguration().screenWidthDp > 580 ? ui.dp(580) : -1;
        root.addView(scroll, new FrameLayout.LayoutParams(width, -1, Gravity.CENTER_HORIZONTAL));
        var content = ui.column();
        content.setFocusableInTouchMode(true);
        content.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(28));
        scroll.addView(content);
        content.addView(header());
        trialPanelView = trialPanel();
        content.addView(trialPanelView);
        var rimeGap = new LinearLayout.LayoutParams(-1, -2);
        rimeGap.topMargin = ui.dp(16);
        rimePanelView = rimePanel();
        content.addView(rimePanelView, rimeGap);
        var gap = new LinearLayout.LayoutParams(-1, -2);
        gap.topMargin = ui.dp(16);
        syncPanelView = syncPanel();
        content.addView(syncPanelView, gap);
        setContentView(root);
        applyLaunchIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyLaunchIntent(intent);
        updateMicrophoneState();
    }

    private void applyLaunchIntent(Intent intent) {
        if (intent == null) return;
        if (intent.getBooleanExtra("dream", false)) {
            scroll.post(() -> scroll.smoothScrollTo(0, syncPanelView.getTop()));
        }
        if (intent.getBooleanExtra(EXTRA_RIME_RECOVERY, false)) {
            scroll.post(() -> scroll.smoothScrollTo(0, rimePanelView.getTop()));
        }
        if (intent.getBooleanExtra(EXTRA_MIC_RECOVERY, false)) {
            micRecoveryHighlight = true;
            scroll.post(() -> scroll.smoothScrollTo(0, trialPanelView.getTop()));
        }
        if (intent.getBooleanExtra(EXTRA_REQUEST_MICROPHONE, false)) {
            requestMicrophonePermission();
        }
    }

    private void requestMicrophonePermission() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            updateMicrophoneState();
            return;
        }
        boolean hasRequested = preferences.getBoolean(PREF_MIC_REQUESTED, false);
        boolean showRationale = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO);
        if (SetupState.MicPermission.evaluate(false, hasRequested, showRationale)
                == SetupState.MicPermission.Mode.PERMANENTLY_DENIED) {
            openAppPermissionSettings();
            return;
        }
        preferences.edit().putBoolean(PREF_MIC_REQUESTED, true).apply();
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_RECORD_AUDIO);
    }

    private View header() {
        var header = new FrameLayout(this);
        var portrait = new ImageView(this);
        portrait.setImageResource(R.drawable.osmanthus);
        portrait.setScaleType(ImageView.ScaleType.FIT_END);
        int width = Math.min(252, getResources().getConfiguration().screenWidthDp * 3 / 5);
        portrait.setTranslationY(ui.dp(width / 44));
        header.addView(portrait, new FrameLayout.LayoutParams(ui.dp(width), ui.dp(172), Gravity.END | Gravity.BOTTOM));

        var intro = ui.column();
        intro.setPadding(ui.dp(12), ui.dp(16), 0, ui.dp(20));
        TextView name = ui.label(getString(R.string.app_name), 32);
        name.setTypeface(Typeface.SERIF, Typeface.BOLD);
        name.setLetterSpacing(0.04f);
        intro.addView(name);
        status = ui.label("", 14);
        status.setTextColor(ui.palette.muted);
        status.setPadding(0, ui.dp(6), 0, ui.dp(18));
        intro.addView(status);
        keyboard = ui.button("", ui.palette.ink, 15, null);
        keyboard.setPadding(ui.dp(20), 0, ui.dp(20), 0);
        intro.addView(keyboard, -2, ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        header.addView(intro, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL));
        return header;
    }

    private LinearLayout panel() {
        var panel = ui.column();
        panel.setBackground(ui.surface(ui.palette.paper, 22));
        panel.setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(18));
        return panel;
    }

    private View trialPanel() {
        var panel = panel();
        var line = ui.row();
        line.addView(ui.heading("键盘试打"), new LinearLayout.LayoutParams(0, -2, 1));
        microphone = ui.button("允许使用麦克风", ui.palette.gold, 14, null);
        ui.icon(microphone, R.drawable.ic_mic, ui.palette.onGold);
        microphone.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        line.addView(microphone, -2, ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        panel.addView(line);
        micHint = ui.label("", 13);
        micHint.setTextColor(ui.palette.statusWarn);
        micHint.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        micHint.setBackground(ui.surface(ui.palette.statusWarnBg, 10));
        micHint.setVisibility(View.GONE);
        var hintParams = new LinearLayout.LayoutParams(-1, -2);
        hintParams.topMargin = ui.dp(10);
        panel.addView(micHint, hintParams);
        EditText trial = field("试试输入 nihaoshijie", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        trial.setMinLines(2);
        trial.setGravity(Gravity.TOP);
        trial.setSaveEnabled(false);
        var params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = ui.dp(12);
        panel.addView(trial, params);
        return panel;
    }

    private View rimePanel() {
        var panel = panel();
        panel.addView(ui.heading("拼音词库"), -1, -2);

        rimeBanner = ui.column();
        rimeBanner.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        rimeBannerText = ui.label("", 13);
        rimeBanner.addView(rimeBannerText, -1, -2);

        rimeBannerDetail = ui.label("", 12);
        rimeBannerDetail.setTextColor(ui.palette.muted);
        rimeBannerDetail.setVisibility(View.GONE);
        var detailParams = new LinearLayout.LayoutParams(-1, -2);
        detailParams.topMargin = ui.dp(4);
        rimeBanner.addView(rimeBannerDetail, detailParams);

        rimeRepairButton = ui.button("修复词库 / 重新部署", ui.palette.gold, 13,
                v -> Rime.retryPrepare(getApplicationContext(), true, null));
        rimeRepairButton.setPadding(ui.dp(14), 0, ui.dp(14), 0);
        var repairParams = new LinearLayout.LayoutParams(-2, ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        repairParams.topMargin = ui.dp(10);
        rimeBanner.addView(rimeRepairButton, repairParams);

        var bannerParams = new LinearLayout.LayoutParams(-1, -2);
        bannerParams.topMargin = ui.dp(8);
        panel.addView(rimeBanner, bannerParams);
        renderRimeStatus(Rime.status());
        return panel;
    }

    private void renderRimeStatus(Rime.Status rimeStatus) {
        if (isFinishing() || isDestroyed() || rimeBanner == null) return;
        SetupState.RimeEngineStatus.Presentation view = SetupState.RimeEngineStatus.present(rimeStatus);
        switch (view.tone()) {
            case READY -> {
                rimeBanner.setBackground(ui.surface(ui.palette.fieldSurface, 12));
                rimeBannerText.setTextColor(ui.palette.statusSuccess);
            }
            case LOADING -> {
                rimeBanner.setBackground(ui.surface(ui.palette.statusWarnBg, 12, 1, ui.palette.statusWarn));
                rimeBannerText.setTextColor(ui.palette.statusWarn);
            }
            case ERROR -> {
                rimeBanner.setBackground(ui.surface(ui.palette.statusErrorBg, 12, 1, ui.palette.statusError));
                rimeBannerText.setTextColor(ui.palette.statusError);
            }
            case IDLE -> {
                rimeBanner.setBackground(ui.surface(ui.palette.fieldSurface, 12));
                rimeBannerText.setTextColor(ui.palette.muted);
            }
        }
        rimeBannerText.setText(view.summary());
        if (view.detail().isEmpty()) {
            rimeBannerDetail.setText("");
            rimeBannerDetail.setVisibility(View.GONE);
        } else {
            rimeBannerDetail.setText(view.detail());
            rimeBannerDetail.setVisibility(View.VISIBLE);
        }
        rimeRepairButton.setText(view.buttonLabel());
        rimeRepairButton.setEnabled(view.buttonEnabled());
        rimeRepairButton.setAlpha(view.buttonEnabled() ? 1f : 0.65f);
    }

    private View syncPanel() {
        var panel = panel();
        var headerRow = ui.row();
        headerRow.addView(ui.heading("数据同步"), new LinearLayout.LayoutParams(0, ui.dp(36), 1));
        unsavedBadge = ui.label("未保存", 12);
        unsavedBadge.setTextColor(ui.palette.statusWarn);
        unsavedBadge.setBackground(ui.surface(ui.palette.statusWarnBg, 8, 1, ui.palette.statusWarn));
        unsavedBadge.setPadding(ui.dp(8), ui.dp(3), ui.dp(8), ui.dp(3));
        unsavedBadge.setVisibility(View.GONE);
        headerRow.addView(unsavedBadge, -2, -2);
        panel.addView(headerRow, -1, -2);

        syncBanner = ui.column();
        syncBanner.setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10));
        syncBanner.setVisibility(View.GONE);
        syncBannerText = ui.label("", 13);
        syncBanner.addView(syncBannerText, -1, -2);
        syncRetryButton = ui.button("重试上传", ui.palette.gold, 13, v -> events.retryNow());
        syncRetryButton.setPadding(ui.dp(14), 0, ui.dp(14), 0);
        var retryParams = new LinearLayout.LayoutParams(-2, ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        retryParams.topMargin = ui.dp(8);
        syncBanner.addView(syncRetryButton, retryParams);
        var bannerParams = new LinearLayout.LayoutParams(-1, -2);
        bannerParams.topMargin = ui.dp(8);
        bannerParams.bottomMargin = ui.dp(6);
        panel.addView(syncBanner, bannerParams);

        panel.addView(deviceIdentityRow(), bannerParams);

        share = syncOption(panel, "同步拼音选词", events.settings().enabled(),
                "新确认的拼音、候选、应用包名、设备标识、时间和引擎版本会同步到自建服务。关闭后暂停补传。");
        english = syncOption(panel, "同步英文选词", events.settings().english(),
                "只同步点选的英文补全和纠错，包括原拼写、选词、应用包名、设备标识、时间和引擎版本。空格和原文直出不记录。关闭后暂停补传。");
        dream = syncOption(panel, "拉取梦游习惯", events.settings().dream(),
                "打开键盘或设置时，按本机设备标识从自建服务拉取 AI 总结的中英文常用词。关闭并保存后移除本机梦游词。选词上传由上方开关单独控制。");
        voice = syncOption(panel, "同步听写和纠错", events.settings().voice(),
                "听写在本机识别。确认上屏后保存识别原文、改稿、时间、模型版本、应用和设备标识。开启后将新记录同步到自建服务，录音只在内存中处理。");

        share.setOnCheckedChangeListener((button, checked) -> onFormUserEdited());
        english.setOnCheckedChangeListener((button, checked) -> onFormUserEdited());
        dream.setOnCheckedChangeListener((button, checked) -> onFormUserEdited());
        voice.setOnCheckedChangeListener((button, checked) -> onFormUserEdited());

        var divider = new View(this);
        divider.setBackgroundColor(ui.palette.line);
        panel.addView(divider, -1, ui.dp(1));
        address = field("https://", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        addField(panel, "服务地址", address);
        token = field("本机回环可留空", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        addTokenField(panel);

        tokenClearNotice = ui.label("服务地址源站已变更，已自动清空原访问令牌，请重新填写。", 13);
        tokenClearNotice.setTextColor(ui.palette.statusWarn);
        tokenClearNotice.setBackground(ui.surface(ui.palette.statusWarnBg, 10));
        tokenClearNotice.setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(8));
        tokenClearNotice.setVisibility(View.GONE);
        var noticeParams = new LinearLayout.LayoutParams(-1, -2);
        noticeParams.topMargin = ui.dp(8);
        panel.addView(tokenClearNotice, noticeParams);

        updatingFields = true;
        address.setText(events.settings().address());
        token.setText(events.settings().token());
        updatingFields = false;

        token.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable value) {
                if (updatingFields) return;
                syncForm.onTokenUserEdited();
                token.setError(null);
                updateTokenClearNotice();
                onFormUserEdited();
            }
        });
        address.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable value) {
                if (updatingFields) return;
                address.setError(null);
                if (syncForm.shouldClearTokenOnAddressChange(value.toString())) {
                    updatingFields = true;
                    token.getText().clear();
                    updatingFields = false;
                    updateTokenClearNotice();
                }
                onFormUserEdited();
            }
        });
        token.setSaveEnabled(false);
        token.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_DONE);
        applyTokenVisibility(false);

        saveButton = ui.button("保存设置", ui.palette.gold, 16, v -> saveSyncSettings(v, false));
        var params = new LinearLayout.LayoutParams(-1, ui.dp(50));
        params.topMargin = ui.dp(20);
        panel.addView(saveButton, params);

        saveFeedback = ui.label("", 13);
        saveFeedback.setPadding(0, ui.dp(10), 0, 0);
        saveFeedback.setVisibility(View.GONE);
        panel.addView(saveFeedback, -1, -2);
        renderSaveState();
        updateDirtyState();
        return panel;
    }

    private View deviceIdentityRow() {
        String fullId = events.deviceId();
        String badgeText = SetupState.DeviceIdentity.badgeLabel(fullId);
        var row = ui.row();
        row.setBackground(ui.surface(ui.palette.fieldSurface, 12));
        row.setPadding(ui.dp(12), ui.dp(8), ui.dp(8), ui.dp(8));

        var info = ui.column();
        var title = ui.label("本机设备", 12);
        title.setTextColor(ui.palette.muted);
        info.addView(title);
        var badge = ui.label(badgeText, 15);
        badge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        info.addView(badge);
        row.addView(info, new LinearLayout.LayoutParams(0, -2, 1));

        final Button copyButton = ui.button("复制完整 ID", ui.palette.paper, 13, null);
        copyButton.setBackground(ui.ripple(ui.palette.paper, 10, 1, ui.palette.border));
        copyButton.setMinWidth(ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        copyButton.setMinimumWidth(ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        copyButton.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        copyButton.setContentDescription("复制完整设备标识，" + badgeText);
        final Runnable resetLabel = () -> copyButton.setText("复制完整 ID");
        copyButton.setOnClickListener(v -> {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            if (clipboard != null && fullId != null && !fullId.isEmpty()) {
                clipboard.setPrimaryClip(ClipData.newPlainText("机杼设备标识", fullId));
                copyButton.removeCallbacks(resetLabel);
                copyButton.setText("已复制");
                copyButton.postDelayed(resetLabel, 2000);
            }
        });
        copyButton.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { copyButton.removeCallbacks(resetLabel); }
        });
        var buttonParams = new LinearLayout.LayoutParams(-2, ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        buttonParams.leftMargin = ui.dp(8);
        row.addView(copyButton, buttonParams);
        return row;
    }

    private void addTokenField(LinearLayout panel) {
        var label = ui.label("访问令牌", 14);
        label.setPadding(0, ui.dp(16), 0, ui.dp(8));
        token.setId(View.generateViewId());
        label.setLabelFor(token.getId());
        panel.addView(label);

        var row = ui.row();
        row.addView(token, new LinearLayout.LayoutParams(0, -2, 1));
        tokenVisibilityButton = ui.button(syncForm.tokenVisibilityButtonLabel(), ui.palette.fieldSurface, 13,
                v -> applyTokenVisibility(syncForm.toggleTokenVisibility()));
        tokenVisibilityButton.setBackground(ui.ripple(ui.palette.fieldSurface, 12, 1, ui.palette.border));
        tokenVisibilityButton.setMinWidth(ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        tokenVisibilityButton.setMinimumWidth(ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        tokenVisibilityButton.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        var toggleParams = new LinearLayout.LayoutParams(-2, ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        toggleParams.leftMargin = ui.dp(8);
        row.addView(tokenVisibilityButton, toggleParams);
        panel.addView(row, -1, -2);
    }

    private void applyTokenVisibility(boolean visible) {
        syncForm.setTokenVisible(visible);
        if (token != null) {
            int selectionStart = token.getSelectionStart();
            int selectionEnd = token.getSelectionEnd();
            int inputType = InputType.TYPE_CLASS_TEXT
                    | (visible ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD : InputType.TYPE_TEXT_VARIATION_PASSWORD);
            if (token.getInputType() != inputType) {
                Typeface currentTypeface = token.getTypeface();
                boolean previousUpdating = updatingFields;
                updatingFields = true;
                try {
                    token.setInputType(inputType);
                    token.setTypeface(currentTypeface);
                    token.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_DONE);
                    token.setSaveEnabled(false);
                    int length = token.getText() == null ? 0 : token.getText().length();
                    if (selectionStart >= 0 && selectionEnd >= 0) {
                        int clampedStart = Math.max(0, Math.min(selectionStart, length));
                        int clampedEnd = Math.max(0, Math.min(selectionEnd, length));
                        token.setSelection(clampedStart, clampedEnd);
                    }
                } finally {
                    updatingFields = previousUpdating;
                }
            }
        }
        if (tokenVisibilityButton != null) {
            tokenVisibilityButton.setText(syncForm.tokenVisibilityButtonLabel());
            tokenVisibilityButton.setContentDescription(syncForm.tokenVisibilityContentDescription());
        }
    }

    private void updateTokenClearNotice() {
        if (tokenClearNotice != null) {
            tokenClearNotice.setVisibility(syncForm.isTokenClearedNoticeVisible() ? View.VISIBLE : View.GONE);
        }
    }

    private void onFormUserEdited() {
        if (saveVerification.isVerifying() || saveVerification.hasFeedback()) {
            saveVerification.cancel();
            renderSaveState();
        }
        updateDirtyState();
    }

    private void renderSaveState() {
        if (saveButton != null) {
            boolean verifying = saveVerification.isVerifying();
            saveButton.setText(saveVerification.saveButtonLabel());
            saveButton.setEnabled(!verifying);
            saveButton.setAlpha(verifying ? 0.65f : 1f);
        }
        if (saveFeedback != null) {
            if (saveVerification.hasFeedback()) {
                saveFeedback.setText(saveVerification.feedbackText());
                saveFeedback.setTextColor(feedbackColor(saveVerification.feedbackTone()));
                saveFeedback.setVisibility(View.VISIBLE);
            } else {
                saveFeedback.setText("");
                saveFeedback.setVisibility(View.GONE);
            }
        }
    }

    private int feedbackColor(SetupState.SaveVerification.FeedbackTone tone) {
        return switch (tone) {
            case SUCCESS -> ui.palette.statusSuccess;
            case WARN -> ui.palette.statusWarn;
            case ERROR -> ui.palette.statusError;
            case MUTED, NONE -> ui.palette.muted;
        };
    }

    private boolean saveSyncSettings(View anchor, boolean finishOnSuccess) {
        if (saveVerification.isVerifying() && !finishOnSuccess) return false;
        address.setError(null);
        token.setError(null);
        try {
            events.configure(address.getText().toString(), token.getText().toString(),
                    share.isChecked(), voice.isChecked(), english.isChecked(), dream.isChecked());
        } catch (JizhuEventReporter.ConfigException error) {
            if (error.field == JizhuEventReporter.ConfigException.Field.TOKEN) {
                token.setError("远程 HTTPS 服务需要填写访问令牌");
                token.requestFocus();
            } else {
                address.setError("请填写 HTTPS 服务地址，本机可用 http://127.0.0.1:4393");
                address.requestFocus();
            }
            return false;
        } catch (IllegalArgumentException error) {
            address.setError("请填写 HTTPS 服务地址，本机可用 http://127.0.0.1:4393");
            address.requestFocus();
            return false;
        }
        JizhuEventReporter.Settings saved = events.settings();
        syncForm.onSaved(saved);
        applyTokenVisibility(false);
        updateTokenClearNotice();
        updatingFields = true;
        address.setText(saved.address());
        token.setText(saved.token());
        updatingFields = false;
        updateDirtyState();
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null && anchor != null) imm.hideSoftInputFromWindow(anchor.getWindowToken(), 0);

        if (finishOnSuccess) {
            saveVerification.cancel();
            renderSaveState();
            return true;
        }
        if (!saved.uploadsEnabled() && !saved.dream()) {
            saveVerification.showSavedDisabled();
            renderSaveState();
            return true;
        }
        int generation = saveVerification.begin();
        renderSaveState();
        events.verifyConnection(saved, result -> {
            if (isFinishing() || isDestroyed()) return;
            if (!saveVerification.finish(generation, result)) return;
            renderSaveState();
        });
        return true;
    }

    private boolean isSyncFormDirty() {
        return syncForm.isDirty(
                address.getText().toString(),
                token.getText().toString(),
                share.isChecked(),
                voice.isChecked(),
                english.isChecked(),
                dream.isChecked());
    }

    private void updateDirtyState() {
        boolean dirty = isSyncFormDirty();
        unsavedBadge.setVisibility(dirty ? View.VISIBLE : View.GONE);
        syncBackGuard(dirty);
    }

    private void syncBackGuard(boolean dirty) {
        SetupState.BackGuard.Action action = backGuard.onDirtyChanged(dirty);
        if (api33Back == null) return;
        if (action == SetupState.BackGuard.Action.REGISTER) {
            api33Back.register(this);
        } else if (action == SetupState.BackGuard.Action.UNREGISTER) {
            api33Back.unregister(this);
        }
    }

    private void unregisterBackGuardOnDestroy() {
        if (backGuard.onDestroy() == SetupState.BackGuard.Action.UNREGISTER && api33Back != null) {
            api33Back.unregister(this);
        }
    }

    private void handleBackPressed() {
        if (SetupState.BackGuard.onBackRequested(isSyncFormDirty()) == SetupState.BackGuard.BackHandling.EXIT) {
            finish();
            return;
        }
        showUnsavedChangesDialog();
    }

    // API 33+ uses OnBackInvokedCallback via Api33Back; onBackPressed serves API 26-32 without AndroidX.
    @Override
    @SuppressLint("GestureBackNavigation")
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            super.onBackPressed();
            return;
        }
        if (SetupState.BackGuard.onBackRequested(isSyncFormDirty()) == SetupState.BackGuard.BackHandling.EXIT) {
            super.onBackPressed();
            return;
        }
        showUnsavedChangesDialog();
    }

    private void showUnsavedChangesDialog() {
        if (unsavedDialog != null && unsavedDialog.isShowing()) return;
        unsavedDialog = new AlertDialog.Builder(this)
                .setTitle("未保存的同步设置")
                .setMessage("当前同步设置尚未保存，是否保存后再退出？")
                .setPositiveButton("保存并退出", (dialog, which) -> {
                    if (saveSyncSettings(saveButton, true)) {
                        finish();
                    }
                })
                .setNegativeButton("放弃更改", (dialog, which) -> {
                    unregisterBackGuardOnDestroy();
                    finish();
                })
                .setNeutralButton("继续编辑", null)
                .create();
        unsavedDialog.setOnDismissListener(dialog -> {
            if (unsavedDialog == dialog) unsavedDialog = null;
        });
        unsavedDialog.show();
    }

    private void renderSyncRetryButton(JizhuEventReporter.SyncStatus status) {
        boolean busy = status.manualRetrying();
        syncRetryButton.setText(JizhuEventReporter.retryButtonLabel(status));
        syncRetryButton.setEnabled(!busy);
        syncRetryButton.setAlpha(busy ? 0.65f : 1f);
        syncRetryButton.setVisibility(View.VISIBLE);
    }

    private void renderSyncHealth(JizhuEventReporter.SyncStatus status) {
        if (status == null || status.state() == JizhuEventReporter.SyncStatus.State.DISABLED) {
            syncBanner.setVisibility(View.GONE);
            return;
        }
        String message = JizhuEventReporter.formatSyncBanner(status);
        switch (status.state()) {
            case PAUSED_AUTH, PAUSED_ERROR -> {
                syncBanner.setBackground(ui.surface(ui.palette.statusErrorBg, 12, 1, ui.palette.statusError));
                syncBannerText.setTextColor(ui.palette.statusError);
                syncBannerText.setText(message);
                renderSyncRetryButton(status);
                syncBanner.setVisibility(View.VISIBLE);
            }
            case RETRYING -> {
                syncBanner.setBackground(ui.surface(ui.palette.statusWarnBg, 12, 1, ui.palette.statusWarn));
                syncBannerText.setTextColor(ui.palette.statusWarn);
                syncBannerText.setText(message);
                renderSyncRetryButton(status);
                syncBanner.setVisibility(View.VISIBLE);
            }
            case IDLE -> {
                if (status.manualRetrying()) {
                    syncBanner.setBackground(ui.surface(ui.palette.statusWarnBg, 12));
                    syncBannerText.setTextColor(ui.palette.muted);
                    syncBannerText.setText(message.isEmpty() ? "正在重试同步…" : message);
                    renderSyncRetryButton(status);
                    syncBanner.setVisibility(View.VISIBLE);
                } else if (!message.isEmpty()) {
                    syncBanner.setBackground(ui.surface(ui.palette.statusWarnBg, 12));
                    syncBannerText.setTextColor(ui.palette.muted);
                    syncBannerText.setText(message);
                    syncRetryButton.setVisibility(View.GONE);
                    syncBanner.setVisibility(View.VISIBLE);
                } else {
                    syncBanner.setVisibility(View.GONE);
                }
            }
            case DISABLED -> syncBanner.setVisibility(View.GONE);
        }
    }

    private void updateMicrophoneState() {
        boolean granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        boolean hasRequested = preferences.getBoolean(PREF_MIC_REQUESTED, false);
        if (granted) {
            micRecoveryHighlight = false;
            if (hasRequested) {
                preferences.edit().putBoolean(PREF_MIC_REQUESTED,
                        SetupState.MicPermission.nextHasRequested(true, true)).apply();
            }
        }
        boolean showRationale = !granted && shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO);
        renderMicrophoneMode(SetupState.MicPermission.evaluate(granted, hasRequested, showRationale));
    }

    private void renderMicrophoneMode(SetupState.MicPermission.Mode mode) {
        if (mode == SetupState.MicPermission.Mode.GRANTED) {
            microphone.setVisibility(View.GONE);
            micHint.setVisibility(View.GONE);
            return;
        }
        microphone.setVisibility(View.VISIBLE);
        boolean emphasized = micRecoveryHighlight || mode == SetupState.MicPermission.Mode.PERMANENTLY_DENIED;
        if (mode == SetupState.MicPermission.Mode.PERMANENTLY_DENIED) {
            microphone.setText("去设置开启麦克风");
            microphone.setTextColor(ui.palette.onInk);
            ui.icon(microphone, R.drawable.ic_mic, ui.palette.onInk);
            microphone.setBackground(ui.ripple(ui.palette.ink, 10, emphasized ? 2 : 0, ui.palette.fieldFocusBorder));
            microphone.setOnClickListener(v -> openAppPermissionSettings());
            micHint.setText("麦克风权限已被系统拦截，请前往应用设置开启权限后返回");
            micHint.setTextColor(ui.palette.statusError);
            micHint.setBackground(ui.surface(ui.palette.statusErrorBg, 10, 1, ui.palette.statusError));
            micHint.setVisibility(View.VISIBLE);
        } else {
            microphone.setText("允许使用麦克风");
            microphone.setTextColor(ui.palette.onGold);
            ui.icon(microphone, R.drawable.ic_mic, ui.palette.onGold);
            microphone.setBackground(ui.ripple(ui.palette.gold, 10, emphasized ? 2 : 0, ui.palette.fieldFocusBorder));
            microphone.setOnClickListener(v -> {
                preferences.edit().putBoolean(PREF_MIC_REQUESTED, true).apply();
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_RECORD_AUDIO);
            });
            if (mode == SetupState.MicPermission.Mode.RATIONALE_NEEDED) {
                micHint.setText("离线听写需要麦克风权限，请再次点击授权");
                micHint.setTextColor(ui.palette.statusWarn);
                micHint.setBackground(ui.surface(ui.palette.statusWarnBg, 10));
                micHint.setVisibility(View.VISIBLE);
            } else if (micRecoveryHighlight) {
                micHint.setText("请允许使用麦克风以启用离线听写");
                micHint.setTextColor(ui.palette.statusWarn);
                micHint.setBackground(ui.surface(ui.palette.statusWarnBg, 10));
                micHint.setVisibility(View.VISIBLE);
            } else {
                micHint.setVisibility(View.GONE);
            }
        }
    }

    private void openAppPermissionSettings() {
        Intent settings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null));
        startActivity(settings);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_RECORD_AUDIO) return;
        boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        preferences.edit().putBoolean(PREF_MIC_REQUESTED,
                SetupState.MicPermission.nextHasRequested(granted, true)).apply();
        if (granted) micRecoveryHighlight = false;
        boolean showRationale = !granted && shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO);
        renderMicrophoneMode(SetupState.MicPermission.onPermissionResult(granted, showRationale));
    }

    private Switch syncOption(LinearLayout panel, String title, boolean enabled, String detail) {
        LinearLayout line = ui.row();
        var label = ui.label(title, 16);
        line.addView(label);
        var help = ui.iconButton(R.drawable.ic_help, "查看" + title + "内容", 0, ui.palette.muted, v ->
                new AlertDialog.Builder(this).setTitle(title).setMessage(detail).setPositiveButton("知道了", null).show());
        line.addView(help, ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP), ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        var option = new Switch(this);
        option.setContentDescription(title);
        option.setChecked(enabled);
        int[][] states = {{android.R.attr.state_checked}, {}};
        option.setThumbTintList(new ColorStateList(states, new int[]{ui.palette.switchThumbOn, ui.palette.switchThumbOff}));
        option.setTrackTintList(new ColorStateList(states, new int[]{ui.palette.switchTrackOn, ui.palette.switchTrackOff}));
        line.addView(option, new LinearLayout.LayoutParams(0, ui.dp(52), 1));
        label.setOnClickListener(v -> option.toggle());
        panel.addView(line);
        return option;
    }

    private void addField(LinearLayout panel, String title, EditText field) {
        var label = ui.label(title, 14);
        label.setPadding(0, ui.dp(16), 0, ui.dp(8));
        field.setId(View.generateViewId());
        label.setLabelFor(field.getId());
        panel.addView(label);
        panel.addView(field, -1, -2);
    }

    private EditText field(String hint, int type) {
        var field = new EditText(this);
        field.setTextColor(ui.palette.ink);
        field.setHintTextColor(ui.palette.muted);
        field.setTextSize(16);
        field.setHint(hint);
        if ((type & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0) field.setSingleLine(true);
        field.setInputType(type);
        var background = new StateListDrawable();
        var focused = ui.surface(ui.palette.paper, 12);
        focused.setStroke(ui.dp(2), ui.palette.fieldFocusBorder);
        background.addState(new int[]{android.R.attr.state_focused}, focused);
        background.addState(new int[]{}, ui.surface(ui.palette.fieldSurface, 12));
        field.setBackground(background);
        field.setPadding(ui.dp(14), ui.dp(13), ui.dp(14), ui.dp(13));
        return field;
    }

    @Override protected void onResume() {
        super.onResume();
        getContentResolver().registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD),
                false, keyboardChanges);
        updateKeyboard();
        updateMicrophoneState();
        Rime.addStatusListener(rimeStatusListener);
        renderRimeStatus(Rime.status());
        events.setSyncStatusListener(this::renderSyncHealth);
        events.refreshSyncStatus();
        events.retry();
        events.refreshHabits();
    }

    @Override protected void onPause() {
        applyTokenVisibility(false);
        Rime.removeStatusListener(rimeStatusListener);
        events.setSyncStatusListener(null);
        getContentResolver().unregisterContentObserver(keyboardChanges);
        super.onPause();
    }

    @Override protected void onDestroy() {
        unregisterBackGuardOnDestroy();
        if (unsavedDialog != null) {
            unsavedDialog.dismiss();
            unsavedDialog = null;
        }
        super.onDestroy();
    }

    private void updateKeyboard() {
        boolean enabled = getSystemService(InputMethodManager.class).getEnabledInputMethodList().stream()
                .anyMatch(method -> method.getPackageName().equals(getPackageName()));
        String current = Settings.Secure.getString(getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        boolean selected = current != null && current.startsWith(getPackageName() + "/");
        status.setText(selected ? "当前输入法" : enabled ? "已启用，待切换" : "键盘未启用");
        var dot = ui.surface(selected ? ui.palette.statusReady : ui.palette.statusPending, 4);
        dot.setBounds(0, 0, ui.dp(8), ui.dp(8));
        status.setCompoundDrawables(dot, null, null, null);
        status.setCompoundDrawablePadding(ui.dp(7));
        keyboard.setText(enabled ? "切换输入法" : "启用键盘");
        keyboard.setOnClickListener(v -> {
            if (enabled) getSystemService(InputMethodManager.class).showInputMethodPicker();
            else startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
        });
    }
}
