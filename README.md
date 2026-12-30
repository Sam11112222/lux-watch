# Muse 手表 · OPPO Watch X2 国行版

把国行 OPPO Watch X2 变成 Muse 的手腕入口：点一下说话，Muse 的回复直接显示在手表上。还能切换到你自己部署的 AI（OpenAI 兼容 API），比如家里笔记本上跑的本地大模型。

> 本项目基于开源项目 [arvindavidson/lux-watch](https://github.com/arvindavidson/lux-watch)（Apache-2.0）改造，保留原 LICENSE 与署名；上游基于 Meta 开源的 [Muse Gadget SDK](https://github.com/facebookincubator/muse-gadget-sdk)。非官方项目，与 Meta、OPPO 无关。

## 功能

- **双后端，设置里一键切换**，主界面顶部显示当前后端：
  - **Muse 模式**：BLE 与手机 Muse 配对，点按录音、说完自动发送，回复流式显示文字；对话历史、Muse 主动消息/提醒震动、图片全屏显示、头像动画、双击实时通话。
  - **自定义 API 模式**：OpenAI 兼容接口，连接地址 / API Key / 模型名自己填；**支持 `http://` 局域网地址**（含自定义端口和路径，末尾斜杠容错），带「测试连接」；`/chat/completions` SSE 流式回复，带最近 12 条上下文，历史与 Muse 模式分开标注。内置「我的笔记本」快捷填入示例地址与模型（Key 不预置，自己填，加密存储）。
- **无语音播报**：回复只显示文字，没有 TTS 朗读；设置里也没有朗读开关/语音/语速残留。双击实时通话保留（仍有声音）。
- **国行 X2 适配**：中文界面、466×466 圆屏排版；去掉 Wear OS 专属的表盘 / Tile / 表盘小部件（国行 ColorOS Watch 用不了），国行没有的系统文字输入换成自带输入屏，滚动用触摸滑动。
- **语音转写兜底**：自定义模式录音走可配置的转写接口（默认 `{地址}/audio/transcriptions`），失败时中文提示并自动打开文字输入。
- 应用名「Muse 手表」，包名 `com.sam.musewatchx2`，minSdk 30（Android 11+）。

## 安装

**下载已编译 APK**：[apk/MuseWatchX2.apk](https://github.com/Sam11112222/lux-watch/raw/main/apk/MuseWatchX2.apk)（约 33MB，SHA256 `c567acb242d84115950595afaebe49e617c6c3cf51afa2cdcf59702527fb25f2`）。GitHub 版不预置任何 API Key，自定义 API 的 Key 请使用者自己填。

下载后用无线 ADB 安装：

1. 手表开启开发者选项 → 无线调试，记下 IP、连接端口，以及「使用配对码配对设备」的配对端口和配对码；手表与电脑连同一 Wi-Fi。
2. 电脑执行：
   ```
   adb pair <手表IP>:<配对端口> <配对码>
   adb connect <手表IP>:<连接端口>
   adb install -r MuseWatchX2.apk
   ```
3. 打开「Muse 手表」，允许麦克风、蓝牙、通知权限。

## 使用要点

- **Muse 模式**：先去 [gadgets.muse.ai](https://gadgets.muse.ai/settings/sdk-tokens) 生成 SDK token（`mgst_` 开头），填到手表上（不要发到聊天里），**填好再配对**；手机 Muse 应用打开开发者模式后完成 BLE 配对。
- **自定义 API 模式**：不用配对也能用。手表与你的 AI 服务要在同一局域网（用 http 地址时）；本地模型冷启动时第一条回复要等装载，界面会显示唤醒提示。
- 自定义模式的语音输入取决于你的服务有没有转写接口，没有就用文字输入。

## 构建

GitHub Actions 云端构建：push 到 `main` 或手动触发 `Build APK` 工作流，跑 `:gadget:test` 单测 + `:app:assembleDebug`，APK 上传为 artifact 并发布到 Release `v1.0.0`。本地构建需要 JDK 21 与 Android SDK 34：`./gradlew :gadget:test :app:assembleDebug`。

## 已知限制

- 国行 X2 真机兼容性（BLE 配对、录音、推送、图片、实时通话等）以实机测试为准；上游部分新功能在手表上测试较少。
- debug 签名包；换签名覆盖安装需先卸载。

## ☕ 支持一下 / Donate

觉得有用可以请我喝杯咖啡：https://wise.com/pay/me/augustinec105

## License

Apache-2.0，见 [LICENSE](LICENSE)。基于 [arvindavidson/lux-watch](https://github.com/arvindavidson/lux-watch) 改造，感谢原作者。
