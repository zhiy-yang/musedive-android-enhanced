# MuseDive for Android — Enhanced Edition (`v0.1.2-patched3`)

[English Summary](#english-summary) · [下载 APK](#下载与安装) · [改进对比](#为什么用增强版相比原版的优势) · [新增工具列表](#新增与增强的-muse-工具) · [荣耀保活指南](#安装后必做的两步设置荣耀--国产机) · [从源码编译](#从源码编译)

> **致谢与来源声明 / Attribution**
>
> 本项目是基于开源项目 **[notef-neighbor/musedive-android](https://github.com/notef-neighbor/musedive-android)**（原作者 **notef**，标签 `v0.1.2`，commit `a22d3f5f`）的增强分支，底层协议翻译自 Meta 官方开源的 **[Muse Gadget SDK](https://github.com/facebookincubator/muse-gadget-sdk)**（commit `6a1630e`）。
>
> - 本项目完整保留原项目的 **Apache License 2.0** 许可与版权声明（见 [LICENSE](LICENSE)、[NOTICE](NOTICE)、[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)）。
> - **100% 协议兼容**：未修改 Noise XX 握手、配对文件格式或 Android Keystore 密钥存储方式；原有 12 个基础工具（`camera.capture`、`phone.screen`、`phone.tap`、`phone.type`、`phone.key`、`phone.swipe`、`phone.open`、`phone.home`、`phone.back`、`phone.run`、`device.health`、`device.guide`）的必填参数与超时完全保持向后兼容。

---

## 下载与安装

- **Release 发布页**：[Releases · `v0.1.2-patched3`](https://github.com/zhiy-yang/musedive-android-enhanced/releases/tag/v0.1.2-patched3)
- **直接下载预编译 APK**：[`MuseDive-0.1.2-patched3.apk`](https://github.com/zhiy-yang/musedive-android-enhanced/releases/download/v0.1.2-patched3/MuseDive-0.1.2-patched3.apk)
- **SHA-256 校验值**：`ab7f8b9cc07143313943ba3a4367e83d73f9fc4b5e758bda082632b1b1ed21e6`（见 [`releases/SHA256SUMS.txt`](releases/SHA256SUMS.txt)）
- **系统要求**：Android 8.0+（API 26）；截图与 OCR 需要 Android 11+；盲输/读取微信输入框 IME 文本需要 Android 13+。
- **隐私与安全**：APK 构建中已将 `isDebuggable` 设为 `false`，并屏蔽 Muse 操作 MuseDive 自身设置页；仓库内**不包含**任何签名私钥（`*.keystore`）、本地配置或配对文件。

> **关于覆盖安装**：若你此前安装的是上游原版 `notef-neighbor/musedive-android` Release APK 或使用其他签名密钥编译的包，首次切换到本版需先卸载旧版并重新配对；之后本仓库的后续版本若签名一致即可直接覆盖安装。若你使用的是本分支同签名密钥编译的 `0.1.2-patched2`，则可直接覆盖安装、免重新配对且不丢微信/抖音登录态。

---

## 为什么用增强版？相比原版的优势

| 维度 | 原版 (`v0.1.2`) | 增强版 (`v0.1.2-patched3`) |
|---|---|---|
| **无 Google Play 服务 (GMS)** | 扫码配对依赖 GMS，国产机无法扫码 | 内置 **CameraX + ZXing 离线扫码**，内置 **ML Kit 离线中英文 OCR**，完全不依赖 GMS |
| **后台保活与荣耀兼容性** | 易被国产 ROM（荣耀 MagicOS 等）杀后台 | 前台服务持有 `PARTIAL_WAKE_LOCK` + 低延迟 `WifiLock`、`AlarmManager` 定时拉起、开机/更新自启、双 30s 看门狗、荣耀自启动快捷入口 |
| **屏幕常亮与远程唤醒** | 需靠点屏幕防息屏（容易误触），黑屏无法远程唤醒 | `PowerManager.WakeLock`（`dim`/`bright`）+ 1×1 透明 `FLAG_KEEP_SCREEN_ON` 无障碍悬浮层；新增 `phone.wake` 一键亮屏（可选滑动解锁） |
| **消息响应速度** | 只能周期性巡查截图看消息 | **微信 / 抖音通知监听 + 1.2s 合并去重主动推送**（复用现有 `DAEMON` 聊天通道），来消息秒推秒回 |
| **连接稳定性与状态感知** | 断线状态不透明，VPN 切换易假死 | OkHttp `pingInterval` 缩至 15s、检测 `TRANSPORT_VPN` 切换防抖重连；60s 心跳上传 `gadget-data/android-status.json`；低电量/VPN 断开自动告警 |
| **截图速度与上下文占用** | 固定 768px JPEG，上传慢、占上下文 | 支持 `compact`（480px/0.45）、`webp`、`crop` 裁剪、`diff_only=true`（无变化返回 `unchanged=true` 不传图，局部变化只裁变化区域） |
| **微信发消息防踩坑** | 盲输时无法确认草稿，易把旧草稿和新消息拼在一起发出 | 新增 `phone.input_state` 查询、`phone.clear_input` 一键清空（支持微信盲输）、`phone.send_message` 一站式“查/清草稿 → 输入 → 发送 → 三重验证” |
| **多任务并发控制** | 巡查与手动操作容易撞车打字 | 新增独占命令锁 `phone.lock`（支持 TTL 自动过期、等待、抢占） |
| **微信无障碍盲区读取** | 微信隐藏无障碍树，只能靠人工或云端看图 | 内置离线中英文 OCR（dp 坐标 + 标题栏/消息区/输入区猜测）自动融合该应用最近 5 条通知 |
| **文件互传与直达跳转** | 传图换头像繁琐，需手动进聊天 | `phone.save_image` 直存相册（支持单次/分片/URL），`phone.upload_media` 回传相册图片；`phone.clipboard` 读写剪贴板；`phone.open_page` 复用通知直达微信群聊/抖音私信 |
| **排障能力** | 详情页仅保留简单命令名与耗时 | 本地持久化操作日志 `operation_log.jsonl`（最多 500 条，记录时间、点击坐标、输入摘要并自动脱敏密码与 base64），详情页可查可清空 |

---

## 改进明细

### 基础补丁 (`0.1.2-patched2`)
1. **离线二维码扫描**：用 `CameraX + ZXing` 替换依赖 GMS 的 Google Code Scanner（`QrPairing.kt`）。
2. **手势防卡死**：为 `GestureDriver.dispatch` 增加 10s 硬超时，避免无回调导致命令队列死锁。
3. **隐藏无障碍树盲输**：为 `PlanExecutor` / `TypeCommand` 增加基于 Android 13+ 无障碍 IME 的 `imeCommitBlind`。
4. **安全加固**：`debug` 构建类型设置 `isDebuggable = false`，并阻止 Muse 操作 MuseDive 自身设置界面。

### 13 项核心增强 (`0.1.2-patched3`)
1. **前台保活 + 开机自启 + 被杀自动拉起**：`BootAndReviveReceiver` / `InternalReviveReceiver` + `AlarmManager` 定时拉起 + `PARTIAL_WAKE_LOCK` + 低延迟 `WifiLock` + 无障碍与通知监听双 30s 看门狗 + 荣耀后台快捷跳转。
2. **WakeLock 屏幕常亮**：`ScreenKeeper` 同步驱动 `PowerManager.WakeLock` 与 1×1 透明 `FLAG_KEEP_SCREEN_ON` 悬浮层（荣耀 MagicOS 更稳），支持 `dim`/`bright` 与远程开关。
3. **通知监听与主动推送**：`MuseNotificationListener` 捕获微信/抖音（及自定义包名）通知并解析群名与 `[N条] 发送人: 内容`，由 `NotificationPusher` 合并去重后经现有 `POST /chat/stream`（`DAEMON` 通道）主动推送并上传 `gadget-data/android-notifications.json`。
4. **断线重连 + 心跳上报**：缩短 OkHttp 心跳至 15s，监听 `TRANSPORT_VPN` 切换防抖重连；每 60s（及亮熄屏/充放电/VPN 变动时）上传电量、充电状态、前台应用、亮熄屏、锁屏、WakeLock、VPN、重连次数等至 `gadget-data/android-status.json`；低电量（≤15% 未充电）与 VPN 断开自动告警（15 分钟冷却）。
5. **远程一键唤醒屏幕**：`WakeActivity`（`setTurnScreenOn` / `setShowWhenLocked`）+ 唤醒 WakeLock，支持可选开启常亮与非安全锁屏滑动解锁。
6. **快速小图 / 裁剪 / 差异截图**：`Screenshotter` 支持 `compact`、`max_side`、`quality`、`webp`、`crop` 与块级 `diff_only`。
7. **输入框状态查询**：按“无障碍焦点节点 → Android 13+ IME `getSurroundingText` → 无障碍可编辑节点 → 底部 OCR”顺序读取当前输入框内容与是否为空。
8. **一键清空 + 发送并验证**：`phone.clear_input`、`phone.type(clear=true)` 支持微信盲输清空；`phone.send_message` 自动清草稿、输入、发送并结合“输入框已空 / 界面变化 / 消息上屏（含 OCR）”给出 `sent_verified` 与置信度。
9. **独占命令锁**：`CommandLock` 支持 `acquire` / `renew` / `release` / `status`、`wait_s` 等待、`force=true` 抢占与 TTL 自动过期。
10. **离线中文 OCR + 通知融合**：集成 `com.google.mlkit:text-recognition-chinese:16.0.1`（免 GMS），输出 dp 坐标与区域猜测并附带该应用最近 5 条通知；`phone.screen` 默认 `ocr="auto"` 自动兜底。
11. **相册文件互传**：`phone.save_image`（Base64 / 最大 20MB 分片 / URL 直下）写入 `Pictures/MuseDive`（`MediaStore`）；`phone.upload_media` 列出或上传相册图片至 VM `gadget-data/`。
12. **剪贴板读写与直达指定页面/群聊**：`phone.clipboard`（含 Android 10+ 透明 Activity 焦点桥接读取）；`phone.open_page` 支持按 `chat` / `notification_id` 复用通知 `PendingIntent` 直达聊天，或按 `uri` / `package` / `activity` / `action` 跳转。
13. **持久化操作日志**：`PersistentOperationLog` 写入 `filesDir/operation_log.jsonl`（保留最近 500 条，自动脱敏密码与 `data_base64`），支持在详情页查看/清空及通过 `phone.logs` 检索。

---

## 新增与增强的 Muse 工具

所有工具通过现有 `commands_v2` 动态注册，Muse 重连后读取 `device.guide` 即可自动掌握：

| 工具名 | 说明 |
|---|---|
| `phone.wakelock` | 开关或查询 WakeLock 屏幕常亮（`enabled`, `mode`: `dim`/`bright`） |
| `phone.wake` | 远程点亮黑屏（可选 `keep_on`, `unlock_swipe`） |
| `phone.notifications` | 查询、查看状态栏活跃通知、清空或配置监听包名与主动推送（`list` / `active` / `clear` / `config`） |
| `phone.input_state` | 查询当前输入框文字与是否为空（支持 `a11y` / `ime` / `ocr`） |
| `phone.clear_input` | 一键清空输入框（支持微信盲输） |
| `phone.send_message` | 一站式安全发消息：聚焦 → 查/清草稿 → 输入 → 发送 → 校验送达 |
| `phone.lock` | 独占命令锁（`acquire` / `renew` / `release` / `status`） |
| `phone.ocr` | 运行内置离线中英文 OCR 并融合最近通知 |
| `phone.save_image` | 保存图片至手机相册 `Pictures/MuseDive`（单次 / 分片 / URL） |
| `phone.upload_media` | 列出手机相册或回传指定图片到 VM `gadget-data/` |
| `phone.clipboard` | 读写手机剪贴板（`read` / `write`） |
| `phone.open_page` | 按 `chat`、`notification_id`、`uri`、`package`、`activity`、`action` 直达指定页面或群聊 |
| `phone.logs` | 查询或清空手机端持久化操作日志 |
| `phone.screen`（增强） | 新增 `compact`、`max_side`、`quality`、`format="webp"`、`crop`、`diff_only`、`ocr` |
| `camera.capture`（增强） | 新增 `max_side`、`format="webp"`、`crop`、`diff_only` |
| `device.health`（增强） | 新增电量、充电、温度、前台应用、亮熄屏、锁屏、WakeLock、VPN、网络类型、重连次数、锁状态等字段 |

---

## 安装后必做的两步设置（荣耀 / 国产机）

1. **开启通知访问**（用于微信/抖音秒推与直达群聊）：
   打开 MuseDive → **Details / 详情** → 点击 **Open notification access**，启用 **MuseDive Message Listener**。
2. **后台保活与自启动**：
   打开 MuseDive → **Details / 详情** → 点击 **Honor / battery keep-alive**，关闭应用启动自动管理，手动开启**允许自启动、允许后台活动、允许关联启动**，并确认已忽略电池优化。

---

## 从源码编译

环境要求：JDK 17+，Android SDK（`platform android-36` + `build-tools 36.0.0`）。在仓库根目录配置 `local.properties`（`sdk.dir=...`）或设置 `ANDROID_HOME` 后执行：

```sh
./gradlew :core:test
./gradlew :app:assembleDebug
```

输出 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。若根目录未放置自定义 `musedive-signing.keystore`，Gradle 会自动回退使用本机默认 debug keystore，开箱即编。

---

## English Summary

**MuseDive for Android — Enhanced Edition** builds upon **[notef-neighbor/musedive-android](https://github.com/notef-neighbor/musedive-android)** (`v0.1.2`, Apache-2.0) and Meta's **[Muse Gadget SDK](https://github.com/facebookincubator/muse-gadget-sdk)** (Apache-2.0) while keeping the Noise XX wire protocol, pairing format, and all 12 baseline tools **100% compatible**.

**Key Highlights:**
- **Zero Google Play Services**: Offline `CameraX + ZXing` QR scanner and bundled `ML Kit` Chinese+Latin OCR (`com.google.mlkit:text-recognition-chinese:16.0.1`).
- **Rock-solid Keep-Alive**: Foreground service with `PARTIAL_WAKE_LOCK` + low-latency `WifiLock`, boot/update receiver, `AlarmManager` revive, dual 30s watchdogs, and Honor MagicOS startup shortcut.
- **Instant Messaging & Telemetry**: `NotificationListenerService` pushes WeChat/Douyin message previews over the existing `DAEMON` chat channel; VPN-aware reconnection + 60s heartbeat telemetry (`gadget-data/android-status.json`) + low-battery/VPN-drop alerts.
- **Faster & Safer Control**: Compact/WebP/crop/diff-only screenshots, remote `WakeLock` & `phone.wake`, `phone.input_state`, `phone.clear_input` (works in WeChat blind IME mode), atomic `phone.send_message` with delivery verification, exclusive `phone.lock`, gallery file transfer (`phone.save_image` / `phone.upload_media`), clipboard bridge (`phone.clipboard`), direct chat jump via notification `PendingIntent` (`phone.open_page`), and persistent redacted operation logs (`phone.logs`).

Download the ready-to-install APK from [GitHub Releases (`v0.1.2-patched3`)](https://github.com/zhiy-yang/musedive-android-enhanced/releases/tag/v0.1.2-patched3): [`MuseDive-0.1.2-patched3.apk`](https://github.com/zhiy-yang/musedive-android-enhanced/releases/download/v0.1.2-patched3/MuseDive-0.1.2-patched3.apk) (SHA-256: `ab7f8b9cc07143313943ba3a4367e83d73f9fc4b5e758bda082632b1b1ed21e6`, also in [`releases/SHA256SUMS.txt`](releases/SHA256SUMS.txt)).

---

## License

Licensed under the **Apache License, Version 2.0** ([LICENSE](LICENSE)). Original Android project by [notef-neighbor/musedive-android](https://github.com/notef-neighbor/musedive-android); protocol portions translated from [facebookincubator/muse-gadget-sdk](https://github.com/facebookincubator/muse-gadget-sdk). See [NOTICE](NOTICE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
