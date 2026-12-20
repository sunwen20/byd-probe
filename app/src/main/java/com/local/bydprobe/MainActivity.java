package com.local.bydprobe;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.media.audiofx.Visualizer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView logView, infoView, permView, clsView, instView, mediaView, shView, voiceView, vizStatus;
    private TextView adbView, accView, dumpView;
    private EditText adbHost, adbPort, customCmd;
    private CheckBox autoClickChk, customConfirmChk;
    private AdbBridge adbBridge;
    private VisualizerView viz;
    private Visualizer visualizer;
    private Tone tone;
    private MediaPlayer player;
    private AudioRecord mic;
    private Thread micThread;
    private volatile boolean micRunning;
    private Uri lastExportUri;
    private String lastExportPath;
    private Uri lastLogUri;
    private String lastLogPath;
    private String vizBase = "";
    private String vizNote = "";
    private static final int REQ_MIC = 1001;
    private static final int REQ_FILE = 1002;

    private final Runnable vizTick = new Runnable() {
        @Override
        public void run() {
            if (vizStatus != null && viz != null) {
                vizStatus.setText(vizBase + "\n" + viz.diag() + (vizNote.isEmpty() ? "" : "\n" + vizNote));
            }
            if (tone != null || player != null) ui.postDelayed(this, 500);
        }
    };

    private interface Job {
        String run() throws Exception;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root);
        setContentView(sv);

        addTitle(root, "BYD 律动 / 仪表 / ADB 可行性探测 0.6");
        addBody(root, "独立测试包，与云谣分离。反射调用均为只读探测或受控单次尝试，不做绕过、注入或系统修改。");

        LinearLayout top = row(root);
        addBtn(top, "一键全跑", v -> runAll());
        addBtn(top, "导出报告", v -> exportAndToast(false));
        addBtn(top, "分享报告", v -> shareReport());

        section(root, "① 设备与身份");
        infoView = addBody(root, "");
        infoView.setText(Probe.info(this));
        addBtn(root, "刷新身份", v -> runAsync("身份", () -> Probe.info(this), infoView));

        section(root, "② 屏幕律动（Visualizer / 自算 PCM）");
        viz = new VisualizerView(this);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, dp(170));
        vlp.topMargin = dp(6);
        vlp.bottomMargin = dp(6);
        root.addView(viz, vlp);
        vizStatus = addBody(root, "未播放。点“播放测试音”后应出现频柱。");
        LinearLayout r1 = row(root);
        addBtn(r1, "扫频音(自算)", v -> startTone());
        addBtn(r1, "内置WAV(MediaPlayer)", v -> startBuiltinWav());
        addBtn(r1, "停止", v -> stopAll());
        LinearLayout r1b = row(root);
        addBtn(r1b, "选本地音频", v -> pickFile());
        addBtn(r1b, "麦克风兜底", v -> toggleMic());
        addBtn(r1b, "清诊断", v -> { viz.resetDiag(); vizNote = ""; vizBase = "诊断已清零"; vizStatus.setText(vizBase); });

        section(root, "③ BYDAUTO 权限（声明 ≠ 授予）");
        permView = addBody(root, "");
        addBtn(root, "重新检测权限", v -> runAsync("权限", () -> Probe.permissions(this), permView));

        section(root, "④ BYD 硬件类是否存在");
        clsView = addBody(root, "");
        addBtn(root, "检测硬件类", v -> runAsync("类", Probe::classes, clsView));

        section(root, "⑤ 仪表媒体上报（App 身份反射）");
        instView = addBody(root, "");
        mediaView = addBody(root, "");
        addBtn(root, "枚举仪表方法", v -> runAsync("仪表方法", () -> Probe.instrumentMethods(this), instView));
        LinearLayout r2 = row(root);
        EditText etState = edit(r2, "state=3");
        EditText etProg = edit(r2, "progress=50");
        EditText etSrc = edit(r2, "source=1");
        addBtn(root, "sendMusicState", v -> runAsync("sendMusicState",
                () -> Probe.invokeInt(this, "sendMusicState", parse(etState, 3)), instView));
        addBtn(root, "sendMusicPlaybackProgress", v -> runAsync("sendMusicPlaybackProgress",
                () -> Probe.invokeInt(this, "sendMusicPlaybackProgress", parse(etProg, 50)), instView));
        addBtn(root, "sendMusicSource", v -> runAsync("sendMusicSource",
                () -> Probe.invokeInt(this, "sendMusicSource", parse(etSrc, 1)), instView));
        addBtn(root, "setMediaState / setMediaInfo", v -> runAsync("媒体通道", () -> Probe.tryMedia(this), mediaView));

        section(root, "⑥ ADB / Shell 能力");
        shView = addBody(root, "");
        addBtn(root, "检测 shell/root/Shizuku", v -> runAsync("shell", Probe::shellInfo, shView));
        addBody(root, "电脑端命令（复制后在 adb shell 执行，再回 App 点“重新检测”）：");
        addBody(root, Probe.adbCommands());
        addBtn(root, "复制 ADB 命令", v -> copy(Probe.adbCommands()));

        section(root, "⑦ 语音 / 媒体会话");
        voiceView = addBody(root, "");
        addBtn(root, "检测语音服务与媒体会话", v -> runAsync("语音", () -> Probe.voice(this), voiceView));

        buildAdbSection(root);
        buildAccSection(root);

        section(root, "运行日志");
        logView = new TextView(this);
        logView.setTextSize(11);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setBackgroundColor(0xFF0B0E11);
        logView.setTextColor(0xFFB8D4E3);
        logView.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-1, dp(220));
        llp.topMargin = dp(6);
        root.addView(logView, llp);
        LinearLayout lr = row(root);
        addBtn(lr, "复制日志", v -> copy(logView.getText().toString()));
        addBtn(lr, "导出日志", v -> exportLog(false));
        addBtn(lr, "分享日志", v -> shareLog());
        LinearLayout lr2 = row(root);
        addBtn(lr2, "清空日志", v -> logView.setText(""));
    }

    private void runAll() {
        appendLog("===== 一键全跑 =====");
        new Thread(() -> {
            step("身份", () -> Probe.info(this), infoView);
            step("权限", () -> Probe.permissions(this), permView);
            step("类", Probe::classes, clsView);
            step("仪表方法", () -> Probe.instrumentMethods(this), instView);
            step("媒体通道", () -> Probe.tryMedia(this), mediaView);
            step("shell", Probe::shellInfo, shView);
            step("语音", () -> Probe.voice(this), voiceView);
            step("ADB桥", this::adbStatus, adbView);
            step("无障碍", this::accStatus, accView);
            exportAndToast(true);
        }).start();
    }

    private void step(String tag, Job job, TextView target) {
        String r;
        try {
            r = job.run();
        } catch (Throwable t) {
            r = tag + " 失败: " + t;
        }
        final String rr = r;
        ui.post(() -> {
            target.setText(rr);
            appendLog("[" + tag + "]\n" + rr);
        });
    }

    private void runAsync(String tag, Job job, TextView target) {
        new Thread(() -> {
            try {
                String r = job.run();
                ui.post(() -> {
                    target.setText(r);
                    appendLog("[" + tag + "]\n" + r);
                });
            } catch (Throwable t) {
                String e = tag + " 失败: " + t;
                ui.post(() -> {
                    target.setText(e);
                    appendLog(e);
                });
            }
        }).start();
    }

    private void appendLog(String s) {
        if (logView == null) return;
        String all = logView.getText().toString() + "\n" + s;
        if (all.length() > 40000) all = all.substring(all.length() - 40000);
        logView.setText(all);
    }

    private String buildReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("BYD 律动 / 仪表 / ADB 测试报告\n");
        sb.append("时间: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
        sb.append("型号: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append("  Android ").append(Build.VERSION.RELEASE).append("\n\n");
        sb.append("【①身份】\n").append(txt(infoView)).append('\n');
        sb.append("【②屏幕律动】\n").append(txt(vizStatus)).append('\n');
        if (viz != null) sb.append("诊断: ").append(viz.diag()).append('\n');
        sb.append("【③BYDAUTO 权限】\n").append(txt(permView)).append('\n');
        sb.append("【④硬件类】\n").append(txt(clsView)).append('\n');
        sb.append("【⑤仪表方法】\n").append(txt(instView)).append('\n');
        sb.append("【⑤媒体通道】\n").append(txt(mediaView)).append('\n');
        sb.append("【⑥shell】\n").append(txt(shView)).append('\n');
        sb.append("【⑦语音会话】\n").append(txt(voiceView)).append('\n');
        sb.append("【⑧ADB桥】\n").append(txt(adbView)).append('\n');
        sb.append("【⑨无障碍】\n").append(txt(accView)).append('\n');
        sb.append("【无障碍节点dump】\n").append(dumpView == null ? "(空)" : dumpView.getText()).append('\n');
        sb.append("【运行日志】\n").append(txt(logView)).append('\n');
        return sb.toString();
    }

    private String txt(TextView v) {
        return v == null || v.getText() == null ? "(空)" : v.getText().toString();
    }

    private void exportAndToast(boolean quiet) {
        String content = buildReport();
        String name = "bydprobe-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt";
        lastExportUri = null;
        lastExportPath = null;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
                cv.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                cv.put(MediaStore.Downloads.RELATIVE_PATH, "Download/BYDProbe");
                Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (u != null) {
                    OutputStream os = getContentResolver().openOutputStream(u);
                    os.write(content.getBytes("UTF-8"));
                    os.close();
                    lastExportUri = u;
                    lastExportPath = "下载/BYDProbe/" + name;
                }
            } catch (Throwable ignored) {
            }
        }
        if (lastExportUri == null) {
            try {
                File dir = getExternalFilesDir(null);
                File f = new File(dir, name);
                FileOutputStream fo = new FileOutputStream(f);
                fo.write(content.getBytes("UTF-8"));
                fo.close();
                lastExportPath = f.getAbsolutePath();
            } catch (Throwable t) {
                lastExportPath = "写入失败: " + t;
            }
        }
        final String p = String.valueOf(lastExportPath);
        ui.post(() -> {
            appendLog("报告已保存: " + p);
            Toast.makeText(this, (quiet ? "全跑完成，报告已保存\n" : "已保存到 ") + p, Toast.LENGTH_LONG).show();
        });
    }

    private void shareReport() {
        if (lastExportUri == null) {
            exportAndToast(false);
        }
        if (lastExportUri == null) {
            Toast.makeText(this, "暂不支持直接分享，请用“导出报告”后从下载目录取文件", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_STREAM, lastExportUri);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, "分享测试报告"));
    }

    // ---------- 检测日志导出 / 分享 ----------

    private String buildLogText() {
        StringBuilder sb = new StringBuilder();
        sb.append("BYD律动测试 检测日志\n");
        sb.append("版本: 0.6-test (versionCode 6)\n");
        sb.append("时间: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
        sb.append("型号: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append("  Android ").append(Build.VERSION.RELEASE)
                .append(" SDK ").append(Build.VERSION.SDK_INT).append('\n');
        sb.append("================================\n");
        sb.append("【运行日志】\n").append(txt(logView)).append('\n');
        sb.append("================================\n");
        sb.append("【ADB桥】\n").append(txt(adbView)).append('\n');
        sb.append("【无障碍状态】\n").append(txt(accView)).append('\n');
        sb.append("【无障碍节点dump】\n")
                .append(dumpView == null ? "(空)" : dumpView.getText()).append('\n');
        return sb.toString();
    }

    private void exportLog(boolean quiet) {
        String content = buildLogText();
        String name = "bydprobe-log-"
                + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt";
        lastLogUri = null;
        lastLogPath = null;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
                cv.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                cv.put(MediaStore.Downloads.RELATIVE_PATH, "Download/BYDProbe");
                Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (u != null) {
                    OutputStream os = getContentResolver().openOutputStream(u);
                    os.write(content.getBytes("UTF-8"));
                    os.close();
                    lastLogUri = u;
                    lastLogPath = "下载/BYDProbe/" + name;
                }
            } catch (Throwable ignored) {
            }
        }
        if (lastLogUri == null) {
            try {
                File dir = getExternalFilesDir(null);
                File f = new File(dir, name);
                FileOutputStream fo = new FileOutputStream(f);
                fo.write(content.getBytes("UTF-8"));
                fo.close();
                lastLogPath = f.getAbsolutePath();
            } catch (Throwable t) {
                lastLogPath = "写入失败: " + t;
            }
        }
        final String p = String.valueOf(lastLogPath);
        ui.post(() -> {
            appendLog("检测日志已保存: " + p);
            Toast.makeText(this, (quiet ? "日志已保存\n" : "已保存到 ") + p, Toast.LENGTH_LONG).show();
        });
    }

    private void shareLog() {
        if (lastLogUri == null) {
            exportLog(true);
        }
        if (lastLogUri == null) {
            Toast.makeText(this, "暂不支持直接分享，请用“导出日志”后从下载目录取文件", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_STREAM, lastLogUri);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, "分享检测日志"));
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private TextView addTitle(LinearLayout r, String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(16);
        v.setTextColor(0xFFE1F5FE);
        v.setPadding(0, dp(10), 0, dp(4));
        r.addView(v);
        return v;
    }

    private void section(LinearLayout r, String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(14);
        v.setTextColor(0xFF80DEEA);
        v.setPadding(0, dp(12), 0, dp(4));
        r.addView(v);
    }

    private TextView addBody(LinearLayout r, String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(12);
        v.setTextColor(0xFFCFD8DC);
        v.setLineSpacing(dp(2), 1f);
        v.setPadding(dp(2), dp(2), dp(2), dp(2));
        r.addView(v);
        return v;
    }

    private LinearLayout row(LinearLayout root) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(r);
        return r;
    }

    private Button addBtn(LinearLayout r, String t, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(t);
        b.setAllCaps(false);
        b.setTextSize(13);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        r.addView(b, lp);
        b.setOnClickListener(l);
        return b;
    }

    private EditText edit(LinearLayout r, String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextSize(12);
        e.setSingleLine();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        r.addView(e, lp);
        return e;
    }

    private int parse(EditText e, int d) {
        try {
            return Integer.parseInt(e.getText().toString().trim());
        } catch (Exception x) {
            return d;
        }
    }

    private void copy(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("bydprobe", s));
        Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
    }

    // ================= ⑧ ADB 桥 =================

    private void buildAdbSection(LinearLayout root) {
        section(root, "⑧ ADB 桥（本机回环，自生成密钥）");
        adbView = addBody(root, "");
        adbHost = edit(root, "主机，默认 127.0.0.1");
        adbHost.setText("127.0.0.1");
        adbPort = edit(root, "端口，默认 5555");
        adbPort.setText("5555");

        LinearLayout rk = row(root);
        addBtn(rk, "查看/复制公钥", v -> showPubKey());
        addBtn(rk, "连接自检 id", v -> runAdb("id"));

        addBody(root, "预设命令（点按钮即执行；媒体按键/语音意图为 shell 受控操作）：");
        List<String[]> presets = AdbBridge.presets();
        for (int i = 0; i < presets.size(); i += 2) {
            LinearLayout pr = row(root);
            final String[] a = presets.get(i);
            addBtn(pr, a[0], v -> runAdb(a[1]));
            if (i + 1 < presets.size()) {
                final String[] b = presets.get(i + 1);
                addBtn(pr, b[0], v -> runAdb(b[1]));
            } else {
                View spacer = new View(this);
                pr.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
            }
        }

        addBody(root, "自定义命令（需勾选确认；仅在你自己的车机上使用）：");
        customCmd = edit(root, "例如 settings get global ...");
        customConfirmChk = new CheckBox(this);
        customConfirmChk.setText("我已知晓：将以 shell 身份在车机执行该命令");
        customConfirmChk.setTextSize(11);
        root.addView(customConfirmChk);
        LinearLayout rc = row(root);
        addBtn(rc, "执行自定义命令", v -> {
            String cmd = customCmd.getText().toString().trim();
            if (cmd.isEmpty()) {
                Toast.makeText(this, "请输入命令", Toast.LENGTH_SHORT).show();
                return;
            }
            if (!customConfirmChk.isChecked()) {
                Toast.makeText(this, "请先勾选确认", Toast.LENGTH_SHORT).show();
                return;
            }
            runAdb(cmd);
        });
        addBtn(rc, "复制公钥", v -> copy(adbBridge == null ? "" : adbBridge.getAdbPublicKey()));

        addBody(root, "说明：车机需开启网络 ADB（adbd 监听 5555）。首次连接若车机弹授权框，请在车机上允许；公钥指纹用于核对。USB 直连模式下本 App 无法直接连，需电脑端 adb 或车机自带网络 ADB。");
        refreshAdbStatus();
    }

    private void refreshAdbStatus() {
        if (adbBridge == null) adbBridge = new AdbBridge(this);
        String s = "密钥: " + (adbBridge.hasKey() ? "已生成" : "未生成") + "\n"
                + "指纹(SHA-256): " + adbBridge.getFingerprint() + "\n"
                + "公钥: " + adbBridge.getAdbPublicKey();
        if (adbView != null) adbView.setText(s);
    }

    private void showPubKey() {
        refreshAdbStatus();
        copy(adbBridge.getAdbPublicKey());
        Toast.makeText(this, "公钥已复制", Toast.LENGTH_LONG).show();
    }

    private String adbStatus() {
        refreshAdbStatus();
        return adbView.getText().toString();
    }

    private void runAdb(String cmd) {
        String host = adbHost.getText().toString().trim();
        int port;
        try {
            port = Integer.parseInt(adbPort.getText().toString().trim());
        } catch (Exception e) {
            port = 5555;
        }
        final String h = host.isEmpty() ? "127.0.0.1" : host;
        final int p = port;
        appendLog("[ADB] $ " + cmd);
        runAsync("ADB: " + cmd, () -> {
            AdbBridge.Result r = adbBridge.run(h, p, cmd, 12000);
            return r.toText();
        }, adbView);
    }

    // ================= ⑨ 无障碍自启动辅助 =================

    private void buildAccSection(LinearLayout root) {
        section(root, "⑨ 自启动/极速模式 无障碍辅助（默认只探测）");
        accView = addBody(root, "");
        dumpView = addBody(root, "节点 dump：\n" + AutoBootService.lastDump);
        LinearLayout r1 = row(root);
        addBtn(r1, "打开无障碍设置", v -> openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        addBtn(r1, "打开应用详情", v -> openAppDetail());
        LinearLayout r2 = row(root);
        addBtn(r2, "刷新状态", v -> refreshAccStatus());
        addBtn(r2, "立即采集窗口", v -> {
            refreshAccStatus();
            dumpView.setText("最近采集: " + AutoBootService.lastDump);
            int lines = AutoBootService.lastDump == null ? 0 : AutoBootService.lastDump.split("\n").length;
            appendLog("[无障碍] 已采集当前窗口节点，约 " + lines + " 行");
        });

        autoClickChk = new CheckBox(this);
        autoClickChk.setText("允许自动点击（实验性：仅设置/比亚迪页且匹配本应用名时点击开关）");
        autoClickChk.setTextSize(11);
        autoClickChk.setChecked(getSharedPreferences(AutoBootService.PREFS, MODE_PRIVATE)
                .getBoolean(AutoBootService.KEY_AUTO, false));
        autoClickChk.setOnCheckedChangeListener((b, c) -> {
            getSharedPreferences(AutoBootService.PREFS, MODE_PRIVATE).edit()
                    .putBoolean(AutoBootService.KEY_AUTO, c).apply();
            appendLog("[无障碍] 自动点击=" + c);
        });
        root.addView(autoClickChk);

        addBody(root, "操作：先在系统设置里开启本应用无障碍；把车机切到“启动管理/自启动/极速模式”页面，点“立即采集窗口”，把节点 dump 发回，即可固化对应 resource-id。自动点击默认关闭，确认页面结构后再勾选。");
        refreshAccStatus();
    }

    private void refreshAccStatus() {
        boolean enabled = isAccEnabled();
        boolean auto = getSharedPreferences(AutoBootService.PREFS, MODE_PRIVATE)
                .getBoolean(AutoBootService.KEY_AUTO, false);
        String s = "无障碍服务: " + (enabled ? "已开启" : "未开启") + "\n"
                + "自动点击: " + (auto ? "已开启（实验性）" : "关闭（仅采集）") + "\n"
                + "最近动作: " + AutoBootService.lastAction;
        if (accView != null) accView.setText(s);
    }

    private String accStatus() {
        refreshAccStatus();
        return accView.getText().toString();
    }

    private boolean isAccEnabled() {
        try {
            String flat = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            String comp = getPackageName() + "/" + AutoBootService.class.getName();
            return flat != null && flat.contains(comp);
        } catch (Throwable t) {
            return false;
        }
    }

    private void openSettings(String action) {
        try {
            startActivity(new Intent(action));
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开: " + t, Toast.LENGTH_LONG).show();
        }
    }

    private void openAppDetail() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开应用详情: " + t, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (accView != null) refreshAccStatus();
    }

    private void startTone() {
        stopToneOnly();
        stopPlayer();
        stopMic();
        stopViz();
        if (viz != null) viz.resetDiag();
        vizNote = "";
        try {
            tone = new Tone(viz);
            tone.start();
            startViz(tone.session());
            vizBase = "扫频音播放中（200→2000Hz，自算频谱）。会话=" + tone.session();
            vizStatus.setText(vizBase);
            ui.removeCallbacks(vizTick);
            ui.post(vizTick);
        } catch (Throwable t) {
            vizStatus.setText("播放失败: " + t);
        }
    }

    /** 用 MediaPlayer 走“正常混音通路”播放内置 WAV，看 Visualizer 是否能回数据。 */
    private void startBuiltinWav() {
        stopToneOnly();
        stopPlayer();
        stopMic();
        stopViz();
        if (viz != null) viz.resetDiag();
        vizNote = "";
        vizBase = "内置 WAV 启动中…";
        vizStatus.setText(vizBase);
        new Thread(() -> {
            String err = null;
            File f = null;
            try {
                f = makeWav();
            } catch (Throwable t) {
                err = String.valueOf(t);
            }
            final String e2 = err;
            final File ff = f;
            ui.post(() -> {
                if (e2 != null || ff == null) {
                    vizStatus.setText("WAV 生成失败: " + e2);
                    return;
                }
                try {
                    player = new MediaPlayer();
                    player.setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
                    player.setDataSource(ff.getAbsolutePath());
                    player.setLooping(true);
                    player.prepare();
                    player.start();
                    startViz(player.getAudioSessionId());
                    vizBase = "内置 WAV 播放中（MediaPlayer）。会话=" + player.getAudioSessionId();
                    vizStatus.setText(vizBase);
                    ui.removeCallbacks(vizTick);
                    ui.post(vizTick);
                } catch (Throwable t) {
                    vizStatus.setText("播放失败: " + t);
                }
            });
        }).start();
    }

    private File makeWav() throws Exception {
        int sr = 44100;
        int seconds = 8;
        int n = sr * seconds;
        File f = new File(getCacheDir(), "sweep.wav");
        FileOutputStream fo = new FileOutputStream(f);
        byte[] h = new byte[44];
        int dataLen = n * 2;
        h[0] = 'R'; h[1] = 'I'; h[2] = 'F'; h[3] = 'F';
        writeInt(h, 4, 36 + dataLen);
        h[8] = 'W'; h[9] = 'A'; h[10] = 'V'; h[11] = 'E';
        h[12] = 'f'; h[13] = 'm'; h[14] = 't'; h[15] = ' ';
        writeInt(h, 16, 16);
        h[20] = 1; h[21] = 0;
        h[22] = 1; h[23] = 0;
        writeInt(h, 24, sr);
        writeInt(h, 28, sr * 2);
        h[32] = 2; h[33] = 0;
        h[34] = 16; h[35] = 0;
        h[36] = 'd'; h[37] = 'a'; h[38] = 't'; h[39] = 'a';
        writeInt(h, 40, dataLen);
        fo.write(h);
        byte[] buf = new byte[4096];
        double phase = 0;
        int written = 0;
        while (written < n) {
            int chunk = Math.min(2048, n - written);
            for (int i = 0; i < chunk; i++) {
                double pos = (double) (written + i) / sr;
                double freq = 200 + 1800 * (pos % seconds) / seconds;
                phase += 2 * Math.PI * freq / sr;
                short s = (short) (Math.sin(phase) * 0.28 * Short.MAX_VALUE);
                buf[i * 2] = (byte) (s & 0xFF);
                buf[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
            }
            fo.write(buf, 0, chunk * 2);
            written += chunk;
        }
        fo.close();
        return f;
    }

    private static void writeInt(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
        b[off + 2] = (byte) ((v >> 16) & 0xFF);
        b[off + 3] = (byte) ((v >> 24) & 0xFF);
    }

    private void pickFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/*");
        startActivityForResult(i, REQ_FILE);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_FILE && res == RESULT_OK && data != null && data.getData() != null) {
            playUri(data.getData());
        }
    }

    private void playUri(Uri u) {
        stopToneOnly();
        stopPlayer();
        stopMic();
        stopViz();
        if (viz != null) viz.resetDiag();
        vizNote = "";
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            player.setDataSource(this, u);
            player.prepare();
            player.start();
            startViz(player.getAudioSessionId());
            vizBase = "本地音频播放中，会话=" + player.getAudioSessionId();
            vizStatus.setText(vizBase);
            ui.removeCallbacks(vizTick);
            ui.post(vizTick);
        } catch (Throwable t) {
            vizStatus.setText("播放失败: " + t);
        }
    }

    private void startViz(int session) {
        stopViz();
        try {
            visualizer = new Visualizer(session);
            StringBuilder note = new StringBuilder();
            int size = visualizer.setCaptureSize(Visualizer.getCaptureSizeRange()[1]);
            note.append("Visualizer 会话=").append(session)
                    .append(" setCaptureSize=").append(size);
            visualizer.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                @Override
                public void onWaveFormDataCapture(Visualizer v, byte[] w, int sr) {
                    if (viz != null) viz.setWave(w);
                }

                @Override
                public void onFftDataCapture(Visualizer v, byte[] f, int sr) {
                    if (viz != null) viz.setFft(f);
                }
            }, Visualizer.getMaxCaptureRate() / 2, true, true);
            int st = visualizer.setEnabled(true);
            note.append(" setEnabled=").append(st)
                    .append(st == Visualizer.SUCCESS ? "(成功)" : "(失败)")
                    .append(" enabled=").append(visualizer.getEnabled())
                    .append(" rate=").append(visualizer.getSamplingRate());
            vizNote = note.toString();
            if (st != Visualizer.SUCCESS) {
                vizNote += "\n该 ROM 拒绝启用 Visualizer，频谱只能用自算 PCM 路径。";
            }
        } catch (Throwable t) {
            vizNote = "Visualizer 启动失败: " + t;
        }
    }

    private void stopViz() {
        if (visualizer != null) {
            try { visualizer.setEnabled(false); } catch (Exception ignored) {}
            try { visualizer.release(); } catch (Exception ignored) {}
            visualizer = null;
        }
    }

    private void stopToneOnly() {
        if (tone != null) {
            tone.stop();
            tone = null;
        }
    }

    private void stopPlayer() {
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
    }

    private void toggleMic() {
        if (micRunning) {
            stopMic();
            if (viz != null) viz.setLevel(0f);
            vizStatus.setText("麦克风已停止");
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        startMic();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] results) {
        super.onRequestPermissionsResult(req, perms, results);
        if (req == REQ_MIC && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            startMic();
        }
    }

    private void startMic() {
        try {
            mic = new AudioRecord(MediaRecorder.AudioSource.MIC, 44100,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, 4096);
            mic.startRecording();
            micRunning = true;
            micThread = new Thread(() -> {
                short[] buf = new short[1024];
                while (micRunning) {
                    int n = mic.read(buf, 0, buf.length);
                    if (n > 0 && viz != null) viz.setPcm(buf, n);
                }
            }, "mic");
            micThread.start();
            vizBase = "麦克风兜底采集中（自算频谱）";
            vizStatus.setText(vizBase);
            ui.removeCallbacks(vizTick);
            ui.post(vizTick);
        } catch (Throwable t) {
            vizStatus.setText("麦克风启动失败: " + t);
        }
    }

    private void stopMic() {
        micRunning = false;
        if (micThread != null) micThread.interrupt();
        if (mic != null) {
            try { mic.stop(); } catch (Exception ignored) {}
            try { mic.release(); } catch (Exception ignored) {}
            mic = null;
        }
    }

    private void stopAll() {
        stopToneOnly();
        stopPlayer();
        stopMic();
        stopViz();
        ui.removeCallbacks(vizTick);
        if (viz != null) viz.setFft(null);
        vizBase = "已停止。";
        vizStatus.setText(vizBase);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopAll();
    }

    static class Tone implements Runnable {
        AudioTrack track;
        Thread th;
        volatile boolean run;
        final VisualizerView viz;

        Tone(VisualizerView v) {
            this.viz = v;
        }

        void start() {
            int sr = 44100;
            int min = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(Math.max(min, 16384))
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
            try { track.setVolume(1f); } catch (Throwable ignored) {}
            track.play();
            run = true;
            th = new Thread(this, "tone");
            th.start();
        }

        @Override
        public void run() {
            short[] d = new short[2048];
            double phase = 0;
            while (run) {
                long t = System.nanoTime() % 4000000000L;
                double freq = 200 + 1800 * (t / 4000000000.0);
                for (int i = 0; i < d.length; i++) {
                    phase += 2 * Math.PI * freq / 44100.0;
                    d[i] = (short) (Math.sin(phase) * 0.25 * Short.MAX_VALUE);
                }
                try {
                    track.write(d, 0, d.length);
                } catch (Exception e) {
                    break;
                }
                if (viz != null) viz.setPcm(d, d.length);
            }
        }

        void stop() {
            run = false;
            try { track.pause(); } catch (Exception ignored) {}
            try { track.flush(); } catch (Exception ignored) {}
            try { track.release(); } catch (Exception ignored) {}
        }

        int session() {
            return track == null ? 0 : track.getAudioSessionId();
        }
    }
}
