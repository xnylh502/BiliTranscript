package com.example.bilitranscript

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import kotlin.math.roundToInt

/** 手机端侧硬件画像（用于精准评估模型 × 推理引擎的适配性与最优线程）。 */
data class DeviceProfile(
    val cpuCores: Int,
    val isArm64: Boolean,
    val primaryAbi: String,
    val totalRamMb: Long,
    val availRamMb: Long,
    val socLabel: String,
    val sdkInt: Int
) {
    val totalRamGb: Double get() = totalRamMb / 1024.0
    val isHighRam: Boolean get() = totalRamMb >= 7_500L
    val isLowRam: Boolean get() = totalRamMb in 1L..4_500L
    val supportsKleidiAi: Boolean get() = isArm64

    val summary: String
        get() = buildString {
            append(socLabel.ifBlank { primaryAbi })
            append(" · ${cpuCores}核")
            if (totalRamMb > 0) append(" · ${"%.0f".format(totalRamGb)}GB RAM")
            if (supportsKleidiAi) append(" · ARM64 KleidiAI")
        }
}

object DeviceProfiler {
    fun probe(context: Context): DeviceProfile {
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val abis = Build.SUPPORTED_ABIS ?: emptyArray()
        val primaryAbi = abis.firstOrNull().orEmpty().ifBlank { "arm64-v8a" }
        val isArm64 = abis.any { it.contains("arm64", ignoreCase = true) }

        var totalMb = 8192L
        var availMb = 3072L
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            totalMb = mi.totalMem / (1024L * 1024L)
            availMb = mi.availMem / (1024L * 1024L)
        }

        val soc = buildString {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val m = Build.SOC_MANUFACTURER.orEmpty().trim()
                val mod = Build.SOC_MODEL.orEmpty().trim()
                if (m.isNotBlank() && !m.equals("unknown", true)) append(m)
                if (mod.isNotBlank() && !mod.equals("unknown", true)) {
                    if (isNotEmpty()) append(' ')
                    append(mod)
                }
            }
            if (isEmpty()) {
                val hw = Build.HARDWARE.orEmpty().trim()
                if (hw.isNotBlank() && !hw.equals("unknown", true)) append(hw)
            }
        }.ifBlank { Build.MODEL.orEmpty().ifBlank { "Android" } }

        return DeviceProfile(
            cpuCores = cores,
            isArm64 = isArm64,
            primaryAbi = primaryAbi,
            totalRamMb = totalMb,
            availRamMb = availMb,
            socLabel = soc,
            sdkInt = Build.VERSION.SDK_INT
        )
    }
}

/**
 * 本机实测性能记录仓（记录每个「模型 × 推理引擎」组合的真实 RTF = 识别耗时 / 音频时长）。
 * 越用越准：当某组合在本机有实测数据时，智能搭配顾问会自动用真实测速校准推荐排名。
 */
class BenchmarkStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("asr_benchmarks", Context.MODE_PRIVATE)

    private fun key(modelId: String, engineId: String): String = "rtf|${modelId}|${engineId}"

    fun recordRtf(modelId: String, engineId: String, audioDurationSec: Int, elapsedMs: Long) {
        if (audioDurationSec < 3 || elapsedMs < 200L) return
        val rtf = (elapsedMs / 1000.0f) / audioDurationSec.toFloat()
        if (rtf !in 0.005f..10f) return
        val k = key(modelId, engineId)
        val prev = prefs.getFloat(k, -1f)
        // 指数滑动平均，平滑不同视频语速差异
        val next = if (prev > 0f) prev * 0.6f + rtf * 0.4f else rtf
        prefs.edit().putFloat(k, next).apply()
    }

    fun getMeasuredRtf(modelId: String, engineId: String): Float? {
        val v = prefs.getFloat(key(modelId, engineId), -1f)
        return if (v > 0f) v else null
    }

    fun snapshotAll(): Map<Pair<String, String>, Float> {
        val out = mutableMapOf<Pair<String, String>, Float>()
        prefs.all.forEach { (k, v) ->
            if (k.startsWith("rtf|") && v is Float && v > 0f) {
                val parts = k.split('|')
                if (parts.size == 3) out[parts[1] to parts[2]] = v
            }
        }
        return out
    }
}

/** 模型 × 推理引擎兼容性分级。 */
enum class PairingCompatibility(val label: String) {
    PERFECT("完美适配"),
    GOOD("兼容可用"),
    LIMITED("受限/谨慎"),
    INCOMPATIBLE("不兼容")
}

/** 单组「模型 × 推理引擎」的多维评估结果。 */
data class PairingEvaluation(
    val model: AsrModelSpec,
    val engine: InferenceEngineSpec,
    val compatibility: PairingCompatibility,
    val speedScore: Int,
    val performanceScore: Int,
    val comfortScore: Int,
    val estimatedRtf: Float,
    val isMeasured: Boolean,
    val estimatedPeakRamMb: Int,
    val recommendedThreads: Int,
    val recommendedVad: Boolean,
    val recommendedVocalSep: Boolean,
    val recommendedCohereClean: Boolean,
    val headline: String,
    val reasons: List<String>
) {
    val canApplyDirectly: Boolean
        get() = compatibility != PairingCompatibility.INCOMPATIBLE && engine.isDirectlyExecutable

    /** 1 分钟音频的预计耗时文本（例如 "约 5 秒"）。 */
    val minuteEstimateText: String
        get() {
            val sec = (estimatedRtf * 60f).roundToInt().coerceAtLeast(1)
            return if (sec < 60) "1分钟音频约 ${sec}秒" else "1分钟音频约 ${sec / 60}分${sec % 60}秒"
        }
}

/** 右侧栏推荐搭配顾问的完整分析报告。 */
data class PairingAdvisorReport(
    val device: DeviceProfile,
    val installedModelCount: Int,
    val availableEngineCount: Int,
    val fastest: PairingEvaluation?,
    val bestPerformance: PairingEvaluation?,
    val mostComfortable: PairingEvaluation?,
    val matrix: List<PairingEvaluation>,
    val smartTip: String
)

/**
 * 复杂多维适配度与推荐搭配引擎（纯函数核心，便于单测验证）：
 *  - 根据本机已下载模型 × 已拥有推理引擎 × 手机真实硬件画像 × 历史实测 RTF
 *  - 计算每一组搭配的兼容性、速度分、综合性能分、识别舒适度分、峰值内存与最佳线程配置
 *  - 动态生成「最快速度 / 最强综合性能 / 识别最舒服」三套一键应用方案
 */
object PairingAdvisor {

    fun evaluate(
        installedModels: List<AsrModelSpec>,
        engines: List<InferenceEngineSpec>,
        device: DeviceProfile,
        measuredRtfs: Map<Pair<String, String>, Float> = emptyMap()
    ): PairingAdvisorReport {
        val matrix = mutableListOf<PairingEvaluation>()
        for (model in installedModels) {
            for (engine in engines) {
                matrix += evaluatePair(model, engine, device, measuredRtfs[model.id to engine.id])
            }
        }

        val sorted = matrix.sortedWith(
            compareBy<PairingEvaluation> { it.compatibility.ordinal }
                .thenByDescending { it.canApplyDirectly }
                .thenByDescending { it.performanceScore }
                .thenByDescending { it.comfortScore }
                .thenByDescending { it.speedScore }
        )

        val runnable = sorted.filter { it.canApplyDirectly }
        val fastest = runnable.maxWithOrNull(
            compareBy<PairingEvaluation> { it.speedScore }
                .thenBy { it.estimatedRtf }
                .thenByDescending { it.performanceScore }
        )
        val bestPerformance = runnable.maxWithOrNull(
            compareBy<PairingEvaluation> { it.performanceScore }
                .thenByDescending { it.comfortScore }
                .thenByDescending { it.speedScore }
        )
        val mostComfortable = runnable.maxWithOrNull(
            compareBy<PairingEvaluation> { it.comfortScore }
                .thenByDescending { it.performanceScore }
                .thenByDescending { it.speedScore }
        )

        val tip = buildSmartTip(installedModels, engines, device, bestPerformance)
        return PairingAdvisorReport(
            device = device,
            installedModelCount = installedModels.size,
            availableEngineCount = engines.size,
            fastest = fastest,
            bestPerformance = bestPerformance,
            mostComfortable = mostComfortable,
            matrix = sorted,
            smartTip = tip
        )
    }

    internal fun evaluatePair(
        model: AsrModelSpec,
        engine: InferenceEngineSpec,
        device: DeviceProfile,
        measuredRtf: Float?
    ): PairingEvaluation {
        val reasons = mutableListOf<String>()
        val peakRamMb = estimatePeakRamMb(model)
        val formatMatch = engine.formats.contains(model.format)

        // ---- 1. 格式与运行时硬兼容性检测 ----
        if (!formatMatch && engine.kind != EngineKind.LOCAL_OR_LAN_HTTP) {
            reasons += "格式不匹配：模型为 ${model.format.label}，引擎「${engine.name}」仅支持 ${engine.formats.joinToString(" / ") { it.label }}。"
            if (model.format == ModelFormat.GGUF_GGML) {
                reasons += "建议：导入 whisper.cpp / llama.cpp 推理服务地址，或在模型仓选择 ONNX/sherpa 量化版。"
            } else if (model.format == ModelFormat.PYTORCH_RAW) {
                reasons += "建议：该仓库是原始 PyTorch 权重，需寻找已导出为 sherpa-onnx 的量化版本。"
            }
            return PairingEvaluation(
                model = model,
                engine = engine,
                compatibility = PairingCompatibility.INCOMPATIBLE,
                speedScore = 0,
                performanceScore = 0,
                comfortScore = 0,
                estimatedRtf = 9.9f,
                isMeasured = false,
                estimatedPeakRamMb = peakRamMb,
                recommendedThreads = bestThreadsFor(model, device),
                recommendedVad = true,
                recommendedVocalSep = false,
                recommendedCohereClean = model.engine == AsrEngine.COHERE,
                headline = "格式不兼容，无法直接搭配",
                reasons = reasons
            )
        }

        if (engine.kind == EngineKind.EXTERNAL_REPO_RUNTIME) {
            reasons += "已登记外部引擎仓库（${engine.version.ifBlank { "未发布版本" }}），受 Android 应用沙箱 W^X 限制无法直接加载未编译入包的第三方 .so。"
            reasons += if (engine.isAssetDownloaded) {
                "引擎资产包已缓存在本地；若需手机内直接调用，请在 Termux 启动其 HTTP 服务后添加为「本地推理服务」。"
            } else {
                "可先点击下载归档包，或搭配内置 ORT KleidiAI / 自建本地推理服务运行。"
            }
            return PairingEvaluation(
                model = model,
                engine = engine,
                compatibility = PairingCompatibility.LIMITED,
                speedScore = 35,
                performanceScore = 40,
                comfortScore = 35,
                estimatedRtf = 0.45f,
                isMeasured = false,
                estimatedPeakRamMb = peakRamMb,
                recommendedThreads = bestThreadsFor(model, device),
                recommendedVad = true,
                recommendedVocalSep = false,
                recommendedCohereClean = false,
                headline = "外部归档引擎 · 需搭配本地服务或内置 ORT",
                reasons = reasons
            )
        }

        // ---- 2. 架构 × 引擎细粒度适配分析 ----
        val isAutoregressive = model.engine in setOf(
            AsrEngine.COHERE, AsrEngine.QWEN3, AsrEngine.WHISPER, AsrEngine.FIRERED_AED, AsrEngine.MOONSHINE
        )
        val isNonAutoregressive = model.engine in setOf(
            AsrEngine.SENSEVOICE, AsrEngine.FIRERED_CTC, AsrEngine.PARAFORMER, AsrEngine.NEMO_CTC, AsrEngine.DOLPHIN, AsrEngine.TRANSDUCER
        )

        var compat = PairingCompatibility.PERFECT
        var speedBase = baseSpeedFor(model)
        var qualityBase = baseQualityFor(model)
        var comfortBase = baseComfortFor(model)
        var rtf = baseRtfFor(model)

        // CPU 核数缩放因子
        val coreFactor = when {
            device.cpuCores >= 8 -> 0.85f
            device.cpuCores >= 6 -> 1.0f
            device.cpuCores >= 4 -> 1.25f
            else -> 1.6f
        }
        rtf *= coreFactor

        when (engine.kind) {
            EngineKind.ORT_KLEIDIAI -> {
                if (device.supportsKleidiAi) {
                    speedBase += 10
                    comfortBase += 8
                    rtf *= 0.78f
                    reasons += "ARM64 KleidiAI SIMD/i8mm 加速命中，INT8 矩阵乘效率最高且无算子回退抖动。"
                } else {
                    reasons += "当前设备非 ARM64，使用标准 ONNX Runtime CPU 路径。"
                }
                if (isAutoregressive) {
                    reasons += "自回归解码器（KV-Cache 动态图）在 KleidiAI CPU 上最稳、发热可控。"
                }
            }
            EngineKind.ORT_XNNPACK -> {
                if (isNonAutoregressive) {
                    speedBase += 12
                    rtf *= 0.76f
                    reasons += "非自回归 CTC/AED 轻量图命中 XNNPACK 快速卷积路径，单段延迟极低。"
                } else {
                    compat = PairingCompatibility.GOOD
                    speedBase -= 6
                    comfortBase -= 4
                    rtf *= 1.15f
                    reasons += "自回归大模型动态控制流较多，XNNPACK 部分算子会切回 CPU，整体略逊于 KleidiAI。"
                }
            }
            EngineKind.ORT_NNAPI -> {
                if (isAutoregressive || model.engine == AsrEngine.TRANSDUCER) {
                    compat = PairingCompatibility.LIMITED
                    speedBase -= 24
                    comfortBase -= 18
                    rtf *= 1.55f
                    reasons += "自回归/动态长度模型走 NNAPI 会频繁触发 CPU↔NPU 张量拷贝，实测反而更慢且易初始化降级。"
                } else {
                    compat = PairingCompatibility.GOOD
                    speedBase -= 4
                    comfortBase -= 6
                    rtf *= 1.08f
                    reasons += "静态图结构可尝试 NNAPI，但不同 SoC 驱动差异较大；如遇报错将自动安全回落 KleidiAI。"
                }
            }
            EngineKind.LOCAL_OR_LAN_HTTP -> {
                if (engine.lastLatencyMs in 0..120) {
                    speedBase = 92
                    comfortBase = 88
                    rtf = 0.08f
                    reasons += "本地/局域网推理服务连通良好（${engine.lastLatencyMs}ms），算力不占手机本体，几乎零发热。"
                } else if (engine.lastLatencyMs > 120) {
                    compat = PairingCompatibility.GOOD
                    speedBase = 76
                    comfortBase = 80
                    rtf = 0.16f
                    reasons += "远端/局域网接口延迟 ${engine.lastLatencyMs}ms，适合长音频离线托管。"
                } else {
                    compat = PairingCompatibility.LIMITED
                    speedBase = 60
                    comfortBase = 65
                    rtf = 0.25f
                    reasons += "尚未测通该 HTTP 服务，请确认 Termux/局域网推理进程已运行后点击「测速」。"
                }
            }
            EngineKind.EXTERNAL_REPO_RUNTIME -> Unit
        }

        // ---- 3. 内存余量与舒适度检查 ----
        if (engine.builtIn) {
            when {
                device.isLowRam && peakRamMb >= 1400 -> {
                    compat = PairingCompatibility.LIMITED
                    comfortBase -= 28
                    speedBase -= 10
                    reasons += "峰值内存预计 ~${peakRamMb}MB，在 ${"%.0f".format(device.totalRamGb)}GB 内存设备上容易触发 GC/卡顿，建议换轻中档模型。"
                }
                device.availRamMb in 1L..(peakRamMb * 1.15).toLong() -> {
                    if (compat == PairingCompatibility.PERFECT) compat = PairingCompatibility.GOOD
                    comfortBase -= 10
                    reasons += "当前可用内存约 ${device.availRamMb}MB，接近模型峰值（~${peakRamMb}MB），建议清理后台应用后使用。"
                }
                else -> {
                    comfortBase += 6
                    reasons += "内存余量充足（预估峰值 ~${peakRamMb}MB / 总内存 ${"%.0f".format(device.totalRamGb)}GB）。"
                }
            }
        }

        // ---- 4. 历史实测 RTF 校准 ----
        val isMeasured = measuredRtf != null
        val finalRtf = measuredRtf ?: rtf.coerceIn(0.03f, 3.0f)
        if (measuredRtf != null) {
            val measuredSpeedScore = (105f - measuredRtf * 140f).roundToInt().coerceIn(25, 99)
            speedBase = (speedBase * 0.35f + measuredSpeedScore * 0.65f).roundToInt()
            reasons += "已融合本机实测速度（RTF = ${"%.2f".format(measuredRtf)}x）。"
        }

        // ---- 5. 场景舒适度亮点说明 ----
        when (model.engine) {
            AsrEngine.COHERE -> reasons += "Cohere 2 Nano 支持 Clean 自动去口水词与 14 语种自动识别，直接出稿最舒服。"
            AsrEngine.FIRERED_CTC -> reasons += "FireRedASR2 非自回归极快，强项是中文、20+ 方言口音与带歌声片段。"
            AsrEngine.QWEN3 -> reasons += "Qwen3-ASR 0.6B 上下文语义纠错最强，但体积与耗时相对偏高。"
            AsrEngine.PARAFORMER -> reasons += "Paraformer 自带工业级中文标点，中英粤混合稳定快速。"
            AsrEngine.SENSEVOICE -> reasons += "轻快省电、秒开秒出；遇强背景音乐时建议同步打开 GT-CRN 人声分离。"
            AsrEngine.TRANSDUCER -> reasons += "Zipformer/Parakeet-TDT 架构极低延迟，中英口语流式感极佳。"
            else -> Unit
        }

        val speedScore = speedBase.coerceIn(15, 99)
        val qualityScore = qualityBase.coerceIn(40, 99)
        val comfortScore = ((comfortBase * 0.55f + qualityScore * 0.45f).roundToInt()).coerceIn(20, 99)
        val performanceScore = (qualityScore * 0.52f + speedScore * 0.33f + comfortScore * 0.15f).roundToInt().coerceIn(20, 99)
        val recThreads = bestThreadsFor(model, device)

        val headline = when {
            compat == PairingCompatibility.PERFECT && speedScore >= 88 -> "极速流畅 · ${engine.kind.label}"
            compat == PairingCompatibility.PERFECT && comfortScore >= 88 -> "出稿最舒服 · 精准流畅"
            compat == PairingCompatibility.PERFECT -> "完美兼容 · 均衡推荐"
            compat == PairingCompatibility.GOOD -> "兼容可用 · 性能良好"
            else -> "受限运行 · 建议优先选 KleidiAI"
        }

        return PairingEvaluation(
            model = model,
            engine = engine,
            compatibility = compat,
            speedScore = speedScore,
            performanceScore = performanceScore,
            comfortScore = comfortScore,
            estimatedRtf = finalRtf,
            isMeasured = isMeasured,
            estimatedPeakRamMb = peakRamMb,
            recommendedThreads = recThreads,
            recommendedVad = true,
            recommendedVocalSep = model.engine == AsrEngine.SENSEVOICE && !device.isLowRam,
            recommendedCohereClean = model.engine == AsrEngine.COHERE,
            headline = headline,
            reasons = reasons
        )
    }

    internal fun bestThreadsFor(model: AsrModelSpec, device: DeviceProfile): Int {
        val cores = device.cpuCores.coerceIn(2, 16)
        return when (model.engine) {
            AsrEngine.WHISPER -> minOf(4, maxOf(2, cores / 2))
            AsrEngine.QWEN3 -> minOf(6, maxOf(2, cores - 2))
            AsrEngine.COHERE -> minOf(6, maxOf(4, cores - 2))
            else -> minOf(6, maxOf(2, cores - 1))
        }.coerceIn(1, 8)
    }

    private fun estimatePeakRamMb(model: AsrModelSpec): Int = when (model.engine) {
        AsrEngine.QWEN3 -> 1900
        AsrEngine.COHERE -> 1150
        AsrEngine.FIRERED_CTC, AsrEngine.FIRERED_AED -> 950
        AsrEngine.PARAFORMER -> 680
        AsrEngine.WHISPER -> 900
        AsrEngine.TRANSDUCER, AsrEngine.NEMO_CTC -> (model.approxSizeMb * 2.1f).roundToInt().coerceIn(350, 1500)
        AsrEngine.MOONSHINE, AsrEngine.DOLPHIN -> (model.approxSizeMb * 2.0f).roundToInt().coerceIn(300, 1200)
        AsrEngine.SENSEVOICE -> 480
        AsrEngine.EXTERNAL -> (model.approxSizeMb * 1.8f).roundToInt().coerceIn(300, 2000)
    }

    private fun baseSpeedFor(model: AsrModelSpec): Int = when (model.engine) {
        AsrEngine.SENSEVOICE -> 88
        AsrEngine.FIRERED_CTC -> 84
        AsrEngine.PARAFORMER -> 82
        AsrEngine.TRANSDUCER, AsrEngine.NEMO_CTC -> 83
        AsrEngine.DOLPHIN, AsrEngine.MOONSHINE -> 78
        AsrEngine.COHERE -> 72
        AsrEngine.FIRERED_AED -> 66
        AsrEngine.WHISPER -> 60
        AsrEngine.QWEN3 -> 52
        AsrEngine.EXTERNAL -> 68
    }

    private fun baseQualityFor(model: AsrModelSpec): Int = when (model.engine) {
        AsrEngine.COHERE -> 95
        AsrEngine.QWEN3 -> 94
        AsrEngine.FIRERED_CTC, AsrEngine.FIRERED_AED -> 92
        AsrEngine.PARAFORMER -> 87
        AsrEngine.TRANSDUCER, AsrEngine.NEMO_CTC -> 88
        AsrEngine.DOLPHIN -> 86
        AsrEngine.MOONSHINE -> 84
        AsrEngine.WHISPER -> 83
        AsrEngine.SENSEVOICE -> if (model.id == ModelManager.FUNASR_NANO.id) 84 else 74
        AsrEngine.EXTERNAL -> 85
    }

    private fun baseComfortFor(model: AsrModelSpec): Int = when (model.engine) {
        AsrEngine.COHERE -> 95
        AsrEngine.FIRERED_CTC -> 90
        AsrEngine.PARAFORMER -> 88
        AsrEngine.TRANSDUCER, AsrEngine.NEMO_CTC -> 86
        AsrEngine.SENSEVOICE -> if (model.id == ModelManager.FUNASR_NANO.id) 86 else 78
        AsrEngine.DOLPHIN, AsrEngine.MOONSHINE -> 82
        AsrEngine.QWEN3 -> 74
        AsrEngine.FIRERED_AED -> 76
        AsrEngine.WHISPER -> 72
        AsrEngine.EXTERNAL -> 75
    }

    private fun baseRtfFor(model: AsrModelSpec): Float = when (model.engine) {
        AsrEngine.SENSEVOICE -> 0.06f
        AsrEngine.FIRERED_CTC -> 0.09f
        AsrEngine.PARAFORMER -> 0.10f
        AsrEngine.TRANSDUCER, AsrEngine.NEMO_CTC -> 0.11f
        AsrEngine.DOLPHIN, AsrEngine.MOONSHINE -> 0.14f
        AsrEngine.COHERE -> 0.18f
        AsrEngine.FIRERED_AED -> 0.26f
        AsrEngine.WHISPER -> 0.32f
        AsrEngine.QWEN3 -> 0.44f
        AsrEngine.EXTERNAL -> 0.20f
    }

    private fun buildSmartTip(
        installed: List<AsrModelSpec>,
        engines: List<InferenceEngineSpec>,
        device: DeviceProfile,
        best: PairingEvaluation?
    ): String {
        val hasCohere = installed.any { it.engine == AsrEngine.COHERE }
        val hasFireRed = installed.any { it.engine == AsrEngine.FIRERED_CTC }
        val hasCustomEngine = engines.any { !it.builtIn }
        return when {
            installed.size <= 1 && installed.firstOrNull()?.bundled == true ->
                "当前仅装有内置 SenseVoice。你的设备为 ${device.summary}，强烈建议下载「Cohere 2 Nano」或「FireRedASR2 CTC」，搭配 KleidiAI 精度与出稿体验将跃升一个档次。"
            hasCohere && device.supportsKleidiAi ->
                "已装旗舰 Cohere 2 Nano + ARM64 KleidiAI：建议开启 Clean 精简模式与 VAD 切句，视频文案直接可读，几乎无需人工删口水词。"
            hasFireRed ->
                "已装 FireRedASR2 CTC：对中文方言、唱歌片段与嘈杂 BGM 极度友好，搭配 KleidiAI/XNNPACK 速度飞快。"
            hasCustomEngine ->
                "检测到你已导入自定义推理引擎，已在下方全量矩阵中交叉核算适配度，绿色「完美适配」项可直接一键应用。"
            best != null ->
                "当前已装 ${installed.size} 个模型 × ${engines.size} 个引擎：综合最优为「${best.model.name}」+「${best.engine.name}」（建议 ${best.recommendedThreads} 线程）。"
            else ->
                "请先下载至少一个兼容模型，顾问会自动按本机硬件给出最优搭配。"
        }
    }
}
