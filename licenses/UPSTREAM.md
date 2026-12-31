# 上游来源与修改说明

## GPTWake

- 仓库：https://github.com/suddenBook/GPTWake
- 引入提交：`2e31652be39b1751a6a75eac3027716b7d5286b1`（`v1.1.0`）
- 许可证：Apache License 2.0；原 `LICENSE` 完整保留在仓库根目录，全文见 `licenses/Apache-2.0.txt`。
- 直接复用/改写的核心：
  - `KwsEngine.java`：保留 sherpa-onnx 关键词识别实现与模型参数；移除日本语引擎和测量计数。
  - `AudioProbe.java`：保留 16 kHz 单声道 `VOICE_RECOGNITION` 采集、80 ms 帧、预分配缓冲、启停与释放逻辑；简化统计日志。
  - `AudioStateMonitor.java`：保留 `AudioManager` 模式 + 录音配置的组合监测思路。
  - `WakeWordTokenizer.java`：保留本地汉字/英文到模型 token 的转换；移除日本语分支。
  - `WakeController` 的“单线程串行状态机、先释放麦克风再唤起、结束防抖重建流”设计思想。
  - KWS 资产：`app/src/main/assets/kws/` 下模型、词表、`empty_keywords.txt`。
  - sherpa-onnx API jar 与 `arm64-v8a` 原生库；另有少量 Kotlin 标准库运行时。
- 移除内容：日本语 VAD/ASR、Compose UI、遥测/测量/TrialLog/PowerLogger、ChatGPT 专用启动器。

## 参考项目（未复制代码）

- `sallaixu/doubao-helper`：参考了本地语音唤醒 + 无障碍辅助豆包的方向；DoubaoWake 未复制其源码，且不使用它较宽的无障碍权限范围。
- `SimonWang911/doubao-call-launchers` / `luorome31/quick_doubao` 的公开 README：用于交叉确认“豆包通话入口需点击、不能直接启动”的结论；未复制实现。

## 官方豆包 APK

- 仅从测试机拉取官方 `com.larus.nova` 16.3.0 APK，用 `aapt2` 只读检查导出组件与 Intent 过滤条件；未修改、未反编译重打包、未随交付物分发该 APK。
- 官方 App 的图标、名称与账户功能保持原样，DoubaoWake 不提供或替代这些功能。
