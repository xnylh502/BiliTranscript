# 升级说明

---

## v3.1.0 — 模型解压卡 99% 彻底修复 & 悬浮窗全面翻新

### 1. Cohere Transcribe 2 Nano / tar.bz2 解压卡 99% 修复

**根因定位：**
- `sherpa-onnx-cohere-transcribe-2.0-nano-int8.tar.bz2`（492 MB）解压后约 **970 MB**（`cohere-encoder.int8.onnx` 占 754 MB），在服务器 x86_64 JVM 上用纯 Java `BZip2CompressorInputStream` 实测需 **103.2 秒**，手机端耗时更长。
- 旧版 `ModelManager.extractTarBz2()` 传入空进度回调并将 UI 锁死在 `99% · 正在解压模型包…`；循环内无取消检查；下载分片缺少精确长度校验与断流检查；解压失败未删除损坏压缩包，重试会陷入无限 99% 循环。

**核心改进（`ModelManager.kt` / `ModelPicker.kt` / `MainViewModel.kt`）：**
- **免解压直链优先 + 备用整包回退**：`COHERE_2_NANO`（~910 MB）与 `FIRERED_ASR2_CTC`（~740 MB）默认走 `hf-mirror.com` / `huggingface.co` 单文件直链，免去纯 Java bzip2 解压并避免 1.45 GB 磁盘峰值；新增短超时 `probeClient`（6–10 秒），直链全部不可达时自动回退 `gh-proxy.com` / GitHub `.tar.bz2` 整包。
- **平滑可取消的真实解压进度**：用 `CountingInputStream` 按已读压缩字节单调汇报 `0%→99%`、已解出 MB、速度与 ETA；解压条改为确定性进度并区分「下载中 / 解压中」阶段；支持多流拼接（`decompressConcatenated = true`）、256 KB I/O 缓冲与协程取消检查。
- **完整性与容错**：分片禁止超写、断流提前结束立即报错重试、合并前逐段精确校验字节数、有探测长度时强制精确匹配；新增解压前可用存储空间预检、解压后 `isInstalled` 校验、Zip Slip 路径穿越防护；解压失败自动清理损坏包，直链安装成功后清理旧版残留 `.tar.bz2` / `.part*`；卡片与 Toast 直接显示失败原因（`lastError`）。
- **平滑升级**：若手机中保留有旧版字节完全一致的 `.tar.bz2`，直接走新版带进度解压，无需重下。

### 2. 桌面悬浮球与面板全面翻新

- **视觉统一**：新增原生 [`WaveSparkView`](app/src/main/java/com/example/bilitranscript/WaveSparkView.kt) 动态 8 芒声波星标；悬浮窗面板动态适配浅色 / 深色 / OLED 三套主题；移除旧版蓝青色 Drawable 残留。
- **悬浮球与通知栏（`FloatingBallService.kt`）**：支持状态栏/刘海/导航栏安全区钳制、位置记忆、闲置微透明、屏幕旋转自适应；通知栏新增**展开面板 / 查看结果 / 取消 / 关闭**动作；暴露 `isRunning` 状态流，并在抽屉、设置页、首页 `+` 菜单中实时显示运行状态并支持一键开关。
- **输入面板（`floating_panel.xml`）**：显示当前引擎徽标、剪贴板支持平台（B站/抖音/小红书/快手）一键提取卡片、粘贴/清空、错误提示条、主界面/关闭按钮及点击外部收起。
- **进度浮窗（`floating_monitor.xml`）**：动态星标 + 实时阶段 + 已耗时计时器 + 圆角进度条 + **内联取消按钮**。
- **结果面板（`floating_result.xml`）**：补齐标题/平台徽标/字数/时长/来源元信息、**纯文本 / 时间轴**切换、复制成功反馈、系统分享、**内联 TXT / SRT / MD 导出栏**（避免悬浮窗内弹出 `PopupMenu` 触发 `BadTokenException`）、自动复制偏好支持，并动态限制 `ScrollView` 高度（修复 XML `maxHeight` 对 `ScrollView` 无效的旧 Bug）。

---

## v3.0.0 — Cohere Transcribe 2.0 Nano & Agent 风格 UI 重设计

- 升级 `sherpa-onnx` 至 `2.0.4-cohere2-static`（ORT 1.32.0 + ARM KleidiAI），支持 CPU / XNNPACK / NNAPI 后端与自动回退。
- 接入 **Cohere Transcribe 2.0 Nano**（450M int8，支持 `auto` 语种与 Clean 去口水词 / Verbatim 双模式）与 **FireRedASR2 CTC**（中文方言/歌声）。
- 重设计为浅色 / 深色 / OLED 三态 Agent 风格界面、全屏抽屉、底部悬浮 Composer、纯文本/时间轴双视图与搜索高亮。
- 新增本地音视频离线转写、Room v2 时间轴持久化、Markdown/时间戳导出、GitHub Releases 应用内自更新（SHA-256 + `FileProvider`）。
- 修复人声分离拼接错位、HE-AAC 重采样、OkHttp 泄漏、`av2bv` 新算法、缓存清理等问题，补充单元测试。

---

## 当前识别模型清单

| 档位 | 模型 | 体积 | 通道策略 |
|---|---|---|---|
| 内置 | **SenseVoice Small** | 230 MB（APK 内置） | 免下载、保底回退 |
| 中档（推荐） | **Cohere Transcribe 2 Nano** | 直链 ~910 MB / 整包 492 MB | `hf-mirror` / HF 直链优先，`gh-proxy` 整包回退 |
| 轻档 | **Fun-ASR-Nano** | 252 MB | 双 ModelScope 国内镜像 |
| 中档 | **FireRedASR2 CTC** | 直链 ~740 MB / 整包 496 MB | `hf-mirror` / HF 直链优先，`gh-proxy` 整包回退 |
| 中档 | **Paraformer 三语** | 整包 ~1 GB（解压后 ~245 MB） | ModelScope 整包 + 实时解压进度 |
| 重档 | **Qwen3-ASR 0.6B** | 941 MB | ModelScope + HF/hf-mirror 分段续传 |

## 模型存储地址

- **内置模型**（SenseVoice / Silero VAD / GT-CRN）：`app/src/main/assets/models/`
- **下载模型**：`/data/data/com.example.bilitranscript/files/models/<模型id>/`

## 后续方向

- 本地 / 云端 LLM 后处理（润色 / 摘要 / 翻译）
- 说话人分离（diarization）
- 拓展更多视频平台
