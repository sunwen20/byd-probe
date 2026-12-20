#!/usr/bin/env bash
# 电脑端在车机开启 USB 调试后执行：
#   adb devices
#   bash tools/adb_probe.sh
# 每一步的失败都不中断（signature 级权限通常会被拒，这正是要记录的结果）。
set -u

PKG=com.local.bydprobe

echo "== uid / 系统版本 =="
adb shell id
adb shell getprop ro.build.version.release

echo "== 通知监听授权 =="
adb shell cmd notification allow_listener "$PKG/$PKG.ProbeListener" || true

echo "== READ_LOGS 授权 =="
adb shell pm grant "$PKG" android.permission.READ_LOGS || true

echo "== BYDAUTO 权限尝试授予（signature 级通常失败） =="
for p in BYDAUTO_INSTRUMENT_SET BYDAUTO_INSTRUMENT_GET BYDAUTO_LIGHT_SET BYDAUTO_MULTIMEDIA_SET; do
  echo "-- $p"
  adb shell pm grant "$PKG" "android.permission.$p" || true
done

echo "== 权限保护级别 =="
adb shell dumpsys package permission android.permission.BYDAUTO_INSTRUMENT_SET | grep -E "name|protectionLevel" || true

echo "== 本包已授予的 BYDAUTO 权限 =="
adb shell dumpsys package "$PKG" | grep -i bydauto || true

echo "== 媒体按键（85=播放/暂停） =="
adb shell input keyevent 85 || true

echo "== 当前媒体会话 =="
adb shell cmd media_session list-sessions || true

echo "完成。回到 App 点“重新检测权限 / 检测 shell”，并把运行日志复制出来。"
