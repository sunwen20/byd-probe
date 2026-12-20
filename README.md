# BYD 律动 / 仪表 / ADB 可行性测试包

与「云谣」完全分离的独立测试 App（包名 `com.local.bydprobe`，应用名「BYD律动测试」）。
目标是在**不改动云谣、不做系统注入**的前提下，用真机结果回答三个问题：

1. 屏幕律动能否稳定读取音乐频谱；
2. 授予 ADB 能力后，能否驱动其他音乐的律动 / 控制播放；
3. 歌词或媒体信息投到仪表盘是否可行。

## 构建

- JDK 17、Android SDK 34、Gradle 8.7。
- 零第三方依赖，全部使用 Android framework。
- 本地：`gradle assembleDebug`，产物在 `app/build/outputs/apk/debug/`。
- 推送 `main` 后 GitHub Actions 会自动构建并上传 `byd-probe-debug` artifact。

## 测试项

### ① 屏幕律动

- 「播放测试音」：App 内用 `AudioTrack` 播放 200→2000Hz 扫频，`Visualizer` 读取**本 App 自己的音频会话**，不需要麦克风、不需要跨进程权限。
- 「选本地音频」：用 `MediaPlayer` 播放，同样读取自身会话。
- 「麦克风兜底」：仅在无法拿到频谱时，用 `AudioRecord` 计算 RMS 电平。

> 跨 App 读取别的播放器频谱，通常需要 `REMOTE_AUDIO_CAPTURE` / `CAPTURE_AUDIO_OUTPUT`（signature 级）或用户授权的音频回放捕获；普通 App 与普通 ADB 都不保证能拿到。

### ② ADB 到底给了什么

关键边界：**车机开启 USB 调试，并不会把 shell 身份自动交给 App。**

- `adb shell` 是电脑端发起的独立进程，运行在 `uid=2000(shell)`；App 自身仍是 `uid=10xxx`。
- 要让 App 内以 shell 身份执行命令，需要 **Shizuku（用 ADB 激活）或 root**。本版只检测是否存在 `su` / Shizuku 类，**尚未引入 Shizuku 库**；若第二版引入，会先做依赖与安装脚本安全审查。
- `adb shell pm grant` 只能授予系统允许被授予的权限。`BYDAUTO_*` 在多数固件上是 `signature` 级，普通签名 App 通常授予失败；以真机 `dumpsys package permission` 与 App 内 `checkSelfPermission` 结果为准。
- 通知监听、`READ_LOGS` 等在部分 ROM 上可经 ADB 授予（见 `tools/adb_probe.sh`）。
- shell 可做的典型操作：`input keyevent`、`cmd media_session`、`am broadcast/start`、`dumpsys`、`pm grant`、`cmd notification`。
- shell 能否写 BYDAUTO 硬件服务（灯 / 仪表 / 多媒体），还受 SELinux 域与具体 Binder 接口限制，不能仅凭“有 ADB”判定。

电脑端执行：

```bash
adb devices
bash tools/adb_probe.sh
```

然后回到 App 点「重新检测权限」「检测 shell/root/Shizuku」，复制运行日志。

### ③ 仪表 / 媒体上报

App 内会：

- 枚举 `BYDAutoInstrumentDevice` 中与 music/media/lyric/state/progress/source 相关的方法；
- 以**当前 App 身份**受控尝试 `sendMusicState`、`sendMusicPlaybackProgress`、`sendMusicSource`、`setMediaState`、`setMediaInfo`，并完整回显返回值或异常（如 `SecurityException`、错误码）。

这些调用是否成功，直接决定“普通签名 App 能否上报仪表媒体信息”。若 App 身份被拒，再评估 shell/Shizuku 路径（第二阶段）。

### ④ 小迪语音控制音乐

- 第三方 App 一般不在小迪的语音白名单内，不能直接接管语音语义识别与路由。
- ADB / shell 可模拟媒体按键（`KEYCODE_MEDIA_PLAY/PAUSE/NEXT/PREVIOUS`）、派发媒体会话命令、发送广播，从而在**已有 MediaSession** 的播放器上完成播放/暂停/切歌。
- 但“说歌名 → 小迪搜索并打开第三方 App”仍取决于厂商默认音乐应用与白名单；ADB 不保证能改写该路由。
- 可作为兜底的纯 App 方案：通知监听 + MediaSession 读取曲目/进度，必要时用无障碍服务观察小迪界面（脆弱、可能被系统限制，需单独评估）。

## 安全说明

- 无网络请求、无数据上传、无第三方 SDK。
- 反射仅用于只读枚举与单次受控尝试；不做进程注入、不修改系统分区、不绕过签名校验。
- `READ_LOGS`、通知监听等敏感授权仅在你主动执行脚本后生效，可随时在系统设置中撤销。

## 第二阶段候选（需先验证再决定）

1. 引入 Shizuku（先安全审查），让 App 内以 shell 身份执行 `pm grant`、`input`、`cmd media_session` 与 BYDAUTO 调用。
2. 若 shell 可写仪表接口，再做“第三方播放器曲目/进度 → 仪表/原厂律动”的桥接。
3. 语音侧只做媒体键/会话与无障碍兜底，不承诺接管小迪语义。
