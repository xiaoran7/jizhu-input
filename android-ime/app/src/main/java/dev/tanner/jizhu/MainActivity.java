package dev.tanner.jizhu;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.ContentObserver;
import android.graphics.Typeface;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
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

public final class MainActivity extends Activity {
    static final String EXTRA_MIC_RECOVERY = "mic_recovery";
    static final String EXTRA_REQUEST_MICROPHONE = "request_microphone";
    private static final int REQUEST_RECORD_AUDIO = 1;
    private static final String PREF_MIC_REQUESTED = "mic_permission_requested";

    private Ui ui;
    private ScrollView scroll;
    private View trialPanelView;
    private View syncPanelView;
    private TextView status;
    private Button keyboard;
    private Button microphone;
    private TextView micHint;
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
    private JizhuEventReporter events;
    private SharedPreferences preferences;
    private SetupState.SyncForm syncForm;
    private boolean updatingFields;
    private boolean micRecoveryHighlight;
    private int verifyGeneration;
    private final ContentObserver keyboardChanges = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { updateKeyboard(); }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new Ui(this);
        events = JizhuEventReporter.get(this);
        preferences = getSharedPreferences("jizhu_input", Context.MODE_PRIVATE);
        syncForm = new SetupState.SyncForm(events.settings());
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

        share = syncOption(panel, "同步拼音选词", events.settings().enabled(),
                "新确认的拼音、候选、应用包名、设备标识、时间和引擎版本会同步到自建服务。关闭后暂停补传。");
        english = syncOption(panel, "同步英文选词", events.settings().english(),
                "只同步点选的英文补全和纠错，包括原拼写、选词、应用包名、设备标识、时间和引擎版本。空格和原文直出不记录。关闭后暂停补传。");
        dream = syncOption(panel, "拉取梦游习惯", events.settings().dream(),
                "打开键盘或设置时，按本机设备标识从自建服务拉取 AI 总结的中英文常用词。关闭并保存后移除本机梦游词。选词上传由上方开关单独控制。");
        voice = syncOption(panel, "同步听写和纠错", events.settings().voice(),
                "听写在本机识别。确认上屏后保存识别原文、改稿、时间、模型版本、应用和设备标识。开启后将新记录同步到自建服务，录音只在内存中处理。");

        share.setOnCheckedChangeListener((button, checked) -> updateDirtyState());
        english.setOnCheckedChangeListener((button, checked) -> updateDirtyState());
        dream.setOnCheckedChangeListener((button, checked) -> updateDirtyState());
        voice.setOnCheckedChangeListener((button, checked) -> updateDirtyState());

        var divider = new View(this);
        divider.setBackgroundColor(ui.palette.line);
        panel.addView(divider, -1, ui.dp(1));
        address = field("https://", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        addField(panel, "服务地址", address);
        token = field("本机回环可留空", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        addField(panel, "访问令牌", token);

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
                updateDirtyState();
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
                }
                updateDirtyState();
            }
        });
        token.setSaveEnabled(false);
        token.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_DONE);
        var save = ui.button("保存设置", ui.palette.gold, 16, v -> saveSyncSettings(v));
        var params = new LinearLayout.LayoutParams(-1, ui.dp(50));
        params.topMargin = ui.dp(20);
        panel.addView(save, params);

        saveFeedback = ui.label("", 13);
        saveFeedback.setPadding(0, ui.dp(10), 0, 0);
        saveFeedback.setVisibility(View.GONE);
        panel.addView(saveFeedback, -1, -2);
        updateDirtyState();
        return panel;
    }

    private void saveSyncSettings(View anchor) {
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
            return;
        } catch (IllegalArgumentException error) {
            address.setError("请填写 HTTPS 服务地址，本机可用 http://127.0.0.1:4393");
            address.requestFocus();
            return;
        }
        JizhuEventReporter.Settings saved = events.settings();
        syncForm.onSaved(saved);
        updatingFields = true;
        address.setText(saved.address());
        token.setText(saved.token());
        updatingFields = false;
        updateDirtyState();
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(anchor.getWindowToken(), 0);

        int generation = ++verifyGeneration;
        if (!saved.uploadsEnabled() && !saved.dream()) {
            showSaveFeedback("已保存（同步已关闭）", ui.palette.muted);
            return;
        }
        showSaveFeedback("已保存，正在验证服务连接与令牌…", ui.palette.muted);
        events.verifyConnection(saved, result -> {
            if (generation != verifyGeneration || isFinishing() || isDestroyed()) return;
            renderVerificationResult(result);
        });
    }

    private void showSaveFeedback(String text, int color) {
        saveFeedback.setText(text);
        saveFeedback.setTextColor(color);
        saveFeedback.setVisibility(View.VISIBLE);
    }

    private void renderVerificationResult(JizhuEventReporter.VerificationResult result) {
        switch (result.state()) {
            case VERIFIED -> showSaveFeedback("已保存，连接与令牌验证通过", ui.palette.statusSuccess);
            case AUTH_ERROR -> showSaveFeedback("已保存，但认证失败（HTTP " + result.httpCode() + "），请检查访问令牌", ui.palette.statusError);
            case REQUEST_ERROR -> showSaveFeedback(
                    result.httpCode() == 200
                            ? "已保存，但该地址返回的不是机杼服务响应（HTTP 200），请检查服务地址"
                            : "已保存，但服务返回异常（HTTP " + result.httpCode() + "），请检查服务地址",
                    ui.palette.statusError);
            case UNREACHABLE -> showSaveFeedback(
                    result.httpCode() > 0
                            ? "已离线保存，服务端暂时不可用（HTTP " + result.httpCode() + "），稍后将自动重试"
                            : "已离线保存，暂时无法连接服务，恢复网络后将自动重试",
                    ui.palette.statusWarn);
        }
    }

    private void updateDirtyState() {
        boolean dirty = syncForm.isDirty(
                address.getText().toString(),
                token.getText().toString(),
                share.isChecked(),
                voice.isChecked(),
                english.isChecked(),
                dream.isChecked());
        unsavedBadge.setVisibility(dirty ? View.VISIBLE : View.GONE);
    }

    private void renderSyncHealth(JizhuEventReporter.SyncStatus status) {
        if (status == null || status.state() == JizhuEventReporter.SyncStatus.State.DISABLED) {
            syncBanner.setVisibility(View.GONE);
            return;
        }
        int pending = status.pendingCount();
        switch (status.state()) {
            case PAUSED_AUTH -> {
                syncBanner.setBackground(ui.surface(ui.palette.statusErrorBg, 12, 1, ui.palette.statusError));
                syncBannerText.setTextColor(ui.palette.statusError);
                String code = status.httpCode() > 0 ? "（HTTP " + status.httpCode() + "）" : "";
                syncBannerText.setText("上传已暂停：认证失败" + code + "，待上传 " + pending + " 条。请更新访问令牌后保存或重试。");
                syncRetryButton.setText("重试上传");
                syncRetryButton.setVisibility(View.VISIBLE);
                syncBanner.setVisibility(View.VISIBLE);
            }
            case PAUSED_ERROR -> {
                syncBanner.setBackground(ui.surface(ui.palette.statusErrorBg, 12, 1, ui.palette.statusError));
                syncBannerText.setTextColor(ui.palette.statusError);
                String code = status.httpCode() > 0 ? "（HTTP " + status.httpCode() + "）" : "";
                syncBannerText.setText("上传已暂停：" + status.reason() + code + "，待上传 " + pending + " 条。");
                syncRetryButton.setText("重试上传");
                syncRetryButton.setVisibility(View.VISIBLE);
                syncBanner.setVisibility(View.VISIBLE);
            }
            case RETRYING -> {
                syncBanner.setBackground(ui.surface(ui.palette.statusWarnBg, 12, 1, ui.palette.statusWarn));
                syncBannerText.setTextColor(ui.palette.statusWarn);
                String code = status.httpCode() > 0 ? "（HTTP " + status.httpCode() + "）" : "";
                syncBannerText.setText(status.reason() + code + "，待上传 " + pending + " 条。");
                syncRetryButton.setText("立即重试");
                syncRetryButton.setVisibility(View.VISIBLE);
                syncBanner.setVisibility(View.VISIBLE);
            }
            case IDLE -> {
                if (pending > 0) {
                    syncBanner.setBackground(ui.surface(ui.palette.statusWarnBg, 12));
                    syncBannerText.setTextColor(ui.palette.muted);
                    syncBannerText.setText("待上传 " + pending + " 条记录");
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
        events.setSyncStatusListener(this::renderSyncHealth);
        events.refreshSyncStatus();
        events.retry();
        events.refreshHabits();
    }

    @Override protected void onPause() {
        events.setSyncStatusListener(null);
        getContentResolver().unregisterContentObserver(keyboardChanges);
        super.onPause();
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
