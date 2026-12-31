# DoubaoWake（豆包唤醒）

GitHub：[one2end/DoubaoWake](https://github.com/one2end/DoubaoWake) · [v1.0.0 下载](https://github.com/one2end/DoubaoWake/releases/tag/v1.0.0)

把闲置 Android 手机变成豆包语音助手：本地离线同时监听两个唤醒词，直接唤起官方豆包 App。无需 Root，不修改豆包 APK，应用自身不申请网络权限。

| 默认唤醒词 | 行为 |
|---|---|
| **豆包豆包** | 释放本应用麦克风 → 打开豆包“实时通话” → 连续多轮问答；说“豆包退出”或“豆包，再见”自动结束并恢复监听 |
| **你好豆包** | 不进入通话 → 打开豆包聊天并切到输入栏“按住说话” → “滴”提示音 → 自动按住约 6 秒，说出问题后松开发送 → 等待豆包回答 → 恢复监听 |

两个唤醒词同时生效，可在界面中分别自定义。**“你好豆包”的一问一答不走实时通话，也不使用豆包底部的“录音转文字”功能。**

**版本：v1.0.0** · **最低系统：Android 12（API 31）** · **架构：arm64-v8a**

![DoubaoWake 最终界面：正在监听双唤醒词](docs/screenshots/release-listening.png)

## 已验证的环境

| 项目 | 环境 |
|---|---|
| 手机 | Redmi K60 Pro（`23013RK75C` / `mondrian`） |
| 系统 | Android 15（API 35），HyperOS / MIUI `V816` |
| 豆包 | 官方 `com.larus.nova`，`16.3.0`（versionCode `16030040`） |
| 测试方式 | 已登录的测试机；USB ADB；无安全锁屏（无 PIN/图案/密码） |
| 最终构建 | `dist/DoubaoWake-1.0.0-release.apk`，17,501,270 字节，v3 签名 |

完整测试记录与原始日志摘录见 [docs/TESTING.md](docs/TESTING.md)，简明上手步骤见 [docs/USAGE.md](docs/USAGE.md)。

## 使用要点（重要）

- **“你好豆包”只负责一问一答。** 听到“滴”后请在约 6 秒内说完问题；本应用自动松开“按住说话”并让豆包发送。它不会打开通话，也不会点“录音转文字”。
- **一问一答结束后不会立刻恢复监听。** 松手发送后约 2.5 秒才会重建本地 KWS；本次实测从松手到 `KWS_READY` 约 2.7 秒。此期间播放的是豆包自己的回答，本应用没有在听唤醒词，恢复时也没有提示音。请在本次回答出现后再等几秒，或下拉通知栏确认显示“正在监听”，再说下一个唤醒词。若在恢复前说“豆包豆包”，这一声不会被识别。
- **“豆包豆包”可以连续问答。** 进入通话后直接提问即可。结束通话时可在豆包里手动点挂断，也可以在“连续问答：语音退出与自动返回”开启时说“豆包退出”或“豆包，再见”；挂断后约 1.5 秒防抖并重建 KWS。
- **固定 6 秒长按。** 豆包 16.3.0 没有可被第三方直接调用的语音输入 Intent，只有输入栏的按住说话界面。本应用用无障碍手势按住约 6000 ms；太长的问题请改用“豆包豆包”的连续问答。
- 两个唤醒词都建议 4–6 个音节，不能设为同一个词；保存后立即重建本地识别流。
- 阈值默认 0.40，可在 0.20–0.70 之间调整；越低越灵敏。本次最终 release 的真人测试用的是手机上手动调过的 **0.35**，不是默认值。

## 功能

- **本地离线双唤醒词**：复用 GPTWake 的 sherpa-onnx Zipformer2 KeywordSpotter、录音循环与拼音/音素分词；默认“豆包豆包”（`@CALL`）与“你好豆包”（`@VOICE_INPUT`）同时加载，支持自定义中文/英文唤醒词。
- **连续问答自动进入通话**：释放本应用麦克风后，通过高优先级全屏通知 + 可回退的后台启动拉起豆包，并用无障碍服务点击豆包自己的“打电话”入口。
- **连续问答语音退出**：通话中自动打开豆包字幕，仅在内存中匹配**用户侧**字幕中的“豆包退出 / 豆包，再见”，然后点击官方挂断按钮。可在界面中关闭。
- **一问一答直接语音输入**：打开豆包聊天，切到输入栏的“按住说话”，发出提示音，自动按住 6 秒后松手发送，不进入通话、不读聊天内容、不读字幕。
- **通话检测与自动恢复**：识别豆包实时通话通知（`call_channel` / `realtime_call_group`）并用通话界面辅助确认；挂断后重建 `AudioRecord` 与 KWS 流。
- **系统电话让路**：检测系统通话/通信模式与外部 `VOICE_COMMUNICATION` 录音，自动暂停；结束后恢复。
- **麦克风健康保护**：被系统静音或收回权限时进入 `MIC_BLOCKED` 并释放录音，不再假装“正在监听”。
- **后台与省电**：可选“仅充电时监听”；监听期间不持有常亮/持续唤醒锁，只在唤起交接时短暂持有最长 25 秒的 partial wake lock。
- **误唤醒控制**：默认阈值 0.40 + 接受一次唤醒后 5 秒不应期；阈值越低越灵敏。
- **界面**：开始/停止监听、两个链路测试按钮、权限检查、两个唤醒词、灵敏度、充电开关、连续问答语音退出开关、运行状态和本地诊断日志。
- **隐私**：不保存、不上传环境录音；不保存聊天内容；只在上述语音退出场景内存中读取用户侧通话字幕；`AndroidManifest.xml` **没有** `INTERNET` 权限。

## 入口实现说明（为什么用无障碍）

1. 豆包 16.3.0 的“实时通话”快捷设置磁贴是导出服务，用户手动添加并点击后可进入通话；但 `RealtimeCallActivity` 与 `RealtimeCallGateActivity` 都是 `exported=false`，ADB 直接启动会得到 `SecurityException: not exported`，普通第三方 App 也不能替用户添加别家的磁贴。
2. 未发现并验证豆包 16.3.0 存在可被第三方直接调用、进入实时通话或直接开始语音输入的 Deep Link / 导出 Activity。豆包聊天输入栏的“按住说话”只是一个需要按住、松手才发送的界面。
3. 因此本应用的自动路径是：
   - **连续问答**：全屏通知/后台启动豆包主入口 → 无障碍服务点击豆包自己的“打电话”按钮 → 识别通话界面。
   - **一问一答**：后台启动豆包聊天 → 无障碍服务切到“按住说话” → 播放提示音 → `dispatchGesture` 按住约 6 秒并松手。
4. 如果豆包把“打电话”按钮、语音输入控件或字幕的资源 ID 改掉，无障碍适配可能需要更新；规则集中在 `DoubaoAccessibilityService.java`。

## 连续问答语音退出

界面卡片“连续问答语音退出”中的开关 **“连续问答：语音退出与自动返回”** 默认开启，仅影响“豆包豆包”进入的实时通话：

- 开启后，本应用在通话页打开豆包字幕，只读取通话界面里**用户侧**字幕节点（`com.larus.nova:id/content`），去掉标点与空格后匹配“豆包退出”或“豆包再见”。匹配后点击豆包自己的挂断按钮；挂断并确认通话结束后恢复监听。
- 不会把豆包的助手侧字幕当作退出指令；不依赖语义理解，不保存字幕内容，不向日志写入字幕文本，也不上传。
- 关闭后不会打开或读取字幕，也不会自动挂断；请手动点豆包通话页的红色挂断按钮结束。
- 语音退出依赖豆包字幕能识别你的话。环境嘈杂、字幕延迟、没有显示字幕或豆包改版时，说出退出语可能不会生效；此时手动挂断即可。

“一问一答”不使用此开关，也不进入通话或读取字幕。

## 安装与校验

- 从 [GitHub Release v1.0.0](https://github.com/one2end/DoubaoWake/releases/tag/v1.0.0) 下载：
  - `DoubaoWake-1.0.0-release.apk`（17,501,270 字节）
  - `DoubaoWake-1.0.0-source.zip`（完整源码、测试与文档）
  - `SHA256SUMS.txt`
- 发布 APK 的 SHA-256：`F5BF0B11285B05D7F3ECCE6CB9688159429E8EFB61D4B5A4303556254CC559F7`
- 签名证书 SHA-256：`60c43de0b5d156f556b274b3b12eb1fa702fb3f6c844d8e693788b0fafb9c573`（本地测试密钥）
- `SHA256SUMS.txt` 列出 release APK 与源码包的哈希。debug 测试包不随 Release 分发；可用源码和 `build.ps1 -Variant debug` 自行构建（含 ADB 测试入口，不建议日常使用）。

```powershell
Get-FileHash .\dist\DoubaoWake-1.0.0-release.apk -Algorithm SHA256
```

小米/Redmi 首次安装可能走“未知来源 / 增强防护 / 开发者未验证”的侧载流程，按系统界面允许来源并完成安装授权即可，不是 APK 损坏。

**签名说明**：公开源码包不包含本次测试签名的私钥（`signing/*.jks`）。`build.ps1` 在找不到密钥时会生成新的本地密钥，因此自行构建的 APK 与本次发布的 APK 签名不同，不能覆盖安装本次 APK；更新本次 APK 请使用同一发布者签名（或先卸载旧版）。本应用未上架 Google Play。

## 首次设置

1. 打开“豆包唤醒”，从上到下完成“运行准备”清单。
2. **麦克风**、**通知**：按系统弹窗允许。
3. **通知使用权**：开启“豆包唤醒 · 通话状态”。只用它识别豆包实时通话通知的开始/结束。
4. **无障碍服务**：开启“豆包唤醒 · 通话入口操作”。它只在官方豆包内：连续问答时点击“打电话”、确认通话、匹配用户侧字幕并点击挂断；一问一答时打开聊天、点击语音输入并模拟按住“按住说话”。需要允许无障碍手势。
5. **显示在其他应用的上层**：允许，用于后台拉起豆包和开机恢复。
6. **全屏通知**：Android 14+ 建议开启，用于熄屏时拉起唤起页。
7. **小米：后台弹出 / 锁屏显示**：在“应用信息 → 权限管理 → 其他权限”中把“后台弹出界面”和“锁屏显示”都设为“始终允许”。这是 Redmi 上从桌面前台可靠唤起的关键。
8. **自启动 / 省电**：Redmi 建议允许自启动，并把省电策略设为“无限制”。
9. 如果“通知使用权/无障碍服务”已授权却显示“请重新开关”，到对应设置页关闭再重新开启该服务一次。
10. 点“开始监听”。状态变为“正在监听”（通知栏显示“豆包唤醒 · 正在监听”）即就绪。首次加载模型约 0.5–1 秒。

更详细的分步说明（含小米路径）见 [docs/USAGE.md](docs/USAGE.md)。

## 使用

- **“你好豆包”**：提示音后说出问题；约 6 秒自动松开发送；豆包在聊天中回答；随后恢复监听。全程不进入通话。
- **“豆包豆包”**：进入实时通话后连续对话；说“豆包退出”或“豆包，再见”，或手动挂断，之后自动恢复监听。
- **测试按钮**：“测试连续问答”和“测试一问一答”会跳过唤醒词识别，分别直接触发两条链路；它们会实际操作豆包，不是只检查界面。测试按钮只在监听中可用。
- **修改唤醒词**：在“唤醒词”卡片分别修改后点“保存两个唤醒词”。两个词不能相同；保存时如果正在监听会立即重建识别流。
- **灵敏度**：拖动阈值（0.20–0.70）。越低越灵敏；误唤醒多时调高，叫了没反应时调低。接受一次唤醒后 5 秒内不再接受新的唤醒。
- **仅充电时监听**：打开后，未接电源则释放麦克风并显示“等待充电”；接通后自动恢复。
- **诊断日志**：显示最近事件与错误，可复制/清空；只包含状态与错误，不含音频或聊天内容。

## 锁屏与安全

- 本应用**不绕过系统锁屏验证**。若手机设置了 PIN/图案/密码，熄屏唤醒时系统会要求本人在机上解锁；未解锁不会继续自动操作豆包。
- 应用使用系统标准的 `requestDismissKeyguard`，不会尝试猜密码、关闭安全锁屏或使用 Root/隐藏 API。
- 本次真机测试设备**没有安全锁屏**，所以“安全锁屏下必须本人解锁”的路径未在真机完整验证。
- 不要在“最近任务”里上滑清除豆包唤醒；在 MIUI 上这会把前台服务一起清掉，系统也可能关闭其无障碍授权。需要停止时请用应用内“停止监听”或通知里的“停止监听”。

## 隐私

- 本地 KWS 只把内存中的 PCM 帧送进本地模型；不保存环境录音，不上传。
- 连续问答和一问一答由官方豆包自己使用麦克风；本应用在唤起前已释放自己的 `AudioRecord`，通话或一问一答期间不占用麦克风。
- 一问一答不读取豆包聊天消息、回答或字幕；只查询控件资源 ID、切换语音输入并使用手势。
- 连续问答仅在“语音退出”开关开启时读取用户侧通话字幕做内存匹配；助手侧字幕不用于匹配退出语；字幕不写入日志、不落盘、不上传。
- 应用清单没有 `INTERNET` 权限。通知监听服务只判断是否为豆包的实时通话通知，不保存通知正文。
- 诊断日志保存在应用私有目录，有长度上限，界面可清空。

## 源码结构

```text
app/src/main/java/com/desmond/doubowake/
├── KwsEngine.java                  # 本地 KWS（多行关键词、每行标签）
├── AudioProbe.java                 # 16 kHz 录音循环
├── WakeWordTokenizer.java          # 本地拼音/音素分词
├── AudioStateMonitor.java          # 系统电话/通信录音检测
├── WakeController.java             # 状态机：连续问答通话 / 一问一答直接语音输入
├── WakeService.java                # 麦克风前台服务与通知
├── WakeLauncher.java / WakeActivity.java  # 唤起页、FSI、解锁请求
├── DoubaoAccessibilityService.java # 豆包内：点“打电话”、手势语音输入、匹配用户侧字幕
├── DoubaoNotificationListener.java # 读取豆包实时通话通知状态
├── CallStateMonitor.java           # 通知 + 无障碍双信号合并
├── MainActivity.java               # 原生 View 界面
├── WakeStore.java / Cfg.java / L.java / PermissionState.java / PowerState.java
└── ...
app/src/main/assets/kws/            # KWS 模型与词表
app/src/main/jniLibs/arm64-v8a/     # sherpa-onnx / onnxruntime 原生库
app/libs/                           # sherpa-onnx classes jar、kotlin-stdlib
app/src/debug/                      # 仅 debug 包：DebugReceiver、KwsSelfTest、测试 WAV
```

`DebugReceiver`、`KwsSelfTest`、`wake_test.wav` **不会进入 release APK**。release 的构建脚本会断言调试类与测试 WAV 不存在。

## 构建

构建脚本是自包含的 `aapt2 + javac + d8 + zipalign + apksigner` 流水线，不依赖 Gradle/网络。需要：

- JDK 17
- API 31 的 `android.jar`（manifest 的 minSdk/targetSdk 为 31）
- Android build-tools（含 `aapt2`、`d8`、`zipalign`、`apksigner`）

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1 -Variant release `
  -JdkHome "C:\path\to\jdk-17" `
  -AndroidJar "C:\path\to\android-sdk\platforms\android-31\android.jar" `
  -BuildTools "C:\path\to\android-sdk\build-tools\34.0.0"
```

不传参数时，脚本会尝试 `JAVA_HOME` / `ANDROID_HOME` 以及本次交付环境的本地工具链回退路径。首次构建若没有 `signing/doubowake-release.jks`，脚本会生成一把本地测试密钥。

debug 包额外带 `DebugReceiver`（仅用于 ADB 测试）：

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1 -Variant debug
adb push .\dist\DoubaoWake-1.0.0-debug.apk /sdcard/Download/
# am broadcast -a com.desmond.doubowake.DEBUG -n com.desmond.doubowake/.DebugReceiver --es cmd <state|start|stop|wake|wake_voice|play|selftest|bye_on|bye_off|speak|synth>
```

- `wake`：测试连续问答链路；`wake_voice`：测试一问一答链路；两者都跳过唤醒词识别。
- `play`：通过手机扬声器回放 debug 测试 WAV；`selftest`：直接把 WAV 喂给 KWS（仅 debug）。
- release 包没有 `DebugReceiver`。

## 验证摘要

| 测试 | 结果 |
|---|---|
| 双唤醒词本地识别流 | 通过：debug 自测命中 `CALL`（610 ms，22 帧），两行关键词均成功加载 |
| “你好豆包”真人测试（debug） | 通过：`KWS_HIT VOICE_INPUT` → 滴声 → 按住 6 秒 → 松手发送 → 恢复监听；无 `IN_CALL` |
| “你好豆包”真人测试（最终 release） | 通过：提示音、自动按住/松开发送、看到豆包回答并恢复监听；无通话 |
| “豆包豆包”声学测试（debug 与 release 构建） | 通过：命中 `CALL` → 无障碍点击“打电话” → `IN_CALL` |
| “豆包豆包 → 豆包退出”真人测试（最终 release） | 通过：同一构建下重试，`KWS_HIT CALL` → `IN_CALL` → `BYE_PHRASE_MATCHED` → `BYE_HANGUP_CLICKED` → 恢复监听 |
| 一次早期尝试 | 一问一答成功之后立即说“豆包豆包”时，日志窗口内没有 KWS 命中；等到达监听状态后重试成功。可能为发声时机/音量/发音，未进一步定位 |
| 旧版（单唤醒词）连续问答、语音退出、熄屏、重启、充电与麦克风健康 | 通过，详见测试报告；最终双唤醒词 release 未重复做整机重启测试 |

完整时间线、阈值说明、早期单唤醒版本的回归记录以及未验证项见 [docs/TESTING.md](docs/TESTING.md)。本次最终 release 真人测试使用手机上的阈值 0.35；收尾时已在手机上还原为默认 0.40，并用测试音频复核“豆包豆包”仍能进入通话。

### 未验证 / 不作保证

- **安全锁屏（PIN/图案/密码）**下的完整“本人解锁后继续”路径未真机验证。
- 只实测了 Redmi K60 Pro / Android 15 / 豆包 16.3.0；其他品牌、Android 版本和豆包版本未验证。
- 唤醒主要用 TTS WAV 声学闭环、离线喂入和少量真人语音验证；**没有做远场、噪声、口音或误唤醒率统计**。
- 自定义唤醒词和不同阈值只做了功能验证，未做完整命中率测试。最终 release 真人测试的阈值是 0.35。
- 一问一答固定按住 6000 ms，超过 6 秒的问题会被截断；它也不适合需要多轮追问的场景，请用连续问答。
- 语音退出依赖豆包字幕；环境噪声、字幕延迟或豆包改版可能导致退出语不被识别；关闭开关后不会自动化退出。
- 未测量多小时续航、发热和长稳；KWS 持续运行仍有 CPU 开销。
- 网络、登录和豆包回答质量由官方 App 决定；豆包更新界面/资源 ID 可能导致无障碍适配失效。
- `adb install -r` 更新后，MIUI 可能临时清掉无障碍授权，需要重新开启；通过 ADB 直接授予的麦克风权限可能在重启后被回收，通过系统权限弹窗授权则重启后保留。

## 许可证与上游

- 根目录 [LICENSE](LICENSE) 与 `licenses/GPTWake-LICENSE.txt` 保留 GPTWake 的许可证文本；本项目按 Apache License 2.0 分发，完整文本见 [licenses/Apache-2.0.txt](licenses/Apache-2.0.txt)。
- 致谢与修改说明见 [NOTICE](NOTICE)、[licenses/UPSTREAM.md](licenses/UPSTREAM.md)。

```text
基于 https://github.com/suddenBook/GPTWake（Apache-2.0）开发
参考思路：https://github.com/sallaixu/doubao-helper（仅参考其无障碍/本地唤醒方向，未复制其代码）
```

本应用不是豆包官方产品；不修改豆包 APK，不绕过登录，不绕过系统锁屏，不调用付费 API。
