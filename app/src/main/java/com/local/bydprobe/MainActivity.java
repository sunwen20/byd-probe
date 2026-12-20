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
import android.view.View;
import android.widget.Button;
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
import java.util.Locale;

public class MainActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView logView, infoView, permView, clsView, instView, mediaView, shView, voiceView, vizStatus;
    private VisualizerView viz;
    private Visualizer visualizer;
    private Tone tone;
    private MediaPlayer player;
    private AudioRecord mic;
    private Thread micThread;
    private volatile boolean micRunning;
    private Uri lastExportUri;
    private String lastExportPath;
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

        addTitle(root, "BYD 律动 / 仪表 / ADB 可行性探测 0.4");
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
        addBtn(lr, "清空日志", v -> logView.setText(""));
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
