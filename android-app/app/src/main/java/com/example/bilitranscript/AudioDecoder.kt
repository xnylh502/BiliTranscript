package com.example.bilitranscript

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Android 音频解码器：
 * 将本地文件或 Uri（m4a / mp3 / wav / aac / flac / mp4 / mov 等音视频）解码为 16kHz 单声道 float PCM。
 *
 * 修复点：
 *  - 监听 INFO_OUTPUT_FORMAT_CHANGED 动态更新实际采样率与声道数（修复 B站低码率 HE-AAC/SBR 2 倍速变声 Bug）
 *  - 读取 MediaCodec 输出缓冲严格遵循 bufferInfo.offset / size
 *  - 支持任意多声道（立体声 / 5.1 等）平滑混音为单声道
 *  - try/finally 保证 MediaCodec / MediaExtractor 绝不泄漏
 */
class AudioDecoder {

    companion object {
        private const val TAG = "AudioDecoder"
        private const val TARGET_SAMPLE_RATE = 16000
        private const val MAX_IDLE_ITERATIONS = 500
    }

    private data class DecodedPcm(
        val samples: ShortArray,
        val sampleRate: Int,
        val channelCount: Int
    )

    /** 解码本地音频/视频文件为 16kHz 单声道 float 数组。 */
    fun decodeToPcm(
        audioFile: File,
        isCancelled: () -> Boolean = { false },
        onProgress: ((Float) -> Unit)? = null
    ): FloatArray? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(audioFile.absolutePath)
            decodeFromExtractor(extractor, audioFile.length(), isCancelled, onProgress)
        } catch (e: Exception) {
            Log.e(TAG, "音频解码失败: ${e.message}", e)
            null
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    /** 直接从系统文件选择器的 Content Uri 解码音视频（用于本地文件离线转文字）。 */
    fun decodeUriToPcm(
        context: Context,
        uri: Uri,
        approxSizeBytes: Long = -1L,
        isCancelled: () -> Boolean = { false },
        onProgress: ((Float) -> Unit)? = null
    ): FloatArray? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(context, uri, null)
            decodeFromExtractor(extractor, approxSizeBytes, isCancelled, onProgress)
        } catch (e: Exception) {
            Log.e(TAG, "Uri 音视频解码失败: ${e.message}", e)
            null
        } finally {
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    private fun decodeFromExtractor(
        extractor: MediaExtractor,
        approxSizeBytes: Long,
        isCancelled: () -> Boolean,
        onProgress: ((Float) -> Unit)?
    ): FloatArray? {
        val audioTrackIndex = (0 until extractor.trackCount).firstOrNull { i ->
            val fmt = extractor.getTrackFormat(i)
            (fmt.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")
        } ?: throw Exception("未找到音频轨道")

        extractor.selectTrack(audioTrackIndex)
        val inputFormat = extractor.getTrackFormat(audioTrackIndex)
        Log.d(TAG, "输入音频格式: $inputFormat")

        val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: "audio/mp4a-latm"
        val initSampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else 44100
        val initChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else 1
        val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
            inputFormat.getLong(MediaFormat.KEY_DURATION)
        } else -1L

        val codec = MediaCodec.createDecoderByType(mime)
        val decoded = try {
            codec.configure(inputFormat, null, null, 0)
            codec.start()
            decodeLoop(
                extractor = extractor,
                codec = codec,
                fileSize = approxSizeBytes,
                durationUs = durationUs,
                initSampleRate = initSampleRate,
                initChannels = initChannels,
                isCancelled = isCancelled,
                onProgress = onProgress
            )
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            try { codec.release() } catch (_: Exception) {}
        }

        if (isCancelled()) return null
        onProgress?.invoke(0.9f)
        val result = resampleTo16kHzMono(decoded.samples, decoded.sampleRate, decoded.channelCount)
        onProgress?.invoke(1f)
        return result
    }

    private fun decodeLoop(
        extractor: MediaExtractor,
        codec: MediaCodec,
        fileSize: Long,
        durationUs: Long,
        initSampleRate: Int,
        initChannels: Int,
        isCancelled: () -> Boolean,
        onProgress: ((Float) -> Unit)?
    ): DecodedPcm {
        val outputStream = ByteArrayOutputStream(256 * 1024)
        val bufferInfo = MediaCodec.BufferInfo()

        var actualSampleRate = initSampleRate
        var actualChannels = initChannels
        var isInputDone = false
        var isOutputDone = false
        var inputBytes = 0L
        var idleRounds = 0

        while (!isOutputDone && !isCancelled()) {
            var madeProgress = false

            if (!isInputDone) {
                val inputId = codec.dequeueInputBuffer(10_000)
                if (inputId >= 0) {
                    madeProgress = true
                    val inputBuffer = codec.getInputBuffer(inputId)!!
                    val sampleSize = extractor.readSampleData(inputBuffer, 0)
                    if (sampleSize < 0) {
                        codec.queueInputBuffer(inputId, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        isInputDone = true
                    } else {
                        val pts = extractor.sampleTime
                        codec.queueInputBuffer(inputId, 0, sampleSize, pts, 0)
                        extractor.advance()
                        inputBytes += sampleSize
                        val frac = when {
                            durationUs > 0 && pts >= 0 -> (pts.toFloat() / durationUs) * 0.85f
                            fileSize > 0 -> (inputBytes.toFloat() / fileSize) * 0.85f
                            else -> -1f
                        }
                        if (frac >= 0f) {
                            onProgress?.invoke(frac.coerceIn(0f, 0.85f))
                        }
                    }
                }
            }

            val outputId = codec.dequeueOutputBuffer(bufferInfo, 10_000)
            when {
                outputId >= 0 -> {
                    madeProgress = true
                    val outputBuffer = codec.getOutputBuffer(outputId)
                    if (outputBuffer != null && bufferInfo.size > 0) {
                        outputBuffer.position(bufferInfo.offset)
                        outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        val chunk = ByteArray(bufferInfo.size)
                        outputBuffer.get(chunk)
                        outputStream.write(chunk)
                    }
                    codec.releaseOutputBuffer(outputId, false)

                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        isOutputDone = true
                    }
                }
                outputId == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    madeProgress = true
                    val outFmt = codec.outputFormat
                    if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        actualSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        actualChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    Log.d(TAG, "解码器输出格式更新: ${actualSampleRate}Hz ${actualChannels}ch ($outFmt)")
                }
                outputId == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!madeProgress) {
                        idleRounds++
                        if (isInputDone && idleRounds > MAX_IDLE_ITERATIONS) {
                            Log.w(TAG, "解码器未返回 EOS 超时，按已解码数据结束")
                            isOutputDone = true
                        }
                    }
                }
            }
            if (madeProgress) idleRounds = 0
        }

        val bytes = outputStream.toByteArray()
        val shortArray = ShortArray(bytes.size / 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).asShortBuffer().get(shortArray)
        return DecodedPcm(shortArray, actualSampleRate.coerceAtLeast(8000), actualChannels.coerceAtLeast(1))
    }

    /** 重采样到 16kHz 单声道并归一化到 [-1, 1]。 */
    internal fun resampleTo16kHzMono(
        pcmData: ShortArray,
        originalSampleRate: Int,
        channelCount: Int
    ): FloatArray {
        if (pcmData.isEmpty()) return FloatArray(0)
        if (originalSampleRate == TARGET_SAMPLE_RATE && channelCount == 1) {
            return FloatArray(pcmData.size) { pcmData[it] / 32768.0f }
        }

        // 多声道均匀混音为单声道（兼容 2ch / 5.1 / 7.1）
        val ch = channelCount.coerceAtLeast(1)
        val monoData = if (ch > 1) {
            val frames = pcmData.size / ch
            ShortArray(frames) { frame ->
                var sum = 0
                val base = frame * ch
                for (c in 0 until ch) sum += pcmData[base + c].toInt()
                (sum / ch).toShort()
            }
        } else {
            pcmData
        }

        if (monoData.isEmpty()) return FloatArray(0)
        if (originalSampleRate == TARGET_SAMPLE_RATE) {
            return FloatArray(monoData.size) { monoData[it] / 32768.0f }
        }

        val ratio = TARGET_SAMPLE_RATE.toDouble() / originalSampleRate.toDouble()
        val newSize = (monoData.size * ratio).toInt().coerceAtLeast(1)
        val result = FloatArray(newSize)
        val lastIdx = monoData.size - 1

        for (i in 0 until newSize) {
            val srcIndex = i / ratio
            val index0 = srcIndex.toInt().coerceIn(0, lastIdx)
            val index1 = minOf(index0 + 1, lastIdx)
            val fraction = srcIndex - index0

            val sample = monoData[index0] * (1.0 - fraction) + monoData[index1] * fraction
            result[i] = (sample / 32768.0).toFloat()
        }

        Log.d(TAG, "重采样: ${originalSampleRate}Hz ${ch}ch -> ${TARGET_SAMPLE_RATE}Hz 1ch, 样本数: ${monoData.size} -> $newSize")
        return result
    }
}
