package com.local.bydprobe;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ResolveInfo;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 只读探测 + 受控反射调用。不做任何绕过、注入或系统修改。
 */
public class Probe {

    public static final String[] BYD_PERMS = {
            "android.permission.BYDAUTO_LIGHT_COMMON",
            "android.permission.BYDAUTO_LIGHT_GET",
            "android.permission.BYDAUTO_LIGHT_SET",
            "android.permission.BYDAUTO_INSTRUMENT_COMMON",
            "android.permission.BYDAUTO_INSTRUMENT_GET",
            "android.permission.BYDAUTO_INSTRUMENT_SET",
            "android.permission.BYDAUTO_AUDIO_SET",
            "android.permission.BYDAUTO_BODYWORK_COMMON",
            "android.permission.BYDAUTO_BODYWORK_GET",
            "android.permission.BYDAUTO_BODYWORK_SET",
            "android.permission.BYDAUTO_SETTING_COMMON",
            "android.permission.BYDAUTO_MULTIMEDIA_COMMON",
            "android.permission.BYDAUTO_MULTIMEDIA_GET",
            "android.permission.BYDAUTO_MULTIMEDIA_SET"
    };

    public static final String[] BYD_CLASSES = {
            "android.hardware.bydauto.BYDAutoManager",
            "android.hardware.bydauto.BYDAutoFeatureIds",
            "android.hardware.bydauto.BYDAutoEventValue",
            "android.hardware.bydauto.light.BYDAutoLightDevice",
            "android.hardware.bydauto.instrument.BYDAutoInstrumentDevice",
            "android.hardware.bydauto.audio.BYDAutoAudioDevice",
            "android.hardware.bydauto.bodywork.BYDAutoBodyworkDevice",
            "android.hardware.bydauto.setting.BYDAutoSettingDevice",
            "android.hardware.bydauto.multimedia.BYDAutoMultimediaDevice"
    };

    public static String info(Context c) {
        StringBuilder s = new StringBuilder();
        PackageInfo pi = null;
        try {
            pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
        } catch (Exception ignored) {
        }
        s.append("包名: ").append(c.getPackageName()).append('\n');
        if (pi != null) {
            s.append("版本: ").append(pi.versionName).append(" (").append(pi.versionCode).append(")\n");
        }
        s.append("SDK: ").append(Build.VERSION.SDK_INT).append(" / ").append(Build.VERSION.RELEASE).append('\n');
        s.append("uid: ").append(android.os.Process.myUid())
                .append("  (0=root, 2000=shell, 10xxx=普通应用)\n");
        s.append("debuggable: ")
                .append((c.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
                .append('\n');
        s.append("通知监听已连接: ").append(ProbeListener.connected).append('\n');
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            s.append("媒体音量: ").append(am.getStreamVolume(AudioManager.STREAM_MUSIC))
                    .append('/').append(am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
                    .append(am.isStreamMute(AudioManager.STREAM_MUSIC) ? "  已静音" : "")
                    .append('\n');
        } catch (Throwable t) {
            s.append("媒体音量: 读取失败\n");
        }
        return s.toString();
    }

    public static String permissions(Context c) {
        StringBuilder s = new StringBuilder();
        PackageManager pm = c.getPackageManager();
        List<String> requested = new ArrayList<>();
        try {
            PackageInfo pi = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_PERMISSIONS);
            if (pi.requestedPermissions != null) requested = Arrays.asList(pi.requestedPermissions);
        } catch (Exception ignored) {
        }
        for (String p : BYD_PERMS) {
            int granted = c.checkSelfPermission(p);
            String level = "未定义";
            String pkg = "?";
            try {
                PermissionInfo info = pm.getPermissionInfo(p, 0);
                int prot = info.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE;
                level = protName(prot);
                pkg = String.valueOf(info.packageName);
            } catch (Exception ignored) {
            }
            String shortName = p.substring(p.lastIndexOf('.') + 1);
            s.append(String.format("%-28s %-6s 声明=%-2s 级别=%-18s 定义包=%s\n",
                    shortName,
                    granted == PackageManager.PERMISSION_GRANTED ? "已授予" : "未授予",
                    requested.contains(p) ? "是" : "否",
                    level, pkg));
        }
        return s.toString();
    }

    private static String protName(int prot) {
        switch (prot) {
            case PermissionInfo.PROTECTION_NORMAL: return "normal";
            case PermissionInfo.PROTECTION_DANGEROUS: return "dangerous";
            case PermissionInfo.PROTECTION_SIGNATURE: return "signature";
            case PermissionInfo.PROTECTION_SIGNATURE_OR_SYSTEM: return "signatureOrSystem";
            default: return "0x" + Integer.toHexString(prot);
        }
    }

    public static String classes() {
        StringBuilder s = new StringBuilder();
        for (String cn : BYD_CLASSES) {
            try {
                Class.forName(cn);
                s.append("存在  ").append(cn).append('\n');
            } catch (Throwable t) {
                s.append("缺失  ").append(cn).append("  (").append(t.getClass().getSimpleName()).append(")\n");
            }
        }
        return s.toString();
    }

    static Object getInstance(Context c, Class<?> cls) {
        for (Method m : cls.getMethods()) {
            if (!m.getName().equals("getInstance")) continue;
            Class<?>[] ps = m.getParameterTypes();
            try {
                if (ps.length == 0) return m.invoke(null);
                if (ps.length == 1 && ps[0].isAssignableFrom(Context.class)) return m.invoke(null, c);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static String instrumentMethods(Context c) {
        StringBuilder s = new StringBuilder();
        Class<?> cls;
        try {
            cls = Class.forName("android.hardware.bydauto.instrument.BYDAutoInstrumentDevice");
        } catch (Throwable t) {
            return "仪表类不存在: " + t;
        }
        Object dev = getInstance(c, cls);
        s.append("getInstance => ").append(dev == null ? "null" : dev.getClass().getName()).append('\n');
        s.append("--- 媒体/状态/进度/来源 相关方法 ---\n");
        int count = 0;
        for (Method m : cls.getMethods()) {
            String n = m.getName().toLowerCase();
            if (n.contains("music") || n.contains("media") || n.contains("lyric")
                    || n.contains("info") || n.contains("state") || n.contains("progress")
                    || n.contains("source")) {
                s.append(Modifier.toString(m.getModifiers())).append(' ')
                        .append(m.getReturnType().getSimpleName()).append(' ')
                        .append(m.getName()).append('(');
                Class<?>[] ps = m.getParameterTypes();
                for (int i = 0; i < ps.length; i++) {
                    if (i > 0) s.append(", ");
                    s.append(ps[i].getSimpleName());
                }
                s.append(")\n");
                count++;
            }
        }
        if (count == 0) s.append("（未匹配到相关方法）\n");
        return s.toString();
    }

    public static String invokeInt(Context c, String method, int arg) {
        try {
            Class<?> cls = Class.forName("android.hardware.bydauto.instrument.BYDAutoInstrumentDevice");
            Object dev = getInstance(c, cls);
            if (dev == null) return "getInstance 返回 null（设备不可用或当前身份无权限）";
            Method m = findMethod(cls, method, int.class);
            if (m == null) return "未找到方法 " + method + "(int)";
            Object r = m.invoke(dev, arg);
            return "调用 " + method + "(" + arg + ") => " + r;
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            return "抛出: " + (cause == null ? e : cause.getClass().getSimpleName() + ": " + cause.getMessage());
        } catch (Throwable t) {
            return "失败: " + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        for (Method m : cls.getMethods()) {
            if (!m.getName().equals(name)) continue;
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length != params.length) continue;
            boolean ok = true;
            for (int i = 0; i < ps.length; i++) {
                if (!ps[i].isAssignableFrom(params[i]) && !params[i].isAssignableFrom(ps[i])) {
                    ok = false;
                    break;
                }
            }
            if (ok) return m;
        }
        return null;
    }

    public static String tryMedia(Context c) {
        StringBuilder s = new StringBuilder();
        String[] candidates = {
                "android.hardware.bydauto.multimedia.BYDAutoMultimediaDevice",
                "android.hardware.bydauto.BYDAutoManager"
        };
        for (String cn : candidates) {
            Class<?> cls;
            try {
                cls = Class.forName(cn);
            } catch (Throwable t) {
                s.append(cn).append(" 缺失\n");
                continue;
            }
            Object dev = getInstance(c, cls);
            s.append("[").append(cn).append("] dev=")
                    .append(dev == null ? "null" : dev.getClass().getSimpleName()).append('\n');
            for (Method m : cls.getMethods()) {
                String n = m.getName();
                if (n.equals("setMediaState") || n.equals("setMediaInfo") || n.contains("setMedia")) {
                    s.append("  签名: ").append(m.getReturnType().getSimpleName()).append(' ')
                            .append(n).append('(');
                    Class<?>[] ps = m.getParameterTypes();
                    for (int i = 0; i < ps.length; i++) {
                        if (i > 0) s.append(", ");
                        s.append(ps[i].getSimpleName());
                    }
                    s.append(")\n");
                }
            }
            try {
                Method ms = findMethod(cls, "setMediaState", int.class, int.class, int.class);
                if (ms != null && dev != null) {
                    Object r = ms.invoke(dev, 3, 1, 0);
                    s.append("  >> setMediaState(3,1,0) => ").append(r).append('\n');
                }
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                s.append("  >> setMediaState 抛出: ")
                        .append(cause == null ? e : cause.getClass().getSimpleName() + ": " + cause.getMessage()).append('\n');
            } catch (Throwable t) {
                s.append("  >> setMediaState 失败: ").append(t).append('\n');
            }
            try {
                Method mi = findMethod(cls, "setMediaInfo", int.class, byte[].class);
                if (mi != null && dev != null) {
                    byte[] buf = new byte[256];
                    Object r = mi.invoke(dev, 1, buf);
                    s.append("  >> setMediaInfo(1,byte[256]) => ").append(r).append('\n');
                }
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause();
                s.append("  >> setMediaInfo 抛出: ")
                        .append(cause == null ? e : cause.getClass().getSimpleName() + ": " + cause.getMessage()).append('\n');
            } catch (Throwable t) {
                s.append("  >> setMediaInfo 失败: ").append(t).append('\n');
            }
        }
        return s.toString();
    }

    public static String shellInfo() {
        StringBuilder s = new StringBuilder();
        s.append("当前 uid=").append(android.os.Process.myUid())
                .append(" (0=root, 2000=shell, 10xxx=普通应用)\n");
        s.append("which su: ").append(run("which su")).append('\n');
        s.append("id: ").append(run("id")).append('\n');
        boolean shizuku = false;
        try {
            Class.forName("moe.shizuku.api.Shizuku");
            shizuku = true;
        } catch (Throwable ignored) {
        }
        try {
            Class.forName("rikka.shizuku.Shizuku");
            shizuku = true;
        } catch (Throwable ignored) {
        }
        s.append("Shizuku 类存在: ").append(shizuku)
                .append("（本版未引入 Shizuku 库，仅检测；真正以 shell 执行需第二版）\n");
        return s.toString();
    }

    public static String run(String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
            StringBuilder out = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            while ((line = br.readLine()) != null) out.append(line).append('\n');
            BufferedReader be = new BufferedReader(new InputStreamReader(p.getErrorStream()));
            while ((line = be.readLine()) != null) out.append("[err] ").append(line).append('\n');
            p.waitFor();
            out.append("[exit=").append(p.exitValue()).append(']');
            return out.toString();
        } catch (Throwable t) {
            return "exec 失败: " + t;
        } finally {
            if (p != null) p.destroy();
        }
    }

    /**
     * 用本 App 的通知监听器身份读媒体会话，验证“能否拿到别的播放器的曲目”。
     */
    public static String sessions(Context c) {
        StringBuilder s = new StringBuilder();
        MediaSessionManager msm = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
        ComponentName cn = new ComponentName(c, ProbeListener.class);
        List<MediaController> list = null;
        String used = "监听器身份";
        try {
            list = msm.getActiveSessions(cn);
        } catch (Throwable t) {
            used = "监听器身份失败(" + t.getClass().getSimpleName() + ")，改试 null";
            try {
                list = msm.getActiveSessions(null);
            } catch (Throwable t2) {
                return "getActiveSessions 均失败: " + t2.getClass().getSimpleName() + ": " + t2.getMessage();
            }
        }
        s.append("读取方式: ").append(used).append('\n');
        s.append("会话数: ").append(list == null ? 0 : list.size()).append('\n');
        if (list != null) {
            for (MediaController mc : list) {
                MediaMetadata md = mc.getMetadata();
                PlaybackState ps = mc.getPlaybackState();
                Object title = md == null ? null : md.getText(MediaMetadata.METADATA_KEY_TITLE);
                Object artist = md == null ? null : md.getText(MediaMetadata.METADATA_KEY_ARTIST);
                s.append("  ▸ ").append(mc.getPackageName())
                        .append("  状态=").append(ps == null ? "-" : stateName(ps.getState()))
                        .append("  标题=").append(title == null ? "(无)" : title)
                        .append("  艺人=").append(artist == null ? "(无)" : artist)
                        .append('\n');
            }
        }
        return s.toString();
    }

    private static String stateName(int st) {
        switch (st) {
            case PlaybackState.STATE_PLAYING: return "播放中";
            case PlaybackState.STATE_PAUSED: return "暂停";
            case PlaybackState.STATE_STOPPED: return "停止";
            case PlaybackState.STATE_BUFFERING: return "缓冲";
            case PlaybackState.STATE_NONE: return "无";
            default: return String.valueOf(st);
        }
    }

    public static String voice(Context c) {
        StringBuilder s = new StringBuilder();
        PackageManager pm = c.getPackageManager();
        Intent vi = new Intent("android.service.voice.VoiceInteractionService");
        List<ResolveInfo> ris = pm.queryIntentServices(vi, 0);
        s.append("VoiceInteractionService 数量: ").append(ris == null ? 0 : ris.size()).append('\n');
        if (ris != null) {
            for (ResolveInfo ri : ris) {
                s.append("  ").append(ri.serviceInfo.packageName).append('/').append(ri.serviceInfo.name).append('\n');
            }
        }
        try {
            List<PackageInfo> all = pm.getInstalledPackages(0);
            int hit = 0;
            for (PackageInfo pi : all) {
                String p = pi.packageName.toLowerCase();
                if (p.contains("byd") || p.contains("voice") || p.contains("speech")
                        || p.contains("dilink") || p.contains("di.link")) {
                    s.append("  pkg: ").append(pi.packageName).append('\n');
                    if (++hit > 40) break;
                }
            }
        } catch (Throwable t) {
            s.append("包扫描失败: ").append(t).append('\n');
        }
        return s.toString();
    }

    public static String adbCommands() {
        return "# 1) 授权通知监听（组件已在本 App 声明）\n"
                + "adb shell cmd notification allow_listener com.local.bydprobe/com.local.bydprobe.ProbeListener\n\n"
                + "# 2) 读日志（shell 默认可读；普通 App 需授权）\n"
                + "adb shell pm grant com.local.bydprobe android.permission.READ_LOGS\n\n"
                + "# 3) 尝试授予仪表/灯/多媒体权限（signature 级通常被拒，看输出）\n"
                + "adb shell pm grant com.local.bydprobe android.permission.BYDAUTO_INSTRUMENT_SET\n"
                + "adb shell pm grant com.local.bydprobe android.permission.BYDAUTO_INSTRUMENT_GET\n"
                + "adb shell pm grant com.local.bydprobe android.permission.BYDAUTO_LIGHT_SET\n"
                + "adb shell pm grant com.local.bydprobe android.permission.BYDAUTO_MULTIMEDIA_SET\n\n"
                + "# 4) 查看权限保护级别与授予状态\n"
                + "adb shell dumpsys package permission android.permission.BYDAUTO_INSTRUMENT_SET\n"
                + "adb shell dumpsys package com.local.bydprobe | grep -i bydauto\n\n"
                + "# 5) 媒体按键（电脑端直接模拟；85=播放暂停 87=下一首 88=上一首）\n"
                + "adb shell input keyevent 85\n"
                + "adb shell input keyevent 87\n"
                + "adb shell input keyevent 88\n\n"
                + "# 6) 查看/派发媒体会话\n"
                + "adb shell cmd media_session list-sessions\n"
                + "adb shell cmd media_session dispatch play-pause\n";
    }
}
