# BYD 律动 / 仪表 / ADB 可行性测试包

与「云谣」完全分离的独立测试 App（包名 `com.local.bydprobe`，应用名「BYD律动测试」）。
目标：不改云谣、不做系统注入，用真机结果回答三件事：屏幕律动能不能稳、ADB 到底能不能控别的音乐、歌词能不能上仪表。

## 实测结论（2026-12-20，OPPO Pad 4 Pro / Android 17 / SDK 37）

> 平板测得，不能直接当车机（DiLink 3.0 / Android 9~10）结论，但路线已能定。

1. **`Visualizer` 在新系统上不可用**：`new Visualizer(session)` 直接抛
   `RuntimeException: Cannot initialize Visualizer engine, error: -3`，
   `onFftDataCapture` / `onWaveFormDataCapture` 一次也不回调。
   > 屏幕律动不能再用系统 Visualizer 当主通路。
2. **自算频谱可用**：直接对自己写入 `AudioTrack` 的 PCM 做分段 RMS，`自算帧=89 峰=8191`，
   24 根柱正常跳动，不要麦克风、不要任何特权。
   > 云谣本身就解码音频，从解码 PCM 算 FFT 最稳，车机同样适用。
3. **`adb shell pm grant` 在该 ROM 上线全失败**：连 `READ_LOGS` 都报
   `SecurityException: grantRuntimePermission: Neither user 2000 nor current process has android.permission.GRANT_RUNTIME_PERMISSIONS`；
   `BYDAUTO_*` 同样被拒。旧车机（Android 9/10）通常仍可，需车上复测。
4. **`cmd notification allow_listener` 可用，而且够了**：监听器连上后
   `getActiveSessions(监听器身份)` 返回 `com.heytap.music 标题=一壶老酒`；
   从通知 `EXTRA_MEDIA_SESSION` 取 Token 可读 `标题/艺人/状态`（2=暂停），
   发 `transport.play()` 后对方转为 `PLAYING(3)`。
   > 即：**只要通知使用权，无需 root、无需车机签名，就能读别的播放器曲目并控制播放**。
5. 平板上 BYD 硬件类（`BYDAutoManager` / `BYDAutoInstrumentDevice` 等）全部 `ClassNotFoundException`，
   `BYDAUTO_*` 权限“级别=未定义”，与车机上的 `signature(level=2)` 正好构成对照。

## 构建

- JDK 17、Android SDK 34、Gradle 8.7；零第三方依赖，全用 framework。
- 本地 `gradle assembleDebug`；推 `main` 后 Actions 自动构建并发 Release。
- CI 每次用新 debug 密钥，升级安装前需 `adb uninstall com.local.bydprobe`。

## 测试项

### ① 屏幕律动（两条通路对比）

- 「扫频音(自算)」：`AudioTrack` 播 200→2000Hz，**同一份 PCM 自算频谱**（保底，必有数据）。
- 「内置WAV(MediaPlayer)」：生成 WAV 用 `MediaPlayer` 播（走正常混音通路），再挂 `Visualizer`，
  用于区分“低延迟轨道被旁路”与“ROM 直接禁效果器”。
- 「选本地音频」/「麦克风兜底」：自己的歌，或环境声采集。
- 频柱下方常驻诊断：`FFT帧/峰 · 波形帧/峰 · 自算帧/峰` + `setEnabled` 返回值与采样率。

> 跟 App 读取别的播放器频谱仍需 `CAPTURE_AUDIO_OUTPUT` / `REMOTE_SUBMIX`（signature），普通 ADB 拿不到。

### ② ADB 到底给了什么

关键边界：**车机开 USB 调试，不会把 shell 身份自动给 App。**

- `adb shell` 是电脑端进程 `uid=2000`；App 自身仍是 `uid=10xxx`。
- 要让 App 内以 shell 身份执行，需 **Shizuku（ADB 激活）或 root**；本包只检测、未引入。
- `pm grant` 只能授普通可授权限；`BYDAUTO_*` 是 `signature` 级，普通签名 App 拒。
- **通知监听是该环境下唯一稳定可用的特权**，且用它就能读曲目 + 发媒体控制。

电脑端：

```bash
adb devices
adb shell cmd notification allow_listener com.local.bydprobe/com.local.bydprobe.ProbeListener
adb shell pm grant com.local.bydprobe android.permission.READ_LOGS
adb shell input keyevent 85
adb shell cat /sdcard/Android/data/com.local.bydprobe/files/bydprobe-noti.log
```

### ③ 仪表 / 媒体上报

枚举 `BYDAutoInstrumentDevice` 中 music/media/lyric/state/progress/source 相关方法，
并按当前 App 身份受控尝试 `sendMusicState` / `sendMusicPlaybackProgress` / `sendMusicSource` /
`setMediaState` / `setMediaInfo`，完整回显返回值或异常。

### ④ 语音控制音乐（已实测）

- 通知里的 MediaSession Token 可读「一壶老酒 / 赵运玲」，并成功下发 `play()` 把别人拉起来播。
- 第三方 App 一般不在小迪白名单，不能接管语义；但“说一句 → 自己搜索 → 控制播放”可以完全自建。
- 媒体键（`KEYCODE_MEDIA_*`）与 `cmd media_session dispatch` 可作兼容兜底。

### ⑤ ADB 桥（0.6 新增，App 内直连 adbd）

与「Shizuku/root」不同的另一条路：App 自己实现 ADB 协议客户端，连接车机本机 `adbd`
（默认 `127.0.0.1:5555`）。连接成功后，命令以 `shell`（uid=2000）身份执行，
可用于 `cmd media_session`、`input keyevent`、`am start` 等。

- 密钥**首次运行在本机随机生成 RSA-2048**（PKCS8 私钥存 `files/adb_key.pk8`），
  不内置任何固定私钥；界面展示公钥与 SHA-256 指纹，供车机授权弹窗核对。
- 预设命令均为只读查询或媒体按键/语音意图；自定义命令需手动勾选确认。
- 前提：车机开启网络 ADB 且端口可达；首次连接若弹授权框需在车机上允许。
  **USB 直连模式下 App 无法直接连**（需要 USB host 与设备发现），此时仍需电脑端 adb。
- 这是“ADB 能不能控别的音乐/小迪语音”的直接验证：`input keyevent KEYCODE_MEDIA_*`、
  `cmd media_session list-sessions`、`am start -a android.intent.action.VOICE_COMMAND`。

### ⑥ 自启动/极速模式无障碍辅助（0.6 新增）

- 默认**只采集不点击**：在设置/比亚迪类窗口记录节点树（id/text/class/clickable/checked），
  写入 `files/accessibility_dump.txt` 并在界面展示。
- 自动点击默认关闭；开启后仅在“设置/比亚迪”包名、且窗口含
  自启动/启动管理/极速模式/后台等关键词、并匹配本应用名时，点击其附近开关。
- 车机真实页面的 resource-id 与 freedom 参考实现不同（版本敏感），
  需先在车上 dump 节点，再把固定 id 回填，不写死第三方常量。

### 日志导出 / 分享

- 运行日志区提供「导出日志 / 分享日志」：导出的 txt 含设备信息、运行日志、ADB 桥结果、
  无障碍状态与节点 dump，车上测完可直接分享回传。
- 顶部「导出报告 / 分享报告」为完整结构化报告（含全部探测区块）。

## 安全说明

- 无网络请求、无上传、无第三方 SDK；ADB 仅连接用户填写的主机/端口（默认本机回环）。
- 反射仅用于只读枚举与单次受控尝试；不做注入、不改系统、不绕签名。
- ADB 密钥运行时生成、不内置；无障碍自动点击默认关闭，且有页面/关键词/应用名三重限制。
- 敏感授权仅在主动执行命令后生效，可随时在系统设置撤销。

## 下一步（待拍板）

1. 云谣的屏幕拾音灯改成「解码 PCM 自算频谱」，弃用 `Visualizer`。
2. 车内复测 `pm grant` 与 BYD 硬件类是否仍存在（决定仪表歌词是否有戏）。
3. 车上实测 0.6：网络 ADB 能否直连、媒体键/语音意图是否生效、自启动页节点结构。
4. 需要 App 内直接跑 shell 且网络 ADB 不可用时，再评估 Shizuku（先做依赖安全审查）。
