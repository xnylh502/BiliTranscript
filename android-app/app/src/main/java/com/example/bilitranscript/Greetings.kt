package com.example.bilitranscript

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 首页动态问候语（参考 Codex / Claude / link-downloader 风格的温暖细节）：
 * 根据系统时段、星期与节假日挑出自然简洁的一句问候。
 */
object Greetings {

    private data class Period(val from: Int, val to: Int, val texts: List<String>)

    private val periods = listOf(
        Period(0, 5, listOf("夜深了，来提一条文案？", "还没睡呀，记得早点休息", "深夜灵感时刻，贴链接即可开提")),
        Period(5, 9, listOf("早上好，今天想扒哪条视频？", "早安，新的一天从好文案开始", "清晨好，离线 AI 已就绪")),
        Period(9, 12, listOf("上午好，粘贴链接马上转文字", "上午好，有好视频要记笔记吗？")),
        Period(12, 14, listOf("中午好，午休刷到好视频了吗？", "午安，贴一条链接帮你速读")),
        Period(14, 18, listOf("下午好，来杯下午茶配好文案", "下午好，本地模型随时待命")),
        Period(18, 23, listOf("晚上好，今晚想提哪条视频文案？", "辛苦一天了，把视频变成文字吧", "晚上好，离线听写极速出稿")),
        Period(23, 24, listOf("夜深了，早点休息哦", "睡前最后一条视频文案？"))
    )

    private val fixedHolidays = listOf(
        Triple(1 to 1, 1, "新年快乐，愿今年好内容不断"),
        Triple(5 to 1, 5, "五一假期愉快，刷到好视频随时存"),
        Triple(10 to 1, 7, "国庆假期愉快，粘贴链接一键出稿"),
        Triple(12 to 24, 1, "平安夜快乐，温暖离线伴你创作"),
        Triple(12 to 25, 1, "圣诞快乐，今天想提取哪条视频？"),
        Triple(12 to 31, 1, "跨年快乐，记录今年的最后一个灵感")
    )

    fun pick(now: LocalDateTime = LocalDateTime.now(), seed: Int = now.hour * 31 + now.dayOfYear): String {
        val today = now.toLocalDate()
        for ((md, days, text) in fixedHolidays) {
            val start = LocalDate.of(today.year, md.first, md.second)
            if (!today.isBefore(start) && today.isBefore(start.plusDays(days.toLong()))) {
                return text
            }
        }
        val pool = periods.firstOrNull { now.hour in it.from until it.to }?.texts
            ?: listOf("欢迎回来，粘贴链接即刻提取")
        val idx = (seed and Int.MAX_VALUE) % pool.size
        return pool[idx]
    }
}
