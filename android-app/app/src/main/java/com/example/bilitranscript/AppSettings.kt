package com.example.bilitranscript

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 识别引擎选择。
 * - SENSEVOICE：内置保底 + Fun-ASR-Nano（model.onnx + tokens.txt）
 * - COHERE：Cohere Transcribe 2.0 Nano (450M, Apache-2.0, 14 语种 + 精简/逐字模式 + 自动语种)
 * - FIRERED_CTC：FireRedASR2 CTC（中英 + 20+ 方言/口音 + 歌声，极速非自回归）
 * - FIRERED_AED：FireRedASR2 AED（保留兼容自定义导入）
 * - PARAFORMER：阿里 Paraformer 工业级中文 ASR（model.int8.onnx + tokens.txt，自带标点）
 * - QWEN3：Qwen3-ASR LLM 大模型（conv_frontend + encoder + decoder + tokenizer 目录）
 * - WHISPER：旧版 Whisper 大模型（保留加载代码兼容老用户已装模型）
 */
enum class AsrEngine {
    SENSEVOICE,
    COHERE,
    FIRERED_CTC,
    FIRERED_AED,
    WHISPER,
    PARAFORMER,
    QWEN3
}

/** 推理后端选择（基于 ONNX Runtime 1.32.0）。 */
enum class InferenceProvider(val code: String, val label: String, val hint: String) {
    CPU("cpu", "CPU · KleidiAI", "ARM64 KleidiAI SIMD 加速，最稳定且兼容性最好（推荐）"),
    XNNPACK("xnnpack", "XNNPACK", "移动端专用浮点/量化推理库，部分模型速度更快；不支持时自动回落 CPU"),
    NNAPI("nnapi", "NNAPI", "系统硬件加速接口（仅老机型可选，部分设备反而更慢）");

    companion object {
        fun fromCode(code: String?): InferenceProvider =
            entries.firstOrNull { it.code == code } ?: CPU
    }
}

/** 应用外观主题模式（参考 Codex / Antigravity / link-downloader 三态设计）。 */
enum class ThemeMode(val code: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色"),
    OLED("oled", "纯黑 OLED");

    companion object {
        fun fromCode(code: String?): ThemeMode =
            entries.firstOrNull { it.code == code } ?: SYSTEM
    }
}

/** 识别语言（各离线引擎通用，Cohere 不支持粤语时自动映射为中文/自动检测） */
enum class RecognizeLanguage(val code: String, val label: String) {
    AUTO("auto", "自动检测"),
    ZH("zh", "中文"),
    EN("en", "英文"),
    JA("ja", "日文"),
    KO("ko", "韩文"),
    YUE("yue", "粤语");

    companion object {
        fun fromCode(code: String): RecognizeLanguage =
            entries.firstOrNull { it.code == code } ?: AUTO
    }
}

/**
 * 默认识别线程数：按设备 CPU 核数自适应。
 * 取 min(核数 - 1, 8)，下限 2、上限 8——留 1 核给系统/界面，多核机用满但不卡 UI。
 */
private fun defaultNumThreads(): Int =
    (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 8)

/**
 * 应用设置（不可变值对象）。
 * 全部用 SharedPreferences 持久化，零额外依赖。
 */
data class AppSettings(
    /** 当前选用的模型 id（见 ModelManager.CATALOG）。默认内置 SenseVoice，下载 Cohere 2 Nano 后自动切换。 */
    val selectedModelId: String = "sensevoice",
    /** 是否在识别前做人声分离（GT-CRN 语音增强，剥离背景噪声/BGM）。 */
    val vocalSeparation: Boolean = false,
    /**
     * VAD 智能切句（Silero，内置 643KB 模型）：识别前按语音活动切段，
     * 跳过纯音乐/静音段（避免大模型在 BGM 段产生幻觉歌词），
     * 并产出逐句时间轴（全引擎可导出 SRT）。默认开启。
     */
    val vadSegment: Boolean = true,
    /** 识别语言。默认 zh：中文视频场景占比最高，明确指定更稳。 */
    val language: String = "zh",
    /**
     * Cohere Transcribe 2.0 Nano 专属转写风格：
     * true = Clean（自动去除"呃/嗯/那个"等口水词和结巴重复，更适合文案）；
     * false = Verbatim（原声逐字保留）。
     */
    val cohereCleanMode: Boolean = true,
    /** 识别线程数。默认按设备 CPU 核数自适应。 */
    val numThreads: Int = defaultNumThreads(),
    /** 推理加速后端（cpu / xnnpack / nnapi）。 */
    val inferenceProvider: String = InferenceProvider.CPU.code,
    /** 兼容旧字段视图 */
    val useNnapi: Boolean = false,
    /** 识别完成自动复制到剪贴板 */
    val autoCopy: Boolean = false,
    /**
     * 优先用视频自带字幕（不做语音识别）。
     * 开启后：视频有现成官方/AI字幕时直接拿来用，秒出且准。
     * 关闭：始终走「下载音频 → 本地 AI 听写」。
     */
    val subtitleFirst: Boolean = true,
    /** 下载最低码率音频流（识别只需 16kHz，省流量更快、精度无损） */
    val lowBitrateAudio: Boolean = true,
    /** 自动入库历史 */
    val saveHistory: Boolean = true,
    /** 可选 B站 SESSDATA Cookie：用于获取需要登录的字幕/更高音质 */
    val sessdata: String = "",
    /** 主题模式：system / light / dark / oled */
    val themeMode: String = ThemeMode.SYSTEM.code,
    /** 启动时静默检查 GitHub 新版本 */
    val checkUpdateOnLaunch: Boolean = true,

    // 云端 API ASR 配置
    val useCloudModel: Boolean = false,
    val cloudApiUrl: String = "https://api.openai.com/v1/audio/transcriptions",
    val cloudApiKey: String = "",
    val cloudModelName: String = "whisper-1"
) {
    val resolvedProvider: InferenceProvider
        get() = when {
            inferenceProvider.isNotBlank() -> InferenceProvider.fromCode(inferenceProvider)
            useNnapi -> InferenceProvider.NNAPI
            else -> InferenceProvider.CPU
        }

    val resolvedThemeMode: ThemeMode
        get() = ThemeMode.fromCode(themeMode)
}

/**
 * 设置仓库：单一可信源，暴露 StateFlow，更新即持久化。
 */
class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings

    private fun load(): AppSettings {
        val legacyNnapi = prefs.getBoolean(KEY_NNAPI, false)
        val savedProvider = prefs.getString(KEY_INFERENCE_PROVIDER, null)
            ?: if (legacyNnapi) InferenceProvider.NNAPI.code else InferenceProvider.CPU.code

        return AppSettings(
            selectedModelId = prefs.getString(KEY_SELECTED_MODEL, "sensevoice") ?: "sensevoice",
            vocalSeparation = prefs.getBoolean(KEY_SEPARATION, false),
            vadSegment = prefs.getBoolean(KEY_VAD_SEGMENT, true),
            language = prefs.getString(KEY_LANGUAGE, "zh") ?: "zh",
            cohereCleanMode = prefs.getBoolean(KEY_COHERE_CLEAN_MODE, true),
            numThreads = prefs.getInt(KEY_THREADS, defaultNumThreads()).coerceIn(1, 8),
            inferenceProvider = savedProvider,
            useNnapi = savedProvider == InferenceProvider.NNAPI.code,
            autoCopy = prefs.getBoolean(KEY_AUTO_COPY, false),
            subtitleFirst = prefs.getBoolean(KEY_SUBTITLE_FIRST, true),
            lowBitrateAudio = prefs.getBoolean(KEY_LOW_BITRATE, true),
            saveHistory = prefs.getBoolean(KEY_SAVE_HISTORY, true),
            sessdata = prefs.getString(KEY_SESSDATA, "") ?: "",
            themeMode = prefs.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.code) ?: ThemeMode.SYSTEM.code,
            checkUpdateOnLaunch = prefs.getBoolean(KEY_CHECK_UPDATE, true),
            useCloudModel = prefs.getBoolean(KEY_USE_CLOUD_MODEL, false),
            cloudApiUrl = prefs.getString(KEY_CLOUD_API_URL, "https://api.openai.com/v1/audio/transcriptions")
                ?: "https://api.openai.com/v1/audio/transcriptions",
            cloudApiKey = prefs.getString(KEY_CLOUD_API_KEY, "") ?: "",
            cloudModelName = prefs.getString(KEY_CLOUD_MODEL_NAME, "whisper-1") ?: "whisper-1"
        )
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        val raw = transform(_settings.value)
        val next = raw.copy(useNnapi = raw.inferenceProvider == InferenceProvider.NNAPI.code)
        prefs.edit()
            .putString(KEY_SELECTED_MODEL, next.selectedModelId)
            .putBoolean(KEY_SEPARATION, next.vocalSeparation)
            .putBoolean(KEY_VAD_SEGMENT, next.vadSegment)
            .putString(KEY_LANGUAGE, next.language)
            .putBoolean(KEY_COHERE_CLEAN_MODE, next.cohereCleanMode)
            .putInt(KEY_THREADS, next.numThreads)
            .putString(KEY_INFERENCE_PROVIDER, next.inferenceProvider)
            .putBoolean(KEY_NNAPI, next.useNnapi)
            .putBoolean(KEY_AUTO_COPY, next.autoCopy)
            .putBoolean(KEY_SUBTITLE_FIRST, next.subtitleFirst)
            .putBoolean(KEY_LOW_BITRATE, next.lowBitrateAudio)
            .putBoolean(KEY_SAVE_HISTORY, next.saveHistory)
            .putString(KEY_SESSDATA, next.sessdata)
            .putString(KEY_THEME_MODE, next.themeMode)
            .putBoolean(KEY_CHECK_UPDATE, next.checkUpdateOnLaunch)
            .putBoolean(KEY_USE_CLOUD_MODEL, next.useCloudModel)
            .putString(KEY_CLOUD_API_URL, next.cloudApiUrl)
            .putString(KEY_CLOUD_API_KEY, next.cloudApiKey)
            .putString(KEY_CLOUD_MODEL_NAME, next.cloudModelName)
            .apply()
        _settings.value = next
    }

    companion object {
        private const val PREFS_NAME = "app_settings"
        private const val KEY_SELECTED_MODEL = "selected_model_id"
        private const val KEY_SEPARATION = "vocal_separation"
        private const val KEY_VAD_SEGMENT = "vad_segment"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_COHERE_CLEAN_MODE = "cohere_clean_mode"
        private const val KEY_THREADS = "num_threads"
        private const val KEY_INFERENCE_PROVIDER = "inference_provider"
        private const val KEY_NNAPI = "use_nnapi"
        private const val KEY_AUTO_COPY = "auto_copy"
        private const val KEY_SUBTITLE_FIRST = "subtitle_first"
        private const val KEY_LOW_BITRATE = "low_bitrate"
        private const val KEY_SAVE_HISTORY = "save_history"
        private const val KEY_SESSDATA = "sessdata"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_CHECK_UPDATE = "check_update_on_launch"
        private const val KEY_USE_CLOUD_MODEL = "use_cloud_model"
        private const val KEY_CLOUD_API_URL = "cloud_api_url"
        private const val KEY_CLOUD_API_KEY = "cloud_api_key"
        private const val KEY_CLOUD_MODEL_NAME = "cloud_model_name"
    }
}
