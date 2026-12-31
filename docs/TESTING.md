# DoubaoWake 测试报告

测试日期：2026-12-31（Asia/Shanghai）  
测试人：DoubaoWake 开发过程（AI 编码代理执行；用户协助真人语音测试与系统授权）

最终发布 APK 是 `dist/DoubaoWake-1.0.0-release.apk`，SHA-256 `F5BF0B11285B05D7F3ECCE6CB9688159429E8EFB61D4B5A4303556254CC559F7`。本报告把**最终双唤醒词 release 的实测**与**早期单唤醒版本的回归**分开记录，避免混淆；最终 APK 没有再做早期版本的全部回归项。

## 1. 测试环境与产物

| 项目 | 值 |
|---|---|
| 手机 | Redmi K60 Pro，型号 `23013RK75C`，代号 `mondrian` |
| 系统 | Android 15（API 35），HyperOS / MIUI `V816` |
| 豆包 | `com.larus.nova`，`16.3.0`（versionCode `16030040`），已登录 |
| 锁屏 | 未设置 PIN/图案/密码的安全锁屏 |
| ADB | Windows `platform-tools`，最终会话使用 USB 序列号 `6f7d8469` |
| 构建 | JDK 17.0.20.1、aapt2 2.19、Android build-tools 34.0.0；compileSdk/targetSdk 31，minSdk 31 |
| 最终 release | 17,501,270 字节，SHA-256 `F5BF0B11285B05D7F3ECCE6CB9688159429E8EFB61D4B5A4303556254CC559F7` |
| 最终 debug | 17,931,417 字节，SHA-256 `EF2E42AFD209F2D5527A5F6DC6FF249C1B2CFE4636B7D330AF17FE1035172052` |
| 最终真人测试阈值 | **0.35**（测试中在界面把阈值从默认 0.40 调低；日志 `THRESHOLD_SAVED 0.35000002`） |

安装和测试时的状态：最终 release 覆盖安装后重新授权并启动监听；`dumpsys notification` 显示“豆包唤醒 · 正在监听”。最终复测的真人语音包括“你好豆包”（debug 和 release）、“豆包豆包”和“豆包退出”（release）。测试按用户要求不保存环境录音，日志不含字幕或聊天文本。

> **声学测试说明**：debug 的桌面/熄屏等早期回归使用 TTS WAV 回放形成声学闭环；“豆包豆包”的 debug 与 release 也做过 TTS WAV 声学验证；最终双唤醒词的一问一答和 release 连续问答退出由真人在手机旁说出。未做远场、噪声环境、口音或误唤醒率统计。

## 2. 最终双唤醒词实现验收

最终实现的行为：

- 本地 KWS 同时加载两行关键词：`d òu b āo d òu b āo @CALL` 与 `n ǐ h ǎo d òu b āo @VOICE_INPUT`。
- `CALL` → 打开豆包并进入实时通话；`VOICE_INPUT` → 打开豆包聊天、切到输入栏“按住说话”、滴声提示、自动按住约 6 秒、松手发送，然后恢复监听。
- `VOICE_INPUT` 流程全程不进入通话、不读取字幕或聊天消息，也不点“录音转文字”。

### 2.1 双关键词加载与离线自测

- debug 诊断显示流创建成功：`KWS_STREAM_NEW custom="d òu b āo d òu b āo :1.5 #0.4 @CALL\nn ǐ h ǎo d òu b āo :1.5 #0.4 @VOICE_INPUT"`。
- 离线 `KwsSelfTest` 加载同一双行关键词，把测试 WAV 直接喂入模型：
  - `SELFTEST_HIT keyword=CALL atFrame=22 elapsedMs=610`
  - `SELFTEST_RESULT hit=true keyword=CALL atFrame=22 frames=22 elapsedMs=611 callPhrase=豆包豆包 voicePhrase=你好豆包 threshold=0.4`
- 结果：**通过**。该自测只证明双关键词配置和“豆包豆包”模型路径可用，不覆盖“你好豆包”的 WAV 离线命中率。

### 2.2 “你好豆包”：debug 真人实测

证据：`docs/test-evidence/20-dual-wake-diagnostics.log`、`21-dual-wake-excerpt.txt`。

| 时间 | 日志 | 含义 |
|---|---|---|
| 22:44:49.164 | `KWS_HIT keyword=VOICE_INPUT` | 真人说出“你好豆包”，命中第二个关键词 |
| 22:44:51.100 | `ONESHOT_VOICE_ALREADY_HOLD_MODE` | 豆包输入栏已是“按住说话”模式 |
| 22:44:51.153 | `ONESHOT_VOICE_READY beep=true holdMs=6000` | 发出提示音，准备长按 |
| 22:44:51.465 | `ONESHOT_VOICE_HOLD_BEGIN durationMs=6000` | 无障碍手势开始按住 |
| 22:44:57.479 | `ONESHOT_VOICE_HOLD_RELEASED settleMs=2500` | 松手，豆包发送；等待答案 |
| 22:44:59.985 | `ONESHOT_VOICE_END reason=voice_input_done` | 通知控制器恢复 |
| 22:45:00.161 | `KWS_READY` | 本地监听恢复 |

- 用户确认“听到滴声，问题已发送并看到豆包回答”。
- 整个流程没有 `IN_CALL`，也没有调用通话入口或字幕匹配。**结果：通过。**
- 22:44:59.985 与 22:44:59.990 会出现两行相同的 `ONESHOT_VOICE_END`；控制器只处理一次，状态机未出现异常。这是已知的重复诊断日志，不影响功能，本次没有为此改动已验证的最终 APK。

### 2.3 “你好豆包”：最终 release 真人实测

证据：`docs/test-evidence/22-release-dual-test-log.txt`（最终 release 进程 18021 的记录）。

| 时间 | 日志 |
|---|---|
| 22:57:04.837 | `KWS_HIT keyword=VOICE_INPUT` |
| 22:57:07.007 | `ONESHOT_VOICE_ALREADY_HOLD_MODE` |
| 22:57:07.051 | `ONESHOT_VOICE_READY beep=true holdMs=6000` |
| 22:57:07.355 | `ONESHOT_VOICE_HOLD_BEGIN durationMs=6000` |
| 22:57:13.362 | `ONESHOT_VOICE_HOLD_RELEASED settleMs=2500` |
| 22:57:15.867 | `ONESHOT_VOICE_END reason=voice_input_done` |
| 22:57:16.038 | `STATE REACQUIRING -> LISTENING` / `KWS_READY` |

- 用户确认“听到滴声，问题已发送并看到豆包回答”。最终 release 进程 18021 在这段流程中没有 `IN_CALL`，从释放到恢复监听约 2.7 秒（22:57:13.362 → 22:57:16.038）。**结果：通过。**
- `22-release-dual-test-log.txt` 是随后从同一 `logcat -d -s DoubaoWake` 缓冲区裁出的最终 release 片段：只保留进程 18021 从 22:57:04 起的记录，更早的调试版（进程 15793）记录已删除。

### 2.4 “豆包豆包”与语音退出

**debug 声学测试**（evidence 20/21）：22:47:13.772 播放 TTS WAV 后 `KWS_HIT keyword=CALL`；22:47:13.848 `CALL_LAUNCH_BEGIN`；22:47:15.840 `A11Y_CALL_CLICK result=true`；22:47:16.299 `LAUNCHING -> IN_CALL`，`launchLatencyMs=2443`。随后手动挂断，22:48:38 回到监听。

**最终 release 真人测试**（evidence 23）：

| 时间 | 日志 |
|---|---|
| 23:01:35.256 | `KWS_HIT keyword=CALL`（真人“豆包豆包”） |
| 23:01:35.322 | `CALL_LAUNCH_BEGIN gen=103 keyword=CALL` |
| 23:01:36.826 | `A11Y_CALL_CLICK result=true` |
| 23:01:37.155 | `STATE LAUNCHING -> IN_CALL`，`launchLatencyMs=1831` |
| 23:01:37.568 | `CALL_BYE_SUBTITLE_ALREADY_ON` |
| 23:01:41.210 | `BYE_PHRASE_MATCHED` |
| 23:01:41.229 | `BYE_HANGUP_CLICKED` |
| 23:01:42.682 | `CALL_ENDED_DEBOUNCE ms=1500`，进入 `WAITING_RESUME` |
| 23:01:44.320 | `STATE REACQUIRING -> LISTENING`；紧接着 `KWS_READY` |

- 用户确认“对手机说‘豆包豆包’进入了通话，说‘豆包退出’后回到监听”。**结果：通过（在同一构建、同一 0.35 阈值下重试成功）。**
- 日志中的 `BYE_PHRASE_MATCHED` 没有记录字幕原文；日志只保留事件。

**需要保留的失败观察**：在 22:57:04 的最终 release 一问一答成功之后，用户第一次尝试“豆包豆包/退出”时反馈失败。22:58:53 检查 `22-release-dual-test-log.txt`：22:57:16.038 `KWS_READY` 已恢复监听，但到 22:58:53 都没有任何新的 `KWS_HIT`，通知标题是“正在监听”，前台为豆包聊天页。随后用外部媒体播放测试 WAV 可命中 `CALL` 并进入通话，手动挂断后恢复到监听；用户于 23:01 再次说“豆包豆包”、23:01 说“豆包退出”，**成功**并产生上表日志。  
因此：首次失败不是“CALL 在双关键词流里完全失效”（同一 release 随后成功），但仅凭日志不能确认是发声时机、音量、发音还是恢复瞬间的采集问题；日志能确认的是那次没有识别到关键词。一问一答后约 2.7 秒才恢复监听，且恢复时没有提示音，因此使用说明已要求在下一次唤醒前确认“正在监听”。

**关于 evidence 23 中的第二次通话**：同一 `logcat` 文件在 23:02:04.672 还有第二次 `KWS_HIT keyword=CALL`，通话在 23:02:37.896 `CALL_UI_LEFT` 结束；这段时间内**没有** `BYE_PHRASE_MATCHED`/`BYE_HANGUP_CLICKED`。它可能是手动挂断或豆包界面退出，日志无法区分；因此只有第一次通话（23:01:35–23:01:44）用作“豆包退出”自动挂断证据。`23-release-call-exit-retry-excerpt.txt` 只摘录第一次通话。

**“豆包，再见”**：早期调试版的连续问答通话中真人说过“豆包，再见”，能匹配退出；最终双唤醒词 release 未单独再测“豆包，再见”。两个短语共用去标点/空格的匹配逻辑。**最终 release 未单独验证“豆包，再见”。**

### 2.5 “一问一答”与“连续问答”不会互相串线

- debug 的一问一答全流程、最终 release 的一问一答全流程均未出现 `IN_CALL`、`CALL_LAUNCH_BEGIN` 或字幕匹配。
- debug 的 `CALL` 与最终 release 的 `CALL` 均出现 `A11Y_CALL_CLICK`、`IN_CALL`，没有出现 `ONESHOT_VOICE_HOLD_BEGIN`。
- 两条流程共用同一个 KWS 和控制器；控制器在 `acceptWake` 里按 KWS 返回的标签设置本次 `launchMode`。测试中无串线。

## 3. 最终 release APK 检查

对 `dist/DoubaoWake-1.0.0-release.apk` 的检查结果：

| 检查 | 结果 |
|---|---|
| 签名 | `apksigner verify --verbose --print-certs`：`Verifies`；APK Signature Scheme v3 有效（RSA-2048，1 个签名者） |
| 证书 SHA-256 | `60c43de0b5d156f556b274b3b12eb1fa702fb3f6c844d8e693788b0fafb9c573` |
| 包名/版本 | `com.desmond.doubowake`，versionCode `1`，versionName `1.0.0` |
| SDK / 架构 | minSdk 31、targetSdk 31；`arm64-v8a` |
| 原生库 | 4 个：`libonnxruntime.so`、`libsherpa-onnx-c-api.so`、`libsherpa-onnx-cxx-api.so`、`libsherpa-onnx-jni.so` |
| KWS 资产 | `assets/kws/` 下 8 个条目；`assets/licenses/` 下 6 个条目 |
| 调试内容 | release DEX 不含 `DebugReceiver`、`KwsSelfTest`；APK 不含 `wake_test` 资源 |
| 网络权限 | `aapt2 dump permissions` 显示 8 个权限，**没有 `INTERNET`** |
| 无障碍配置 | `packageNames="com.larus.nova"`、`canRetrieveWindowContent=true`、`canPerformGestures=true` |
| 文件大小 / SHA-256 | 17,501,270 字节 / `F5BF0B11285B05D7F3ECCE6CB9688159429E8EFB61D4B5A4303556254CC559F7` |

调试版 SHA-256：`EF2E42AFD209F2D5527A5F6DC6FF249C1B2CFE4636B7D330AF17FE1035172052`。调试版仅用于测试，不用于日常使用。

**收尾补充核验（阈值还原）**：测试结束后，在手机界面上把阈值从 0.35 调回默认 0.40（界面显示“阈值 0.40”）。随后用同一测试 WAV 播放“豆包豆包”，前台进入 `com.larus.nova/com.larus.voicecall.impl.ui.RealtimeCallActivity`，通知变为“豆包唤醒 · 通话中 · 已释放麦克风”；手动挂断后通知回到“豆包唤醒 · 正在监听”。这次补充核验只做了手机界面/系统状态观察，没有另存独立的 tag 日志；本次最终真人语音测试的成功记录仍对应阈值 0.35。

## 4. 早期单唤醒版本回归（历史证据）

以下项目是在双唤醒词改造**之前**的单唤醒版本（早期 release/debug）上做的。它们证明对应逻辑有过真机通过记录，但**不等于最终 APK 已重新跑过这些测试**。

| 项目 | 结果与证据 |
|---|---|
| 单关键词离线自测 | 通过：`SELFTEST_HIT`，约 674 ms（22 帧）；evidence 01（双关键词自测见 2.1） |
| 桌面前台 + 声学 TTS 回放唤醒 | 通过：`KWS_HIT` → `MIC_RELEASE_DONE ownConfigPresent=false` → 无障碍点击“打电话” → `CALL_ACTIVE`；evidence 03 |
| 熄屏 + 声学唤醒 | 通过：FSI 点亮屏幕并进入通话；evidence 05、12 |
| 模拟开机广播 | 通过：`am force-stop` 后显式投递 `BOOT_COMPLETED`，`BootReceiver` 启动服务并恢复 KWS/通知监听；evidence 07–09。注意 `force-stop` 会清掉 MIUI 的无障碍启用项，重开后声学唤醒通过 |
| 真实整机重启 | 通过（早期单唤醒 **release**，USB ADB 保持连接）：重启后前台服务/KWS 恢复；ADB 直接授予的麦克风权限会被 MIUI 回收，改用系统权限弹窗授权后重试通过。evidence 13–15。**最终双唤醒 release 未再次执行整机重启。** |
| 连续问答真人退出 | 早期 debug 真人覆盖“豆包退出”和“豆包，再见”；evidence 17 留存了 `BYE_PHRASE_MATCHED` → `BYE_HANGUP_CLICKED` → 恢复链路（日志不记录短语文本）。最终 release 的“豆包退出”见 2.4；最终 release 的“豆包，再见”未单独复测 |
| 挂断后恢复监听 | 通过：通知撤销后 1.5 秒防抖 + 重建采集/KWS；evidence 04、06、09、17、23 |
| 仅充电时监听 | 通过（系统命令模拟充电，不是物理拔插）：拔电释放麦克风、接通恢复；evidence 11 |
| 麦克风健康保护 | 通过：AppOps 静音后 `LISTENING -> MIC_BLOCKED` 并释放录音，恢复后重听；evidence 10 |

更早的测试记录中“一问一答（通话实现）”已被最终设计替换：最终的一问一答不经过通话，因此原来基于通话字幕的自动返回测试不再适用，相关旧证据文件已从交付物中删除。

## 5. 未验证 / 限制

- 最终双唤醒 release 未再次做**真实整机重启**，也未在最终构建上重做熄屏、物理充放电、真实蜂窝来电等项目；这些只保留早期单唤醒版本的回归证据。
- 安全锁屏（PIN/图案/密码）下“本人解锁后继续”的完整路径未在真机验证（测试机没有安全锁）。应用不绕过锁屏。
- 未做真实蜂窝电话呼入让路测试；相关逻辑代码保留。
- 没有远场、噪声、不同口音、不同手机或不同音量的唤醒率/误唤醒率统计；没有统计“你好豆包”的 TTS 离线命中率。
- 自定义唤醒词和不同阈值只做了功能验证；最终 release 真人测试使用 0.35（代码默认 0.40）。
- 一问一答固定按住 6000 ms，超过 6 秒的问题会被截断；没有自适应停止。它不支持多轮追问，需用连续问答。
- 一问一答后约 2.7 秒才恢复监听且没有提示音；如果在恢复前说下一个唤醒词，会漏识别。
- 语音退出依赖豆包 16.3.0 的字幕/界面资源 ID；噪声、字幕延迟或豆包改版可能导致不命中。最终 release 只复测了“豆包退出”，没有单独复测“豆包，再见”。
- 除了 Redmi K60 Pro / Android 15 / 豆包 16.3.0 外，其他设备/系统/豆包版本未逐一验证。
- 未测数小时续航、发热和长稳；KWS 持续运行仍有 CPU 开销。
- 没有对双唤醒词的误唤醒率、远场识别率作保证；不知道豆包服务器/账号侧的网络质量会怎样影响实时通话和语音输入。

## 6. 复现与清理

- 构建：`powershell -ExecutionPolicy Bypass -File .\build.ps1 -Variant release`（或 `-Variant debug`）。构建后检查签名：`apksigner verify --verbose --print-certs dist\DoubaoWake-1.0.0-release.apk`。
- debug 控制：`adb shell am broadcast -a com.desmond.doubowake.DEBUG -n com.desmond.doubowake/.DebugReceiver --es cmd <state|start|stop|wake|wake_voice|play|selftest|bye_on|bye_off|speak|synth>`。
- 日志标签：`adb logcat -s DoubaoWake`。release 的诊断日志可用“复制”按钮导出，debug 可用 `run-as` 读取。
- 最终测试后手机已清理 `/sdcard/Music/doubowake_*.wav`、`/sdcard/dbw_*` 和 `/sdcard/Download/DoubaoWake`；屏幕超时恢复为 30000、自动旋转恢复为 1、`user_rotation=0`；阈值从 0.35 调回 0.40。最终 release 保留安装并处于监听状态。
- 本目录中的测试日志均为 `DoubaoWake` 标签或应用诊断事件摘录；没有环境录音、豆包聊天字幕文本、账号信息或安装器界面转储。
