package com.example.bilitranscript

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class CoreEnhancementsTest {

    @Test
    fun av2bv_matchesOfficialBilibiliAlgorithm() {
        // B站官方经典校验对: av170001 -> BV17x411w7KC, av2 -> BV1xx411c7mD
        assertEquals("BV17x411w7KC", BiliDownloader.av2bv(170001L))
        assertEquals("BV1xx411c7mD", BiliDownloader.av2bv(2L))
    }

    @Test
    fun detectPlatform_recognizesAllSupportedSites() {
        assertEquals("B站", BiliDownloader.detectPlatform("https://www.bilibili.com/video/BV17x411w7KC"))
        assertEquals("B站", BiliDownloader.detectPlatform("看看这个视频 https://b23.tv/abc123"))
        assertEquals("B站", BiliDownloader.detectPlatform("AV170001"))
        assertEquals("抖音", BiliDownloader.detectPlatform("3.58 复制打开抖音 https://v.douyin.com/iRNBho6u/"))
        assertEquals("小红书", BiliDownloader.detectPlatform("https://xhslink.com/o/12345"))
        assertEquals("快手", BiliDownloader.detectPlatform("https://v.kuaishou.com/xyz999"))
        assertEquals("", BiliDownloader.detectPlatform("https://example.com/nav12345"))
        assertFalse(BiliDownloader.looksLikeSupportedLink("hello world nav123"))
    }

    @Test
    fun vocalSeparatorCrossfade_preservesSampleZeroAndZeroDrift() {
        // 模拟 3 块（chunk=100, overlap=20, step=80），总长 220，全部填充恒定值 1.0f
        // 修复前：sample 0 被跳过为 0.0f，且后续块右移 20 样本导致尾部截断与错位
        val total = 220
        val chunks = VocalSeparator.planChunks(totalSamples = total, chunkSamples = 100, overlapSamples = 20)
        assertEquals(3, chunks.size)
        assertEquals(0, chunks[0].start)
        assertEquals(80, chunks[1].start)
        assertEquals(160, chunks[2].start)
        assertEquals(220, chunks[2].end)

        val results = chunks.associate { c -> c.index to FloatArray(c.length) { 1.0f } }
        val merged = VocalSeparator.mergeChunksWithCrossfade(
            totalSamples = total,
            chunks = chunks,
            results = results,
            overlapSamples = 20
        )
        assertEquals(total, merged.size)
        for (i in 0 until total) {
            assertEquals("sample[$i] should stay 1.0 without drop or drift", 1.0f, merged[i], 1e-4f)
        }

        // 验证重叠区线性过渡：块 0 全 0.0f，块 1 全 1.0f -> 重叠区 [80..99] 从 0.0 线性渐变到 1.0
        val rampResults = mapOf(
            0 to FloatArray(chunks[0].length) { 0.0f },
            1 to FloatArray(chunks[1].length) { 1.0f },
            2 to FloatArray(chunks[2].length) { 1.0f }
        )
        val ramp = VocalSeparator.mergeChunksWithCrossfade(
            totalSamples = total,
            chunks = chunks,
            results = rampResults,
            overlapSamples = 20
        )
        assertEquals(0.0f, ramp[0], 1e-4f)
        assertEquals(0.0f, ramp[80], 1e-4f)
        assertEquals(1.0f, ramp[99], 1e-4f)
        assertTrue(ramp[90] in 0.45f..0.58f)
        assertEquals(1.0f, ramp[219], 1e-4f)
    }

    @Test
    fun audioDecoderResample_handlesStereoAndMultiChannelDownmix() {
        val decoder = AudioDecoder()
        // 48kHz 立体声 6 帧 -> 16kHz 单声道 2 帧
        val stereo48k = ShortArray(12) { 16384 }
        val resampled = decoder.resampleTo16kHzMono(stereo48k, originalSampleRate = 48000, channelCount = 2)
        assertEquals(2, resampled.size)
        assertEquals(0.5f, resampled[0], 1e-3f)

        // 16kHz 6 声道（5.1）3 帧 -> 16kHz 单声道 3 帧
        val ch6 = ShortArray(18) { 8192 }
        val downmixed = decoder.resampleTo16kHzMono(ch6, originalSampleRate = 16000, channelCount = 6)
        assertEquals(3, downmixed.size)
        assertEquals(0.25f, downmixed[0], 1e-3f)
    }

    @Test
    fun srtAndMarkdownExporter_formatsCleanly() {
        val segs = listOf(
            TranscriptSegment(0L, 2500L, "你好世界"),
            TranscriptSegment(65_000L, 68_200L, "第二句")
        )
        val srt = SrtExporter.toSrt(segs)
        assertTrue(srt.contains("00:00:00,000 --> 00:00:02,500"))
        assertTrue(srt.contains("00:01:05,000 --> 00:01:08,200"))

        val ts = SrtExporter.toTimestampedText(segs)
        assertEquals("[00:00] 你好世界\n[01:05] 第二句", ts)

        val md = SrtExporter.toMarkdown("测试视频", "Cohere 2 Nano", "你好世界\n第二句", segs)
        assertTrue(md.startsWith("# 测试视频"))
        assertTrue(md.contains("Cohere 2 Nano"))
        assertTrue(md.contains("- `00:00` 你好世界"))
    }

    @Test
    fun appUpdaterSemver_comparesAccurately() {
        assertTrue(AppUpdater.isNewerVersion("3.0.1", "3.0.0"))
        assertTrue(AppUpdater.isNewerVersion("v3.10.0", "3.2.9"))
        assertTrue(AppUpdater.isNewerVersion("4.0.0", "3.9.9"))
        assertFalse(AppUpdater.isNewerVersion("3.0.0", "3.0.0"))
        assertFalse(AppUpdater.isNewerVersion("2.9.9", "3.0.0"))
    }

    @Test
    fun greetings_returnsNonBlankAcrossDayAndHoliday() {
        val christmas = LocalDateTime.of(2026, 12, 25, 10, 0)
        assertTrue(Greetings.pick(christmas).contains("圣诞"))
        val normalEvening = LocalDateTime.of(2026, 8, 15, 20, 30)
        assertTrue(Greetings.pick(normalEvening).isNotBlank())
    }

    @Test
    fun modelCatalog_containsCohere2NanoAndFireRedWithUniqueIds() {
        val ids = ModelManager.CATALOG.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val cohere = ModelManager.CATALOG.first { it.id == "cohere-transcribe-2-nano" }
        assertEquals(AsrEngine.COHERE, cohere.engine)
        assertFalse(cohere.extractTarBz2)
        assertEquals(3, cohere.files.size)
        assertTrue(cohere.files.all { it.urls.size >= 2 })
        assertEquals(1, cohere.archiveFallbackFiles.size)
        assertTrue(cohere.archiveFallbackFiles.first().urls.size >= 2)

        val firered = ModelManager.CATALOG.first { it.id == "firered-asr2-ctc" }
        assertEquals(AsrEngine.FIRERED_CTC, firered.engine)
        assertFalse(firered.extractTarBz2)
        assertEquals(2, firered.files.size)
        assertEquals(1, firered.archiveFallbackFiles.size)
    }

    @Test
    fun modelDownloadValidation_requiresExactBytesWhenProbed() {
        assertTrue(ModelManager.isDownloadedSizeValid(515_904_224L, 515_904_224L, 515_904_224L))
        // 旧版 ±10% 容差会放行被截断的 tar.bz2；探测到精确大小后必须拒绝
        assertFalse(ModelManager.isDownloadedSizeValid(500_000_000L, 515_904_224L, 515_904_224L))
        assertFalse(ModelManager.isDownloadedSizeValid(0L, 515_904_224L, 515_904_224L))
        // 未探测到精确大小时退回宽松容差
        assertTrue(ModelManager.isDownloadedSizeValid(500_000_000L, 515_904_224L, -1L))
        assertFalse(ModelManager.isDownloadedSizeValid(400_000_000L, 515_904_224L, -1L))
    }

    @Test
    fun archiveEntryRelPath_normalizesPrefixAndRejectsTraversal() {
        assertEquals(
            "cohere-encoder.int8.onnx",
            ModelManager.archiveEntryRelPath("./sherpa-onnx-cohere-transcribe-2.0-nano-int8/cohere-encoder.int8.onnx")
        )
        assertEquals(
            "tokenizer/merges.txt",
            ModelManager.archiveEntryRelPath("tokenizer/merges.txt")
        )
        assertEquals(
            "tokens.txt",
            ModelManager.archiveEntryRelPath("pkg/tokens.txt")
        )
        assertEquals(null, ModelManager.archiveEntryRelPath("pkg/test_wavs/0.wav"))
        assertEquals(null, ModelManager.archiveEntryRelPath("pkg/._tokens.txt"))
        assertEquals(null, ModelManager.archiveEntryRelPath("../evil.onnx"))
        assertEquals(null, ModelManager.archiveEntryRelPath("pkg/../../evil.onnx"))
    }

    @Test
    fun biliWbiAndHtmlJsonExtraction_defeat412Cleanly() {
        val mixin = BiliDownloader.buildWbiMixinKey(
            "7cd084941338484aae1ad9425b84077c",
            "4932caff0ff746eab6f01bf08b70ac45"
        )
        assertEquals("ea1db124af3c7062474693fa704f4ff8", mixin)
        val signed = BiliDownloader.signWbiParams(mapOf("bvid" to "BV1fiS5zmETf"), mixin, wtsSec = 1700000000L)
        assertTrue(signed.contains("bvid=BV1fiS5zmETf"))
        assertTrue(signed.contains("wts=1700000000"))
        assertTrue(signed.contains("w_rid="))

        val html = """<script>window.__INITIAL_STATE__={"videoData":{"title":"测试{标题}","cid":123456,"duration":98}};(function(){})()</script>"""
        val extracted = BiliDownloader.extractAssignedJson(html, "window.__INITIAL_STATE__=")
        assertEquals("""{"videoData":{"title":"测试{标题}","cid":123456,"duration":98}}""", extracted)
    }

    @Test
    fun cpuThreadsAndVocalSeparator_respectEveryBudgetLevel() {
        // 1 核绝不能被强制拉到 4 核
        val p1 = SpeechRecognizer.planThreadAllocation(AsrEngine.SENSEVOICE, userThreads = 1, vadEnabled = true, highRam = true)
        assertEquals(1, p1.workers)
        assertEquals(1, p1.threadsPerWorker)
        assertEquals(1, p1.totalThreads)

        val p2 = SpeechRecognizer.planThreadAllocation(AsrEngine.SENSEVOICE, userThreads = 2, vadEnabled = true, highRam = true)
        assertEquals(2, p2.totalThreads)

        val p3 = SpeechRecognizer.planThreadAllocation(AsrEngine.SENSEVOICE, userThreads = 3, vadEnabled = true, highRam = true)
        assertEquals(3, p3.totalThreads)

        val p6 = SpeechRecognizer.planThreadAllocation(AsrEngine.COHERE, userThreads = 6, vadEnabled = true, highRam = true)
        assertEquals(2, p6.workers)
        assertEquals(3, p6.threadsPerWorker)
        assertEquals(6, p6.totalThreads)

        // 低内存下大模型强制单路防 OOM，仍充分利用用户线程
        val lowRam = SpeechRecognizer.planThreadAllocation(AsrEngine.COHERE, userThreads = 4, vadEnabled = true, highRam = false)
        assertEquals(1, lowRam.workers)
        assertEquals(4, lowRam.threadsPerWorker)

        // 人声分离按预算精确分配
        assertEquals(1, VocalSeparator.planWorkersAndThreads(1).totalThreads)
        assertEquals(2, VocalSeparator.planWorkersAndThreads(2).totalThreads)
        assertEquals(4, VocalSeparator.planWorkersAndThreads(4).totalThreads)
        assertEquals(6, VocalSeparator.planWorkersAndThreads(6).totalThreads)
        assertEquals(8, VocalSeparator.planWorkersAndThreads(8).totalThreads)
    }

    @Test
    fun repoImporter_classifiesOnnxTransducerGgufAndRawPytorch() {
        val tdt = RepoImporter.classifyRepoFiles(
            "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8",
            listOf(
                RepoImporter.RemoteFileEntry("encoder.int8.onnx", 400_000_000L),
                RepoImporter.RemoteFileEntry("encoder.onnx", 800_000_000L),
                RepoImporter.RemoteFileEntry("decoder.int8.onnx", 30_000_000L),
                RepoImporter.RemoteFileEntry("joiner.int8.onnx", 10_000_000L),
                RepoImporter.RemoteFileEntry("tokens.txt", 40_000L)
            )
        )
        assertEquals(ModelFormat.ONNX_SHERPA, tdt.format)
        assertEquals(AsrEngine.TRANSDUCER, tdt.engine)
        // 自动跳过冗余 fp32 encoder.onnx
        assertFalse(tdt.selectedFiles.any { it.path == "encoder.onnx" })

        val gguf = RepoImporter.classifyRepoFiles(
            "ggerganov/whisper.cpp",
            listOf(RepoImporter.RemoteFileEntry("ggml-large-v3-turbo-q5_0.bin", 574_000_000L))
        )
        assertEquals(ModelFormat.GGUF_GGML, gguf.format)
        assertEquals(AsrEngine.EXTERNAL, gguf.engine)
    }

    @Test
    fun pairingAdvisor_evaluatesMatrixAndFlagsIncompatiblePairs() {
        val device = DeviceProfile(
            cpuCores = 8,
            isArm64 = true,
            primaryAbi = "arm64-v8a",
            totalRamMb = 12_288L,
            availRamMb = 6_000L,
            socLabel = "Qualcomm SM8650",
            sdkInt = 35
        )
        val ggufModel = AsrModelSpec(
            id = "custom-gguf",
            name = "Whisper GGUF",
            engine = AsrEngine.EXTERNAL,
            bundled = false,
            approxSizeMb = 500,
            description = "gguf",
            format = ModelFormat.GGUF_GGML
        )
        val report = PairingAdvisor.evaluate(
            installedModels = listOf(ModelManager.BUNDLED_SENSEVOICE, ModelManager.COHERE_2_NANO, ggufModel),
            engines = InferenceEngineRegistry.BUILT_IN_ENGINES,
            device = device
        )
        assertTrue(report.fastest != null)
        assertTrue(report.bestPerformance != null)
        assertTrue(report.mostComfortable != null)
        // Cohere 2 Nano 识别最舒服且优先 KleidiAI 而非 NNAPI
        assertEquals(ModelManager.COHERE_2_NANO.id, report.mostComfortable?.model?.id)
        assertEquals(InferenceProvider.CPU.engineId, report.mostComfortable?.engine?.id)
        // GGUF 与内置 ONNX 引擎必须标记不兼容
        val ggufOnOrt = report.matrix.first { it.model.id == "custom-gguf" && it.engine.id == InferenceProvider.CPU.engineId }
        assertEquals(PairingCompatibility.INCOMPATIBLE, ggufOnOrt.compatibility)
        assertFalse(ggufOnOrt.canApplyDirectly)
    }

    @Test
    fun backgroundKeepAlive_returnsOemSpecificGuidance() {
        assertTrue(BackgroundKeepAliveHelper.oemHintFor("Xiaomi").contains("无限制"))
        assertTrue(BackgroundKeepAliveHelper.oemHintFor("OnePlus").contains("完全后台"))
        assertTrue(BackgroundKeepAliveHelper.oemHintFor("vivo").contains("高耗电"))
        assertTrue(BackgroundKeepAliveHelper.oemHintFor("HUAWEI").contains("后台活动"))
    }

    @Test
    fun orderedSummary_formatsChronologicalNumberedListAndSkipsPreviousSummaries() {
        val sample = listOf(
            ResultUi(
                entryId = "e1",
                title = "第一条视频",
                transcript = "  第一条文案内容  \n\n  第二行内容 ",
                segments = emptyList(),
                wordCount = 12,
                durationSec = 30,
                sourceLabel = "Cohere 2 Nano",
                platform = "B站",
                elapsedMs = 800L,
                bvid = "BV1aaa"
            ),
            ResultUi(
                entryId = "e2",
                title = "第二条视频",
                transcript = "第二条完整文案",
                segments = emptyList(),
                wordCount = 7,
                durationSec = 20,
                sourceLabel = "Cohere 2 Nano",
                platform = "小红书",
                elapsedMs = 600L,
                bvid = "xhs_2"
            ),
            ResultUi(
                entryId = "s1",
                title = "旧汇总",
                transcript = "1. 旧汇总不应被重复纳入",
                segments = emptyList(),
                wordCount = 12,
                durationSec = 50,
                sourceLabel = "汇总排序 · 2条",
                platform = "",
                elapsedMs = 0L,
                bvid = "summary_1",
                isSummary = true,
                summaryCount = 2
            ),
            ResultUi(
                entryId = "e3",
                title = "第三条视频",
                transcript = "第三条收尾文案",
                segments = emptyList(),
                wordCount = 7,
                durationSec = 15,
                sourceLabel = "SenseVoice",
                platform = "抖音",
                elapsedMs = 500L,
                bvid = "dy_3"
            )
        )

        val formatted = MainViewModel.formatOrderedTranscripts(sample)
        assertEquals(
            "1. 第一条文案内容\n第二行内容\n\n2. 第二条完整文案\n\n3. 第三条收尾文案",
            formatted
        )
    }
}
