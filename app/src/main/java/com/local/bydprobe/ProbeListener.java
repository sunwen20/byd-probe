package com.local.bydprobe;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 通知监听器：经 adb 授权后，用通知里的 MediaSession Token 读别的播放器曲目，并受控尝试一次播放/暂停。
 * 结论写到 files/bydprobe-noti.log，供 adb 取回。
 */
public class ProbeListener extends NotificationListenerService {
    public static volatile boolean connected = false;
    public static volatile String lastSummary = "";
    private static boolean triedControl = false;

    @Override
    public void onListenerConnected() {
        connected = true;
        log("listener 已连接");
        probeSessions();
    }

    @Override
    public void onListenerDisconnected() {
        connected = false;
        log("listener 断开");
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) return;
        Bundle ex = sbn.getNotification().extras;
        if (ex == null) return;
        CharSequence title = ex.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence text = ex.getCharSequence(Notification.EXTRA_TEXT);
        CharSequence artist = ex.getCharSequence(Notification.EXTRA_SUB_TEXT);
        if (title == null && text == null) return;
        String pkg = sbn.getPackageName();
        lastSummary = pkg + " | " + title + " | " + text;
        log("通知 " + pkg + "  标题=" + title + "  副文本=" + artist + "  内容=" + text);
        handleMedia(pkg, ex);
    }

    /** 从通知 extras 取 MediaSession Token，读曲目并受控尝试一次播放/暂停。 */
    private void handleMedia(String pkg, Bundle ex) {
        try {
            Parcelable p = ex.getParcelable(Notification.EXTRA_MEDIA_SESSION);
            if (!(p instanceof MediaSession.Token)) {
                return;
            }
            MediaController mc = new MediaController(this, (MediaSession.Token) p);
            MediaMetadata md = mc.getMetadata();
            String t = md == null ? "(无)" : String.valueOf(md.getText(MediaMetadata.METADATA_KEY_TITLE));
            String a = md == null ? "(无)" : String.valueOf(md.getText(MediaMetadata.METADATA_KEY_ARTIST));
            PlaybackState ps = mc.getPlaybackState();
            String st = ps == null ? "-" : String.valueOf(ps.getState());
            long acts = ps == null ? 0 : ps.getActions();
            log("媒体会话Token可用: " + pkg + "  标题=" + t + "  艺人=" + a
                    + "  状态=" + st + "  actions=0x" + Long.toHexString(acts));
            if (!triedControl) {
                triedControl = true;
                boolean playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
                if (playing) {
                    mc.getTransportControls().pause();
                    log("控制尝试: 已发送 pause() 给 " + pkg);
                } else {
                    mc.getTransportControls().play();
                    log("控制尝试: 已发送 play() 给 " + pkg);
                }
            }
        } catch (Throwable t) {
            log("handleMedia 失败: " + t);
        }
    }

    /** 对比：监听器身份枚举活动会话能不能看到别的 App。 */
    private void probeSessions() {
        try {
            MediaSessionManager msm =
                    (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            ComponentName cn = new ComponentName(this, ProbeListener.class);
            List<MediaController> list = msm.getActiveSessions(cn);
            StringBuilder sb = new StringBuilder("getActiveSessions(监听器) 会话数=" + (list == null ? 0 : list.size()));
            if (list != null) {
                for (MediaController mc : list) {
                    CharSequence ti = null;
                    try {
                        MediaMetadata md = mc.getMetadata();
                        if (md != null) ti = md.getText(MediaMetadata.METADATA_KEY_TITLE);
                    } catch (Throwable ignored) {
                    }
                    sb.append("\n   > ").append(mc.getPackageName()).append("  标题=").append(ti);
                }
            }
            log(sb.toString());
        } catch (Throwable t) {
            log("getActiveSessions(监听器) 抛异常: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
    }

    private void log(String s) {
        String line = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + " " + s;
        Log.i("BYDProbe", line);
        try {
            File f = new File(getExternalFilesDir(null), "bydprobe-noti.log");
            long size = f.exists() ? f.length() : 0;
            if (size > 200000) {
                FileOutputStream fix = new FileOutputStream(f, false);
                fix.close();
            }
            FileOutputStream fo = new FileOutputStream(f, true);
            fo.write((line + "\n").getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignored) {
        }
    }
}
