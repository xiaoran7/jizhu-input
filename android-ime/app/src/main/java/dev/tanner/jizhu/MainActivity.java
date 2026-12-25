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
import android.text.InputType;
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
import android.widget.Toast;

public final class MainActivity extends Activity {
    private static final int REQUEST_RECORD_AUDIO = 1;
    private static final String PREF_MIC_REQUESTED = "mic_permission_requested";

    private Ui ui;
    private ScrollView scroll;
    private View syncPanelView;
    private TextView status;
    private Button keyboard;
    private Button microphone;
    private JizhuEventReporter events;
    private SharedPreferences preferences;
    private final ContentObserver keyboardChanges = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { updateKeyboard(); }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ui = new Ui(this);
        events = JizhuEventReporter.get(this);
        preferences = getSharedPreferences("jizhu_input", Context.MODE_PRIVATE);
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
        content.addView(trialPanel());
        var gap = new LinearLayout.LayoutParams(-1, -2);
        gap.topMargin = ui.dp(16);
        syncPanelView = syncPanel();
        content.addView(syncPanelView, gap);
        setContentView(root);
        handleLaunchIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleLaunchIntent(intent);
        updateMicrophoneButton();
    }

    private void handleLaunchIntent(Intent intent) {
        if (intent == null) return;
        if (intent.getBooleanExtra("dream", false)) {
            scroll.post(() -> scroll.smoothScrollTo(0, syncPanelView.getTop()));
        }
        if (intent.getBooleanExtra("request_microphone", false)) {
            requestMicrophonePermission();
        }
    }

    private void requestMicrophonePermission() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            updateMicrophoneButton();
            return;
        }
        boolean hasRequested = preferences.getBoolean(PREF_MIC_REQUESTED, false);
        boolean showRationale = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO);
        if (DictationState.shouldOpenAppSettingsForMicPermission(false, hasRequested, showRationale)) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
            return;
        }
        preferences.edit().putBoolean(PREF_MIC_REQUESTED, true).apply();
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_RECORD_AUDIO);
    }

    private void updateMicrophoneButton() {
        boolean granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        boolean hasRequested = preferences.getBoolean(PREF_MIC_REQUESTED, false);
        if (granted) {
            if (hasRequested) {
                preferences.edit().putBoolean(PREF_MIC_REQUESTED,
                        DictationState.nextMicPermissionRequested(true, true)).apply();
            }
            microphone.setVisibility(View.GONE);
            return;
        }
        microphone.setVisibility(View.VISIBLE);
        boolean showRationale = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO);
        boolean openSettings = DictationState.shouldOpenAppSettingsForMicPermission(false, hasRequested, showRationale);
        microphone.setText(openSettings ? "去设置开启麦克风" : "允许使用麦克风");
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_RECORD_AUDIO) return;
        boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        preferences.edit().putBoolean(PREF_MIC_REQUESTED,
                DictationState.nextMicPermissionRequested(granted, true)).apply();
        updateMicrophoneButton();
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
        microphone = ui.button("允许使用麦克风", ui.palette.gold, 14, v -> requestMicrophonePermission());
        ui.icon(microphone, R.drawable.ic_mic, ui.palette.onGold);
        microphone.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        line.addView(microphone, -2, ui.dp(ImeLayout.MIN_TOUCH_TARGET_DP));
        panel.addView(line);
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
        panel.addView(ui.heading("数据同步"), -1, ui.dp(36));
        Switch share = syncOption(panel, "同步拼音选词", events.settings().enabled(),
                "新确认的拼音、候选、应用包名、设备标识、时间和引擎版本会同步到自建服务。关闭后暂停补传。");
        Switch english = syncOption(panel, "同步英文选词", events.settings().english(),
                "只同步点选的英文补全和纠错，包括原拼写、选词、应用包名、设备标识、时间和引擎版本。空格和原文直出不记录。关闭后暂停补传。");
        Switch dream = syncOption(panel, "拉取梦游习惯", events.settings().dream(),
                "打开键盘或设置时，按本机设备标识从自建服务拉取 AI 总结的中英文常用词。关闭并保存后移除本机梦游词。选词上传由上方开关单独控制。");
        Switch voice = syncOption(panel, "同步听写和纠错", events.settings().voice(),
                "听写在本机识别。确认上屏后保存识别原文、改稿、时间、模型版本、应用和设备标识。开启后将新记录同步到自建服务，录音只在内存中处理。");

        var divider = new View(this);
        divider.setBackgroundColor(ui.palette.line);
        panel.addView(divider, -1, ui.dp(1));
        EditText address = field("https://", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        addField(panel, "服务地址", address);
        address.setText(events.settings().address());
        EditText token = field("本机回环可留空", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        addField(panel, "访问令牌", token);
        token.setText(events.settings().token());
        address.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(android.text.Editable value) {
                if (!value.toString().equals(events.settings().address())) token.getText().clear();
            }
        });
        token.setSaveEnabled(false);
        token.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_ACTION_DONE);
        var save = ui.button("保存设置", ui.palette.gold, 16, v -> {
            try {
                events.configure(address.getText().toString(), token.getText().toString(),
                        share.isChecked(), voice.isChecked(), english.isChecked(), dream.isChecked());
                address.setError(null);
                address.setText(events.settings().address());
                getSystemService(InputMethodManager.class).hideSoftInputFromWindow(v.getWindowToken(), 0);
                Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
            } catch (IllegalArgumentException error) {
                address.setError("请填写 HTTPS 服务地址，本机可用 http://127.0.0.1:4393");
                address.requestFocus();
            }
        });
        var params = new LinearLayout.LayoutParams(-1, ui.dp(50));
        params.topMargin = ui.dp(20);
        panel.addView(save, params);
        return panel;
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
        updateMicrophoneButton();
        events.retry();
        events.refreshHabits();
    }

    @Override protected void onPause() {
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
