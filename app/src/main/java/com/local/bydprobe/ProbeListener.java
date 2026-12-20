package com.local.bydprobe;

import android.service.notification.NotificationListenerService;

/**
 * 仅用于让 adb cmd notification allow_listener 有合法组件可授权。
 * 不做任何通知读取/转发。
 */
public class ProbeListener extends NotificationListenerService {
    public static volatile boolean connected = false;

    @Override
    public void onListenerConnected() {
        connected = true;
    }

    @Override
    public void onListenerDisconnected() {
        connected = false;
    }
}
