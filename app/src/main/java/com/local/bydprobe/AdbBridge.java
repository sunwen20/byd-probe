package com.local.bydprobe;

import android.content.Context;
import android.util.Base64;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 纯 framework 的 ADB 协议客户端（仅本机回环 127.0.0.1:port）。
 *
 * 安全边界：
 *  - 密钥首次运行时在本机生成，不内置任何固定私钥；
 *  - 只连接用户填写的主机/端口（默认 127.0.0.1:5555）；
 *  - 预设命令为只读/媒体按键类，自定义命令需用户在界面显式确认；
 *  - 不做任何网络回传，不读取凭证。
 *
 * 协议参考 AOSP adb 协议（CNXN/AUTH/OPEN/OKAY/WRTE/CLSE）。
 */
public class AdbBridge {

    static final int A_CNXN = 0x4e584e43;
    static final int A_AUTH = 0x48545541;
    static final int A_OPEN = 0x4e45504f;
    static final int A_OKAY = 0x59414b4f;
    static final int A_WRTE = 0x45545257;
    static final int A_CLSE = 0x45534c43;

    /** 与 freedom 实测一致的保守 payload 上限。 */
    static final int MAX_PAYLOAD = 0x00001000;

    private final Context ctx;
    private KeyPair keyPair;
    private String adbPublicKey = "";
    private String fingerprint = "";

    public AdbBridge(Context context) {
        this.ctx = context.getApplicationContext();
        loadOrGenerate();
    }

    public static class Result {
        public boolean ok;
        public String stage = "";
        public String output = "";
        public String error = "";

        public String toText() {
            StringBuilder sb = new StringBuilder();
            sb.append("阶段: ").append(stage).append('\n');
            sb.append("结果: ").append(ok ? "成功" : "失败").append('\n');
            if (output != null && !output.isEmpty()) {
                sb.append("输出:\n").append(output);
                if (!output.endsWith("\n")) sb.append('\n');
            }
            if (error != null && !error.isEmpty()) sb.append("错误: ").append(error).append('\n');
            return sb.toString();
        }
    }

    public static final String[][] PRESETS = {
            {"连接自检 id", "id"},
            {"系统版本/型号", "getprop ro.build.version.release; getprop ro.product.model; getprop ro.product.manufacturer"},
            {"媒体会话列表", "cmd media_session list-sessions"},
            {"媒体会话 dumpsys", "dumpsys media_session | head -100"},
            {"媒体按键 播放/暂停", "input keyevent KEYCODE_MEDIA_PLAY_PAUSE"},
            {"媒体按键 下一首", "input keyevent KEYCODE_MEDIA_NEXT"},
            {"媒体按键 上一首", "input keyevent KEYCODE_MEDIA_PREVIOUS"},
            {"语音助手按键", "input keyevent KEYCODE_VOICE_ASSIST"},
            {"启动语音意图", "am start -a android.intent.action.VOICE_COMMAND"},
            {"当前前台窗口", "dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' | head -3"},
            {"本应用是否已授权", "pm list packages | grep bydprobe"},
    };

    private File keyFile() {
        return new File(ctx.getFilesDir(), "adb_key.pk8");
    }

    private File pubFile() {
        return new File(ctx.getFilesDir(), "adb_pub.txt");
    }

    private void loadOrGenerate() {
        try {
            File kf = keyFile();
            File pf = pubFile();
            if (kf.exists() && pf.exists()) {
                byte[] enc = readAll(kf);
                PrivateKey priv = KeyFactory.getInstance("RSA")
                        .generatePrivate(new PKCS8EncodedKeySpec(enc));
                String pubLine = new String(readAll(pf), "UTF-8").trim();
                this.adbPublicKey = pubLine;
                this.keyPair = new KeyPair(null, priv);
                this.fingerprint = sha256Fingerprint(pubLine);
                return;
            }
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048);
            KeyPair kp = kpg.generateKeyPair();
            this.keyPair = kp;
            this.adbPublicKey = toAdbPublicKey(kp.getPublic()) + " bydprobe@local";
            writeFile(kf, kp.getPrivate().getEncoded());
            writeFile(pf, adbPublicKey.getBytes("UTF-8"));
            this.fingerprint = sha256Fingerprint(adbPublicKey);
        } catch (Throwable t) {
            this.adbPublicKey = "密钥生成失败: " + t;
        }
    }

    public String getAdbPublicKey() {
        return adbPublicKey;
    }

    public String getFingerprint() {
        return fingerprint;
    }

    public boolean hasKey() {
        return keyPair != null && keyPair.getPrivate() != null;
    }

    /**
     * 执行一条 shell 命令。仅用于本机回环连接。
     */
    public Result run(String host, int port, String command, int timeoutMs) {
        Result r = new Result();
        if (!hasKey()) {
            r.stage = "密钥";
            r.error = "密钥未就绪：" + adbPublicKey;
            return r;
        }
        Socket sock = null;
        try {
            r.stage = "连接 " + host + ":" + port;
            sock = new Socket();
            sock.connect(new InetSocketAddress(host, port), 5000);
            sock.setTcpNoDelay(true);
            InputStream in = sock.getInputStream();
            OutputStream out = sock.getOutputStream();

            // 1) CNXN
            out.write(msg(A_CNXN, 0x01000000, MAX_PAYLOAD, "host::\0".getBytes("UTF-8")));
            out.flush();
            int[] hdr = readHeader(in);
            if (hdr[0] == A_AUTH) {
                r.stage = "设备要求授权，签名中";
                byte[] token = readPayload(in, hdr[3]);
                byte[] sig = sign(token);
                out.write(msg(A_AUTH, 2, 0, sig));
                out.flush();
                hdr = readHeader(in);
            }
            if (hdr[0] != A_CNXN) {
                r.stage = "CNXN";
                r.error = "设备拒绝连接，响应命令 0x" + hex(hdr[0])
                        + "。可能未开启网络 ADB、端口不对，或未在车机上允许本机调试。";
                return r;
            }
            readPayload(in, hdr[3]);

            // 2) OPEN shell
            r.stage = "打开 shell";
            int localId = 1;
            out.write(msg(A_OPEN, localId, 0, "shell:\0".getBytes("UTF-8")));
            out.flush();
            hdr = readHeader(in);
            if (hdr[0] != A_OKAY) {
                r.stage = "OPEN";
                r.error = "打开 shell 失败，响应 0x" + hex(hdr[0]);
                return r;
            }
            int remoteId = hdr[1];
            readPayload(in, hdr[3]);

            // 3) 写命令
            r.stage = "执行命令";
            byte[] cmd = command.getBytes("UTF-8");
            out.write(msg(A_WRTE, localId, remoteId, cmd));
            out.flush();

            // 4) 读输出直到 CLSE
            StringBuilder sb = new StringBuilder();
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                int remain = (int) Math.max(500, deadline - System.currentTimeMillis());
                sock.setSoTimeout(remain);
                int[] h;
                try {
                    h = readHeader(in);
                } catch (java.net.SocketTimeoutException te) {
                    break;
                }
                if (h[0] == A_WRTE) {
                    byte[] data = readPayload(in, h[3]);
                    sb.append(new String(data, "UTF-8"));
                    out.write(msg(A_OKAY, localId, remoteId, null));
                    out.flush();
                } else if (h[0] == A_CLSE) {
                    break;
                } else if (h[0] == A_OKAY) {
                    // 对端 ACK，忽略
                }
            }
            try {
                out.write(msg(A_CLSE, localId, remoteId, null));
                out.flush();
            } catch (Exception ignored) {
            }
            r.ok = true;
            r.stage = "完成";
            r.output = sb.toString();
            return r;
        } catch (Throwable t) {
            r.ok = false;
            if (r.stage == null || r.stage.isEmpty()) r.stage = "异常";
            r.error = t.toString();
            return r;
        } finally {
            if (sock != null) {
                try {
                    sock.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private byte[] sign(byte[] token) throws Exception {
        Signature s = Signature.getInstance("SHA1withRSA");
        s.initSign(keyPair.getPrivate());
        s.update(token);
        return s.sign();
    }

    // ---------- 协议底层 ----------

    private static byte[] msg(int cmd, int arg0, int arg1, byte[] data) {
        if (data == null) data = new byte[0];
        ByteBuffer bb = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(cmd);
        bb.putInt(arg0);
        bb.putInt(arg1);
        bb.putInt(data.length);
        int sum = 0;
        for (byte b : data) sum += b & 0xff;
        bb.putInt(sum);
        bb.putInt(~cmd);
        bb.put(data);
        return bb.array();
    }

    private static int[] readHeader(InputStream in) throws java.io.IOException {
        DataInputStream d = new DataInputStream(in);
        byte[] h = new byte[24];
        d.readFully(h);
        ByteBuffer bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        return new int[]{bb.getInt(), bb.getInt(), bb.getInt(), bb.getInt(), bb.getInt(), bb.getInt()};
    }

    private static byte[] readPayload(InputStream in, int len) throws java.io.IOException {
        if (len <= 0) return new byte[0];
        byte[] b = new byte[len];
        new DataInputStream(in).readFully(b);
        return b;
    }

    private static String hex(int v) {
        return String.format(Locale.US, "%08x", v);
    }

    // ---------- 密钥工具 ----------

    /**
     * Java 生成的公钥是 X.509 SubjectPublicKeyInfo；adb 公钥文件需要 PKCS#1 RSAPublicKey。
     * 这里从 BIT STRING 中剥出 PKCS#1 结构。
     */
    static String toAdbPublicKey(PublicKey pub) throws Exception {
        byte[] x509 = pub.getEncoded();
        int[] pos = {0};
        readTag(x509, pos); // outer SEQUENCE
        readLen(x509, pos);
        readTag(x509, pos); // AlgorithmIdentifier SEQUENCE
        readLen(x509, pos);
        // 算法 OID + NULL
        readTag(x509, pos);
        int algLen = readLen(x509, pos);
        pos[0] += algLen;
        readTag(x509, pos); // NULL
        readLen(x509, pos);
        // BIT STRING
        readTag(x509, pos);
        int bitLen = readLen(x509, pos);
        int unused = x509[pos[0]] & 0xff;
        pos[0]++;
        int pkcs1Len = bitLen - 1;
        byte[] pkcs1 = new byte[pkcs1Len];
        System.arraycopy(x509, pos[0], pkcs1, 0, pkcs1Len);
        return Base64.encodeToString(pkcs1, Base64.NO_WRAP);
    }

    private static int readTag(byte[] b, int[] p) {
        return b[p[0]++] & 0xff;
    }

    private static int readLen(byte[] b, int[] p) {
        int first = b[p[0]++] & 0xff;
        if (first < 0x80) return first;
        int n = first & 0x7f;
        int len = 0;
        for (int i = 0; i < n; i++) len = (len << 8) | (b[p[0]++] & 0xff);
        return len;
    }

    private static String sha256Fingerprint(String adbPubLine) {
        try {
            String b64 = adbPubLine.contains(" ") ? adbPubLine.substring(0, adbPubLine.indexOf(' ')) : adbPubLine;
            byte[] der = Base64.decode(b64, Base64.DEFAULT);
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(der);
            StringBuilder sb = new StringBuilder();
            for (byte x : h) sb.append(String.format(Locale.US, "%02X:", x));
            if (sb.length() > 0) sb.setLength(sb.length() - 1);
            return sb.toString();
        } catch (Throwable t) {
            return "指纹计算失败: " + t;
        }
    }

    private static byte[] readAll(File f) throws java.io.IOException {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        FileInputStream fi = new FileInputStream(f);
        byte[] buf = new byte[4096];
        int n;
        while ((n = fi.read(buf)) > 0) bo.write(buf, 0, n);
        fi.close();
        return bo.toByteArray();
    }

    private static void writeFile(File f, byte[] data) throws java.io.IOException {
        FileOutputStream fo = new FileOutputStream(f);
        fo.write(data);
        fo.close();
    }

    /** 供 UI 展示的预设命令清单。 */
    public static List<String[]> presets() {
        List<String[]> l = new ArrayList<>();
        for (String[] p : PRESETS) l.add(p.clone());
        return l;
    }
}
