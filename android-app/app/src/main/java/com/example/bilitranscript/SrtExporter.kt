package com.example.bilitranscript

/**
 * 字幕与文档导出工具：支持 SRT 字幕、带时间轴文本与 Markdown 文案。
 */
object SrtExporter {

    fun toSrt(segments: List<TranscriptSegment>): String {
        val sb = StringBuilder()
        segments.forEachIndexed { i, seg ->
            sb.append(i + 1).append('\n')
            sb.append(timestamp(seg.startMs)).append(" --> ").append(timestamp(seg.endMs)).append('\n')
            sb.append(seg.text.trim()).append('\n').append('\n')
        }
        return sb.toString().trimEnd()
    }

    /** 生成带 `[MM:SS]` 时间戳的易读文案（便于粘贴至笔记软件）。 */
    fun toTimestampedText(segments: List<TranscriptSegment>): String =
        segments.joinToString("\n") { seg ->
            "[${shortTimestamp(seg.startMs)}] ${seg.text.trim()}"
        }

    /** 导出结构化 Markdown 文档。 */
    fun toMarkdown(
        title: String,
        sourceLabel: String?,
        text: String,
        segments: List<TranscriptSegment> = emptyList()
    ): String = buildString {
        append("# ").append(title.ifBlank { "提取文案" }).append("\n\n")
        if (!sourceLabel.isNullOrBlank()) {
            append("> 来源：").append(sourceLabel).append(" · 字数：").append(text.count { !it.isWhitespace() }).append("\n\n")
        }
        if (segments.isNotEmpty()) {
            append("## 时间轴正文\n\n")
            segments.forEach { seg ->
                append("- `").append(shortTimestamp(seg.startMs)).append("` ").append(seg.text.trim()).append("\n")
            }
            append("\n## 纯文本\n\n")
        }
        append(text.trim()).append('\n')
    }

    /** 毫秒 → 短时间戳 MM:SS 或 HH:MM:SS（界面显示 & Markdown 用） */
    fun shortTimestamp(ms: Long): String {
        val safe = ms.coerceAtLeast(0)
        val totalSec = safe / 1000
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) "%02d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    /** 毫秒 → SRT 时间戳 HH:MM:SS,mmm */
    private fun timestamp(ms: Long): String {
        val safe = ms.coerceAtLeast(0)
        val h = safe / 3_600_000
        val m = (safe % 3_600_000) / 60_000
        val s = (safe % 60_000) / 1000
        val millis = safe % 1000
        return "%02d:%02d:%02d,%03d".format(h, m, s, millis)
    }
}
