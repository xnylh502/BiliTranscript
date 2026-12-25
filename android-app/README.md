# 文案绫波 — Android 端说明

基于 **sherpa-onnx 2.0.4（ORT 1.32 + ARM KleidiAI）** 的完全离线语音识别 Android 应用，支持 B站 / 抖音 / 小红书 / 快手链接及本地音视频文件提取文案。

> 详细版本演进与下载/提取/悬浮窗优化说明见 **[UPGRADE.md](UPGRADE.md)**。

## 核心能力（v3.1.0）

- **多平台与本地文件**：支持 B站（BV/AV/`b23.tv`）、抖音、小红书、快手分享链接及本地音视频离线转写
- **模型引擎库**：内置 SenseVoice Small（保底），可选下载/导入 Cohere Transcribe 2 Nano、FireRedASR2 CTC、Fun-ASR-Nano、Paraformer 三语、Qwen3-ASR 0.6B（直链免解压优先，`.tar.bz2` 整包自动回退）
- **可靠下载与解压**：分段并发与断点续传、精确字节校验、损坏压缩包自动清理、真实 0%→99% 解压进度/速率/ETA、随时可取消与磁盘空间预检
- **新版桌面悬浮球**：自适应浅色 / 深色 / OLED 三态主题、`WaveSparkView` 动态星标、剪贴板链接一键提取、进度内联取消、纯文本/时间轴切换、TXT / SRT / Markdown 内联导出，并与主界面开关状态实时同步
- **人声增强与时间轴**：内置 GT-CRN 去 BGM + Silero VAD 智能切句，全引擎支持导出 SRT 与 Markdown
- **应用内更新与历史记录**：Room v2 时间轴持久化、搜索/收藏/重提、GitHub Releases 静默检查更新

## 环境与信息

- **包名**: `com.example.bilitranscript`
- **当前版本**: `3.1.0` (`versionCode = 12`)
- **最低系统**: Android 7.0 (`minSdk = 24`) / `compileSdk = 36` / `targetSdk = 36`
- **APK 路径**: `app/build/outputs/apk/debug/app-debug.apk`

## 构建与测试

```bash
# 1. 在仓库根目录拉取内置模型（SenseVoice + Silero VAD + GT-CRN）
bash scripts/setup-models.sh

# 2. 运行单元测试并编译 Debug APK
cd android-app
./gradlew testDebugUnitTest assembleDebug
```

## 目录速览

```
app/src/main/java/com/example/bilitranscript/
├── MainActivity.kt          # 单 Activity + 抽屉导航 + 悬浮球开关联动
├── HomeScreen.kt            # 欢迎态 / 分步执行 / 双视图工作台 / Composer
├── ModelManager.kt          # 直链优先下载 + 备用整包回退 + 带进度可取消解压
├── ModelPicker.kt           # 模型引擎库卡片（下载/解压进度、错误原因、导入/删除）
├── FloatingBallService.kt   # 新版主题自适应悬浮球服务
├── WaveSparkView.kt         # 原生 8 芒声波星标 View（与 Compose WaveSpark 一致）
├── TranscriptionPipeline.kt # 主界面与悬浮球共享管线
├── SpeechRecognizer.kt      # sherpa-onnx 2.0.4 离线推理 + 云端 API
└── ...
```
