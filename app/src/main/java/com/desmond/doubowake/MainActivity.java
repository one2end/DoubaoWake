package com.desmond.doubowake;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    private static final int REQ_RUNTIME = 3001;
    private static final String[] NAMES = {
            "麦克风权限", "通知权限", "通知使用权（未连接时请在设置中重新开关）",
            "无障碍服务（未连接时请在设置中重新开关）", "显示在其他应用的上层"
    };
    private static final String[] KEYS = {"mic", "notifications", "nls", "a11y", "overlay"};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<PermRow> permissionRows = new ArrayList<>();
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refreshStatus();
            refreshPermissions();
            refreshLogs(false);
            if (resumed) ui.postDelayed(this, 500L);
        }
    };
    private volatile WakeWordTokenizer tokenizer;
    private final AtomicBoolean tokenizerLoading = new AtomicBoolean(false);
    private boolean resumed;
    private long lastLogRevision = -1;
    private int tick;

    private EditText etWakeWord;
    private EditText etVoicePhrase;
    private TextView tvStatus;
    private TextView tvStatusDetail;
    private TextView tvPower;
    private TextView tvWakeCount;
    private TextView tvPermissionSummary;
    private TextView tvPhraseHelp;
    private TextView tvVoicePhraseHelp;
    private TextView tvThreshold;
    private TextView tvLog;
    private TextView btnToggle;
    private TextView btnTestCall;
    private TextView btnTestVoice;
    private TextView btnSavePhrase;
    private TextView btnCopyLog;
    private TextView btnRefreshLog;
    private TextView btnClearLog;
    private SeekBar seekThreshold;
    private Switch switchChargingOnly;
    private Switch switchByeHangup;
    private LinearLayout permissionList;
    private ScrollView logScroll;
    private View dotStatus;

    private static final class PermRow {
        final String key;
        final String name;
        final boolean required;
        final TextView statusView;

        PermRow(String key, String name, boolean required, TextView statusView) {
            this.key = key;
            this.name = name;
            this.required = required;
            this.statusView = statusView;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        L.init(this);
        WakeStore.ensureDefaults(this);
        setContentView(R.layout.activity_main);
        ScrollView rootScroll = findViewById(R.id.scroll);
        rootScroll.setFocusableInTouchMode(true);
        rootScroll.requestFocus();
        bindViews();
        buildPermissionRows();
        setupWakeWord();
        setupThreshold();
        setupChargingOnly();
        setupByeHangup();
        setupButtons();
        loadTokenizerAsync();
        refreshStatus();
        refreshPermissions();
        refreshLogs(true);
    }

    private void bindViews() {
        etWakeWord = findViewById(R.id.etWakeWord);
        etVoicePhrase = findViewById(R.id.etVoicePhrase);
        tvStatus = findViewById(R.id.tvStatus);
        tvStatusDetail = findViewById(R.id.tvStatusDetail);
        tvPower = findViewById(R.id.tvPower);
        tvWakeCount = findViewById(R.id.tvWakeCount);
        tvPermissionSummary = findViewById(R.id.tvPermissionSummary);
        tvPhraseHelp = findViewById(R.id.tvPhraseHelp);
        tvVoicePhraseHelp = findViewById(R.id.tvVoicePhraseHelp);
        tvThreshold = findViewById(R.id.tvThreshold);
        tvLog = findViewById(R.id.tvLog);
        btnToggle = findViewById(R.id.btnToggle);
        btnTestCall = findViewById(R.id.btnTestCall);
        btnTestVoice = findViewById(R.id.btnTestVoice);
        btnSavePhrase = findViewById(R.id.btnSavePhrase);
        btnCopyLog = findViewById(R.id.btnCopyLog);
        btnRefreshLog = findViewById(R.id.btnRefreshLog);
        btnClearLog = findViewById(R.id.btnClearLog);
        seekThreshold = findViewById(R.id.seekThreshold);
        switchChargingOnly = findViewById(R.id.switchChargingOnly);
        switchByeHangup = findViewById(R.id.switchByeHangup);
        permissionList = findViewById(R.id.permissionList);
        logScroll = findViewById(R.id.logScroll);
        dotStatus = findViewById(R.id.dotStatus);
    }

    // ---------------- permissions UI ----------------

    private void buildPermissionRows() {
        addPermissionRow("mic", "麦克风权限", "只在本地做离线关键词识别", true);
        addPermissionRow("notifications", "通知权限", "显示常驻状态与停止按钮", true);
        addPermissionRow("nls", "通知使用权", "只读取豆包的实时通话通知状态", true);
        addPermissionRow("a11y", "无障碍服务", "连续问答用通话；一问一答自动使用豆包语音输入", true);
        addPermissionRow("overlay", "显示在其他应用的上层", "熄屏后拉起豆包 / 开机恢复", true);
        addPermissionRow("miui_extra", "小米：后台弹出 / 锁屏显示", "需要分别设为“始终允许”，见使用说明", false);
        addPermissionRow("fsi", "全屏通知（推荐）", "让熄屏唤起更可靠", false);
        addPermissionRow("battery", "自启动与省电（小米建议）", "允许自启动，省电策略设为“无限制”", false);
    }

    private void addPermissionRow(String key, String title, String subtitle, boolean required) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        row.setClickable(true);
        row.setFocusable(true);
        TypedValue tv = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) {
            row.setBackgroundResource(tv.resourceId);
        }

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextColor(getColor(R.color.text_primary));
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        titleView.setTypeface(android.graphics.Typeface.create("sans-serif-medium",
                android.graphics.Typeface.NORMAL));
        TextView subtitleView = new TextView(this);
        subtitleView.setText(subtitle);
        subtitleView.setTextColor(getColor(R.color.text_secondary));
        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        subtitleView.setPadding(0, dp(2), 0, 0);
        left.addView(titleView);
        left.addView(subtitleView);
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(left, leftLp);

        TextView status = new TextView(this);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        status.setGravity(Gravity.END);
        status.setPadding(dp(8), 0, 0, 0);
        row.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.setOnClickListener(v -> openPermissionSetting(key));
        permissionList.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (!"battery".equals(key)) {
            View divider = new View(this);
            divider.setBackgroundColor(getColor(R.color.divider));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
            permissionList.addView(divider, dlp);
        }
        permissionRows.add(new PermRow(key, title, required, status));
    }

    private boolean permissionReady(String key) {
        switch (key) {
            case "mic": return PermissionState.hasMic(this);
            case "notifications": return PermissionState.hasNotificationPermission(this);
            case "nls": return notificationAccessReady();
            case "a11y": return accessibilityReady();
            case "overlay": return PermissionState.hasOverlay(this);
            case "fsi": return PermissionState.canUseFullScreenIntent(this);
            case "battery": return PermissionState.isIgnoringBatteryOptimizations(this);
            default: return false;
        }
    }

    private void refreshPermissions() {
        int missingRequired = 0;
        for (PermRow row : permissionRows) {
            if ("miui_extra".equals(row.key)) {
                row.statusView.setText("按需设置 ›");
                row.statusView.setTextColor(getColor(R.color.text_secondary));
                continue;
            }
            boolean ready = permissionReady(row.key);
            if (!ready && row.required) missingRequired++;
            boolean grantedNotConnected = ("nls".equals(row.key)
                    && PermissionState.hasNotificationAccess(this))
                    || ("a11y".equals(row.key) && PermissionState.hasAccessibility(this));
            if (grantedNotConnected && !ready) {
                row.statusView.setText("请重新开关 ›");
                row.statusView.setTextColor(getColor(R.color.dot_warn));
            } else if ("battery".equals(row.key)) {
                row.statusView.setText(ready ? "省电已放行 ›" : "建议设置 ›");
                row.statusView.setTextColor(ready
                        ? getColor(R.color.accent) : getColor(R.color.text_secondary));
            } else if (ready) {
                row.statusView.setText("已开启");
                row.statusView.setTextColor(getColor(R.color.accent));
            } else if (row.required) {
                row.statusView.setText("去开启 ›");
                row.statusView.setTextColor(getColor(R.color.dot_warn));
            } else {
                row.statusView.setText("建议开启 ›");
                row.statusView.setTextColor(getColor(R.color.text_secondary));
            }
        }
        if (missingRequired == 0) {
            tvPermissionSummary.setText("核心权限已就绪");
            tvPermissionSummary.setTextColor(getColor(R.color.accent));
        } else {
            tvPermissionSummary.setText("还差 " + missingRequired + " 项");
            tvPermissionSummary.setTextColor(getColor(R.color.dot_warn));
        }
    }

    private List<String> missingRequired() {
        List<String> missing = new ArrayList<>();
        if (!PermissionState.hasMic(this)) missing.add(NAMES[0]);
        if (!PermissionState.hasNotificationPermission(this)) missing.add(NAMES[1]);
        if (!notificationAccessReady()) missing.add(NAMES[2]);
        if (!accessibilityReady()) missing.add(NAMES[3]);
        if (!PermissionState.hasOverlay(this)) missing.add(NAMES[4]);
        return missing;
    }

    private String missingKey() {
        if (!PermissionState.hasMic(this)) return "mic";
        if (!PermissionState.hasNotificationPermission(this)) return "notifications";
        if (!notificationAccessReady()) return "nls";
        if (!accessibilityReady()) return "a11y";
        if (!PermissionState.hasOverlay(this)) return "overlay";
        return null;
    }

    private boolean notificationAccessReady() {
        return PermissionState.hasNotificationAccess(this)
                && DoubaoNotificationListener.isConnected();
    }

    private boolean accessibilityReady() {
        return PermissionState.hasAccessibility(this)
                && DoubaoAccessibilityService.isConnected();
    }

    private void openPermissionSetting(String key) {
        switch (key) {
            case "mic": {
                if (PermissionState.hasMic(this)) {
                    Toast.makeText(this, "麦克风权限已开启", Toast.LENGTH_SHORT).show();
                } else {
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RUNTIME);
                }
                return;
            }
            case "notifications": {
                if (Build.VERSION.SDK_INT < 33 || PermissionState.hasNotificationPermission(this)) {
                    Toast.makeText(this, "通知权限已满足", Toast.LENGTH_SHORT).show();
                } else {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_RUNTIME);
                }
                return;
            }
            case "nls":
                openSettings(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                        "无法打开通知使用权设置，请到系统设置中手动开启");
                return;
            case "a11y":
                openSettings(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                        "无法打开无障碍设置，请到系统设置中手动开启");
                return;
            case "overlay":
                openSettings(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName())),
                        "无法打开悬浮窗设置，请在应用权限中手动开启");
                return;
            case "miui_extra":
                if (!openMiuiPermissionEditor()) {
                    openSettings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:" + getPackageName())),
                            "请进入应用信息 → 权限管理 → 其他权限");
                }
                Toast.makeText(this, "请把“后台弹出界面”和“锁屏显示”设为始终允许",
                        Toast.LENGTH_LONG).show();
                return;
            case "fsi":
                if (Build.VERSION.SDK_INT < 34) {
                    Toast.makeText(this, "当前系统无需单独开启全屏通知", Toast.LENGTH_SHORT).show();
                } else {
                    openSettings(new Intent("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT")
                                    .setData(Uri.parse("package:" + getPackageName())),
                            "请到应用信息中允许“全屏通知”");
                }
                return;
            case "battery":
                if (!PermissionState.isIgnoringBatteryOptimizations(this)) {
                    openSettings(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                            "请到电池设置中将本应用设为“无限制”");
                } else {
                    openMiuiAutostartOrAppInfo();
                }
                return;
            default:
                Toast.makeText(this, "未知设置项", Toast.LENGTH_SHORT).show();
        }
    }

    private void openMiuiAutostartOrAppInfo() {
        try {
            Intent i = new Intent().setComponent(new ComponentName("com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"));
            startActivity(i);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Throwable error) {
                Toast.makeText(this, "请到系统设置中允许自启动", Toast.LENGTH_LONG).show();
            }
        }
    }

    private boolean openMiuiPermissionEditor() {
        try {
            Intent i = new Intent("miui.intent.action.APP_PERM_EDITOR");
            i.setClassName("com.miui.securitycenter",
                    "com.miui.permcenter.permissions.PermissionsEditorActivity");
            i.putExtra("extra_pkgname", getPackageName());
            i.putExtra("package_name", getPackageName());
            startActivity(i);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void openSettings(Intent intent, String fallbackMessage) {
        try {
            startActivity(intent);
        } catch (Throwable t) {
            L.e("OPEN_SETTINGS_FAIL action=" + intent.getAction(), t);
            Toast.makeText(this, fallbackMessage, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_RUNTIME) return;
        refreshPermissions();
        if (missingRequired().isEmpty()) {
            Toast.makeText(this, "运行时权限已就绪，请点击“开始监听”", Toast.LENGTH_SHORT).show();
        } else if (!PermissionState.hasMic(this) || !PermissionState.hasNotificationPermission(this)) {
            Toast.makeText(this, "权限未全部授予，可点对应条目再次申请或到应用信息中开启",
                    Toast.LENGTH_LONG).show();
        }
        refreshStatus();
    }

    // ---------------- status / engine UI ----------------

    private void setupButtons() {
        btnToggle.setOnClickListener(v -> onToggleClicked());
        btnTestCall.setOnClickListener(v -> triggerTest(false));
        btnTestVoice.setOnClickListener(v -> triggerTest(true));
        btnCopyLog.setOnClickListener(v -> {
            String text = L.tail(400);
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("DoubaoWake 诊断日志", text));
                Toast.makeText(this, "诊断日志已复制", Toast.LENGTH_SHORT).show();
            }
        });
        btnRefreshLog.setOnClickListener(v -> refreshLogs(true));
        btnClearLog.setOnClickListener(v -> {
            L.clear();
            lastLogRevision = -1;
            refreshLogs(true);
            Toast.makeText(this, "本地诊断日志已清空", Toast.LENGTH_SHORT).show();
        });
    }

    private void triggerTest(boolean voiceInput) {
        WakeController c = WakeService.controller();
        if (!WakeService.isForegroundNow() || c == null) {
            Toast.makeText(this, "请先开始监听", Toast.LENGTH_SHORT).show();
        } else if (c.state() != WakeController.State.LISTENING || !AudioProbe.isRunning()) {
            Toast.makeText(this, "当前不在监听状态，暂时无法测试", Toast.LENGTH_SHORT).show();
        } else {
            c.triggerTestWake(voiceInput);
            Toast.makeText(this, voiceInput
                            ? "已触发一问一答测试（不会检测唤醒词）"
                            : "已触发连续问答测试（不会检测唤醒词）",
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void onToggleClicked() {
        if (WakeService.isForegroundNow()) {
            L.i("UI_REQUEST_STOP");
            WakeStore.setListeningEnabled(this, false);
            stopService(new Intent(this, WakeService.class));
            ui.postDelayed(this::refreshStatus, 350L);
            return;
        }
        if (!PermissionState.hasMic(this) || !PermissionState.hasNotificationPermission(this)) {
            List<String> req = new ArrayList<>();
            if (!PermissionState.hasMic(this)) req.add(Manifest.permission.RECORD_AUDIO);
            if (!PermissionState.hasNotificationPermission(this)) {
                req.add("android.permission.POST_NOTIFICATIONS");
            }
            L.i("UI_REQUEST_RUNTIME_PERMISSIONS");
            requestPermissions(req.toArray(new String[0]), REQ_RUNTIME);
            return;
        }
        String missingKey = missingKey();
        if (missingKey != null) {
            List<String> missing = missingRequired();
            Toast.makeText(this, "请先完成：" + String.join("、", missing), Toast.LENGTH_LONG).show();
            openPermissionSetting(missingKey);
            return;
        }
        L.i("UI_REQUEST_START");
        if (isMiui()) {
            Toast.makeText(this, "温馨提示：小米手机请确认已允许“后台弹出界面”和“锁屏显示”",
                    Toast.LENGTH_LONG).show();
        }
        if (!WakeService.requestStart(this)) {
            Toast.makeText(this, "无法启动监听服务，请查看诊断日志", Toast.LENGTH_LONG).show();
            return;
        }
        if (!PermissionState.canUseFullScreenIntent(this)) {
            Toast.makeText(this, "提示：全屏通知未开启，熄屏唤起可能较慢；可点“全屏通知”项开启",
                    Toast.LENGTH_LONG).show();
        }
        ui.postDelayed(this::refreshStatus, 350L);
    }

    private void refreshStatus() {
        boolean running = WakeService.isForegroundNow();
        WakeController c = WakeService.controller();
        WakeController.State s = c == null ? null : c.state();
        tvWakeCount.setText("累计唤醒 " + WakeStore.wakeCount(this) + " 次");
        tvPower.setText("电池 " + PowerState.describe(this)
                + (WakeStore.chargingOnly(this) ? " · 仅充电监听" : ""));

        String status;
        String detail;
        int dot;
        boolean listening = false;
        if (!running) {
            status = "已停止";
            detail = "点击“开始监听”后，手机会在后台离线等待唤醒词。";
            dot = R.drawable.bg_dot_idle;
            btnToggle.setText("开始监听");
        } else if (s == null || s == WakeController.State.STARTING
                || s == WakeController.State.LOADING) {
            status = "正在加载模型…";
            detail = "首次加载本地离线识别模型，通常只需要几秒。";
            dot = R.drawable.bg_dot_busy;
            btnToggle.setText("停止监听");
        } else {
            btnToggle.setText("停止监听");
            switch (s) {
                case LISTENING:
                    status = "正在监听";
                    detail = "说“" + WakeStore.callPhrase(this) + "”进入连续问答，或说“"
                            + WakeStore.voicePhrase(this) + "”进入一问一答。后台离线识别，不保存环境录音。";
                    dot = R.drawable.bg_dot_listening;
                    listening = true;
                    break;
                case MIC_RELEASING:
                    status = "已唤醒";
                    detail = "正在安全释放麦克风并准备打开官方豆包…";
                    dot = R.drawable.bg_dot_busy;
                    break;
                case LAUNCHING:
                    if (c != null && c.launchMode() == WakeStore.MODE_ONESHOT) {
                        status = "正在语音输入…";
                        detail = "一问一答：正在打开豆包语音输入；听到提示音后请说出问题，约 6 秒后自动发送。";
                    } else {
                        status = "正在唤起豆包…";
                        detail = "正在通过官方豆包 App 进入实时语音通话，请稍候。";
                    }
                    dot = R.drawable.bg_dot_busy;
                    break;
                case IN_CALL:
                    status = "通话中";
                    if (!WakeStore.byeHangupEnabled(this)) {
                        detail = "豆包通话中。本应用已释放麦克风；挂断后自动恢复监听。";
                    } else {
                        detail = "连续问答：本应用已释放麦克风；说“豆包退出”或“豆包，再见”"
                                + "结束通话，挂断后自动恢复监听。";
                    }
                    dot = R.drawable.bg_dot_busy;
                    break;
                case WAITING_RESUME:
                    status = "正在恢复…";
                    detail = "通话结束，正在确认状态并恢复本地关键词识别。";
                    dot = R.drawable.bg_dot_warn;
                    break;
                case REACQUIRING:
                    status = "正在恢复监听…";
                    detail = "正在重新占用麦克风并建立离线识别流。";
                    dot = R.drawable.bg_dot_busy;
                    break;
                case CHARGING_PAUSED:
                    status = "等待充电";
                    detail = "仅充电时监听已开启，当前未接通电源；已释放麦克风以节省电量。";
                    dot = R.drawable.bg_dot_warn;
                    break;
                case EXTERNAL_COMMUNICATION:
                    status = "系统通话中";
                    detail = "检测到系统通话或其它语音通信，已释放麦克风；结束后自动恢复。";
                    dot = R.drawable.bg_dot_warn;
                    break;
                case ERROR:
                    status = "监听异常";
                    detail = "识别或麦克风启动异常，5 秒后自动重试；也可以停止后重新开始。";
                    dot = R.drawable.bg_dot_error;
                    break;
                case MIC_BLOCKED:
                    status = "麦克风被禁用";
                    detail = "系统收回或静音了麦克风。请点上方“麦克风权限”重新开启；恢复后会自动重试。";
                    dot = R.drawable.bg_dot_error;
                    break;
                default:
                    status = "已停止";
                    detail = "点击“开始监听”重新开始。";
                    dot = R.drawable.bg_dot_idle;
                    break;
            }
        }
        tvStatus.setText(status);
        tvStatusDetail.setText(detail);
        dotStatus.setBackgroundResource(dot);
        boolean testEnabled = running && listening && AudioProbe.isRunning();
        btnTestCall.setEnabled(testEnabled);
        btnTestCall.setAlpha(testEnabled ? 1f : 0.45f);
        btnTestVoice.setEnabled(testEnabled);
        btnTestVoice.setAlpha(testEnabled ? 1f : 0.45f);
    }

    private void refreshLogs(boolean force) {
        long rev = L.revision();
        if (!force && rev == lastLogRevision) return;
        lastLogRevision = rev;
        String text = L.tail(260);
        tvLog.setText(text.isEmpty() ? "暂无日志" : text);
        ui.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
    }

    // ---------------- wake word ----------------

    private void setupWakeWord() {
        etWakeWord.setText(WakeStore.callPhrase(this));
        etWakeWord.setSelection(etWakeWord.getText().length());
        etVoicePhrase.setText(WakeStore.voicePhrase(this));
        etVoicePhrase.setSelection(etVoicePhrase.getText().length());
        updatePhraseHelp();
        TextWatcher watcher = new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                updatePhraseHelp();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        };
        etWakeWord.addTextChangedListener(watcher);
        etVoicePhrase.addTextChangedListener(watcher);
        btnSavePhrase.setOnClickListener(v -> saveWakeWord());
    }

    private void loadTokenizerAsync() {
        if (tokenizer != null && tokenizer.isLoaded()) return;
        if (!tokenizerLoading.compareAndSet(false, true)) return;
        if (tokenizer == null) tokenizer = new WakeWordTokenizer();
        final WakeWordTokenizer t = tokenizer;
        Thread thread = new Thread(() -> {
            try {
                t.load(getAssets());
                ui.post(() -> {
                    tokenizerLoading.set(false);
                    updatePhraseHelp();
                });
            } catch (Throwable error) {
                tokenizerLoading.set(false);
                L.e("TOKENIZER_LOAD_FAIL", error);
                ui.post(() -> Toast.makeText(MainActivity.this,
                        "唤醒词词典加载失败，请查看诊断日志", Toast.LENGTH_LONG).show());
            }
        }, "tokenizer-load");
        thread.setDaemon(true);
        thread.start();
    }

    private void updatePhraseHelp() {
        updateOnePhraseHelp(etWakeWord, tvPhraseHelp);
        updateOnePhraseHelp(etVoicePhrase, tvVoicePhraseHelp);
    }

    private void updateOnePhraseHelp(EditText field, TextView help) {
        WakeWordTokenizer t = tokenizer;
        if (t == null || !t.isLoaded()) {
            help.setText("正在加载本地拼音词典…");
            return;
        }
        WakeWordTokenizer.Result r = t.convert(field.getText().toString());
        if (r == null) return;
        if (!r.ok) {
            help.setText(tokenizerError(r));
        } else {
            help.setText(r.readable + " · " + r.syllableCount + " 个音节"
                    + (r.err == WakeWordTokenizer.Err.TOO_SHORT ? " · 偏短，可能更易误唤醒" : ""));
        }
    }

    private void saveWakeWord() {
        WakeWordTokenizer t = tokenizer;
        if (t == null || !t.isLoaded()) {
            Toast.makeText(this, "词典仍在加载，请稍候再试", Toast.LENGTH_SHORT).show();
            loadTokenizerAsync();
            return;
        }
        String callPhrase = etWakeWord.getText().toString().trim().replaceAll("\\s+", " ");
        String voicePhrase = etVoicePhrase.getText().toString().trim().replaceAll("\\s+", " ");
        WakeWordTokenizer.Result callResult = t.convert(callPhrase);
        if (callResult == null || !callResult.ok) {
            Toast.makeText(this, "连续问答唤醒词：" + tokenizerError(callResult), Toast.LENGTH_LONG).show();
            return;
        }
        WakeWordTokenizer.Result voiceResult = t.convert(voicePhrase);
        if (voiceResult == null || !voiceResult.ok) {
            Toast.makeText(this, "一问一答唤醒词：" + tokenizerError(voiceResult), Toast.LENGTH_LONG).show();
            return;
        }
        if (callPhrase.equalsIgnoreCase(voicePhrase)) {
            Toast.makeText(this, "两个唤醒词不能相同", Toast.LENGTH_LONG).show();
            return;
        }
        hideKeyboard();
        String callLine = labeledLine(callResult.keywordLine, WakeStore.LABEL_CALL);
        String voiceLine = labeledLine(voiceResult.keywordLine, WakeStore.LABEL_VOICE_INPUT);
        WakeStore.savePhrases(this, callPhrase, callLine, voicePhrase, voiceLine);
        etWakeWord.setText(callPhrase);
        etWakeWord.setSelection(callPhrase.length());
        etVoicePhrase.setText(voicePhrase);
        etVoicePhrase.setSelection(voicePhrase.length());
        updatePhraseHelp();
        WakeService.applySettings();
        if (callResult.err == WakeWordTokenizer.Err.TOO_SHORT
                || voiceResult.err == WakeWordTokenizer.Err.TOO_SHORT) {
            Toast.makeText(this, "已保存；有唤醒词少于 3 个音节，可能更容易误唤醒",
                    Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, "两个唤醒词已保存" + (WakeService.isForegroundNow() ? "并生效" : ""),
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** Replace the display phrase suffix with an action label the KWS engine returns. */
    private static String labeledLine(String tokenizerLine, String label) {
        int at = tokenizerLine.lastIndexOf(" @");
        if (at < 0) return tokenizerLine + " @" + label;
        return tokenizerLine.substring(0, at) + " @" + label;
    }

    private String tokenizerError(WakeWordTokenizer.Result r) {
        if (r == null) return "词典尚未加载完成";
        switch (r.err) {
            case DICT_NOT_LOADED: return "词典尚未加载完成";
            case EMPTY: return "请输入唤醒词";
            case UNSUPPORTED_HAN: return "暂不支持这个汉字：" + r.errArg;
            case UNKNOWN_ENGLISH: return "词典中没有这个英文词：" + r.errArg;
            case UNSUPPORTED_CHAR: return "不支持这个字符：" + r.errArg;
            case UNPARSEABLE: return "无法生成有效的拼音序列";
            case UNSUPPORTED_PHONE: return "模型不支持这个发音：" + r.errArg;
            case TOO_LONG: return "唤醒词太长，请控制在 24 个字符以内";
            case TOO_SHORT: return "音节偏少";
            case NONE: return "";
            default: return "唤醒词无效";
        }
    }

    private void hideKeyboard() {
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        View focus = getCurrentFocus();
        if (imm != null && focus != null) imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
    }

    // ---------------- threshold / charging ----------------

    private void setupThreshold() {
        int progress = Math.round((WakeStore.threshold(this) - WakeStore.MIN_THRESHOLD) * 100f);
        seekThreshold.setProgress(Math.max(0, Math.min(50, progress)));
        updateThresholdLabel(progress);
        seekThreshold.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int value, boolean fromUser) {
                updateThresholdLabel(value);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                float threshold = WakeStore.MIN_THRESHOLD + seekBar.getProgress() / 100f;
                WakeStore.saveThreshold(MainActivity.this, threshold);
                WakeService.applySettings();
                refreshStatus();
            }
        });
    }

    private void updateThresholdLabel(int progress) {
        float threshold = WakeStore.MIN_THRESHOLD + progress / 100f;
        tvThreshold.setText(String.format(Locale.US, "阈值 %.2f", threshold));
    }

    private void setupChargingOnly() {
        switchChargingOnly.setChecked(WakeStore.chargingOnly(this));
        switchChargingOnly.setOnCheckedChangeListener((buttonView, isChecked) -> {
            WakeStore.setChargingOnly(MainActivity.this, isChecked);
            WakeService.applySettings();
            refreshStatus();
            Toast.makeText(this, isChecked ? "已开启：仅充电时监听" : "已关闭：充电时也持续监听",
                    Toast.LENGTH_SHORT).show();
        });
    }

    private void setupByeHangup() {
        switchByeHangup.setChecked(WakeStore.byeHangupEnabled(this));
        switchByeHangup.setOnCheckedChangeListener((buttonView, isChecked) -> {
            WakeStore.setByeHangupEnabled(MainActivity.this, isChecked);
            refreshStatus();
            Toast.makeText(this, isChecked
                            ? "已开启：连续问答通话显示字幕并支持语音退出"
                            : "已关闭：连续问答通话不会打开或读取字幕来自动挂断",
                    Toast.LENGTH_LONG).show();
        });
    }

    // ---------------- lifecycle ----------------

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        ui.removeCallbacks(ticker);
        ui.post(ticker);
        updatePhraseHelp();
        refreshPermissions();
        refreshLogs(true);
    }

    @Override
    protected void onPause() {
        resumed = false;
        ui.removeCallbacks(ticker);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private static boolean isMiui() {
        String brand = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase(Locale.US);
        String brand2 = Build.BRAND == null ? "" : Build.BRAND.toLowerCase(Locale.US);
        return brand.contains("xiaomi") || brand.contains("redmi")
                || brand2.contains("xiaomi") || brand2.contains("redmi");
    }
}
