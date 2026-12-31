# 测试证据说明

本目录是从测试机 `logcat`（标签 `DoubaoWake`）或应用内部诊断日志中摘录的原始文本，以及最终 release APK 的界面截图。没有收录环境录音、豆包聊天/字幕文本、账号标识或安装器页面。最终 release 有效性的主要证据是 20–23；02–17 属于早期单唤醒版本的回归记录，不能当作最终双唤醒词 APK 的回归。

| 文件 | 内容 / 条件 |
|---|---|
| `01-kws-selftest.txt` | 早期 debug 包内 `KwsSelfTest`：TTS WAV 直接喂入 KwsEngine，不经麦克风（单唤醒词版本） |
| `02-screenoff-wake-log-early-debug.txt` | 早期 debug 版本熄屏唤醒（启用 MIUI 权限前）；用于佐证 FSI 路径 |
| `03-launcher-wake-log.txt` | 早期 debug：桌面在前台时声学唤醒 → 通话 |
| `04-launcher-hangup-recovery-log.txt` | 紧接 03：挂断后恢复 `LISTENING` |
| `05-screenoff-wake-log.txt` | 早期 debug：熄屏声学唤醒 → 通话 |
| `06-screenoff-hangup-recovery-log.txt` | 紧接 05：挂断后恢复 |
| `07-simulated-boot-recovery-log.txt` | 早期单唤醒版本：`am force-stop` 后显式投递 `BOOT_COMPLETED` 的模拟开机恢复（不是完整真实重启） |
| `08-simulated-boot-wake-log.txt` | 紧接 07，模拟开机后重新开启无障碍的声学唤醒（历史版本） |
| `09-simulated-boot-hangup-recovery-log.txt` | 紧接 08：挂断恢复（历史版本） |
| `10-mic-health-test.txt` | 用 UID AppOps 静音麦克风：`LISTENING → MIC_BLOCKED → LISTENING` |
| `11-charging-only-test.txt` | 充电状态模拟下的暂停/恢复记录 |
| `12-release-acoustic-observation.txt` | 早期单唤醒 release 的外部媒体播放唤醒观察记录 |
| `13-real-reboot-recovery-log.txt` | 早期单唤醒 release 的真实整机重启恢复（USB ADB 保持连接） |
| `14-real-reboot-acoustic-wake-log.txt` | 紧接 13：重启并授权麦克风后的声学唤醒 |
| `15-real-reboot-hangup-recovery-log.txt` | 紧接 14：挂断后恢复 |
| `17-continuous-exit-log.txt` | 早期 debug：连续问答中语音退出匹配、点击挂断并恢复 |
| `20-dual-wake-diagnostics.log` | 最终双唤醒词 debug 诊断日志的**截取段**（只保留 22:29–22:48，删去应用私有诊断文件中更早的单唤醒开发会话）：含双关键词自测、无语音手势测试、真人“你好豆包”和测试 WAV 的 `CALL` 流程；不含聊天或字幕文本 |
| `21-dual-wake-excerpt.txt` | 从 20 摘出的关键行：`VOICE_INPUT` 全链路、调试版 `CALL` 唤醒、阈值修改和手动挂断后的恢复 |
| `22-release-dual-test-log.txt` | 最终 release 的 `logcat -d -s DoubaoWake` **截取段**（只保留 22:57:04–22:58:15，进程 18021）：包含“你好豆包”成功全链路；文件结束前没有新的 `KWS_HIT`（22:58:53 实时检查时同样没有，对应首次“豆包豆包”未命中） |
| `23-release-call-exit-retry-log.txt` | 最终 release 之后的 `CALL`/退出复测；**含两次通话**。见下方说明 |
| `23-release-call-exit-retry-excerpt.txt` | 23 中第一次通话（`gen=103`，23:01:35–23:01:44）的关键行：`KWS_HIT CALL` → `IN_CALL` → `BYE_PHRASE_MATCHED` → `BYE_HANGUP_CLICKED` → 恢复 `LISTENING` |

## 需要特别说明的边界

- **02–17 是历史证据。** 它们来自早期单唤醒版本，保留用于证明对应功能曾在真机通过；最终双唤醒词 release 没有再跑熄屏、整机重启、物理充放电或系统电话等项目，不能把历史证据读成最终 APK 的回归结果。
- **最终真人测试使用的阈值是 0.35。** 日志有 `THRESHOLD_SAVED 0.35000002`（22:47:14）；源码默认阈值是 0.40。两者不同来自测试时在界面上的手动调整。收尾时已在手机上把阈值调回 0.40，并用 WAV 复核能进入通话（见 `../TESTING.md` 第 3 节）；该补充核验未另存独立日志。
- **20 与 22 已经是裁剪后的片段。** 20 不再包含 08 点起的早期单唤醒开发会话；22 不再混入同一 logcat 缓冲区中更早的调试版进程 15793 记录，只保留最终 release 进程 18021 从 22:57:04 起的记录。完整的逐行记录不随公开证据分发。release 的“你好豆包”流程没有 `IN_CALL`。
- **23 的第一次通话作为自动退出证据。** 23:01:35 `KWS_HIT keyword=CALL`，随后进入通话；23:01:41 `BYE_PHRASE_MATCHED` → `BYE_HANGUP_CLICKED`，23:01:44 回到 `LISTENING`。用户也确认说“豆包退出”后回到监听。
- **23 的第二次通话不作为自动退出证据。** 23:02:04 还发生一次 `KWS_HIT keyword=CALL`；它于 23:02:37 `CALL_UI_LEFT` 结束，但全程没有 `BYE_PHRASE_MATCHED` 或 `BYE_HANGUP_CLICKED`。日志只能证明通话界面关闭，无法区分是手动挂断还是豆包界面自身退出。`23-release-call-exit-retry-excerpt.txt` 只摘录第一次通话。
- 语音退出日志只记录 `BYE_PHRASE_MATCHED` 等事件，不记录命中的字幕文本；因此证据里没有用户对话内容。
- 测试日志均为应用状态机事件；截图只保留 `../screenshots/release-listening.png`（最终双唤醒词界面）。早期单唤醒/模式单选界面的截图已删除，避免与最终实现对不上。
