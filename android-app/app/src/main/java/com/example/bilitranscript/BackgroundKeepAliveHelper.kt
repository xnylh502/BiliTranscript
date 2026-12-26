package com.example.bilitranscript

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * 后台高速下载保活状态与权限引导助手：
 *  - 检测电池优化白名单（防系统 Doze / 厂商墓碑冻结 Socket）
 *  - 检测通知权限（保障 Android 13+ 前台下载服务通知可见，不被静默降级）
 *  - 识别主流国产/海外手机厂商并给出精准的一句话后台保活指引
 */
data class BackgroundKeepAliveStatus(
    val ignoringBatteryOptimizations: Boolean,
    val notificationsGranted: Boolean,
    val manufacturerLabel: String,
    val oemHint: String
) {
    val isAllReady: Boolean get() = ignoringBatteryOptimizations && notificationsGranted
}

object BackgroundKeepAliveHelper {

    fun inspect(context: Context): BackgroundKeepAliveStatus {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoring = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching { pm?.isIgnoringBatteryOptimizations(context.packageName) == true }.getOrDefault(false)
        } else true

        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else true

        val mfg = Build.MANUFACTURER.orEmpty()
        return BackgroundKeepAliveStatus(
            ignoringBatteryOptimizations = ignoring,
            notificationsGranted = notifGranted,
            manufacturerLabel = mfg.ifBlank { "Android" },
            oemHint = oemHintFor(mfg)
        )
    }

    internal fun oemHintFor(manufacturer: String): String = when (manufacturer.lowercase()) {
        "xiaomi", "redmi", "poco" ->
            "小米/澎湃 OS：建议在「应用信息 → 省电策略」选择「无限制」，并开启「允许后台联网」防墓碑断流。"
        "oppo", "oneplus", "realme" ->
            "OPPO / 一加 / 真我：建议在「应用信息 → 耗电管理」开启「允许完全后台行为」与「允许自启动」。"
        "vivo", "iqoo" ->
            "vivo / iQOO：建议在「应用信息 → 耗电」选择「允许后台高耗电」，防息屏暂停下载。"
        "huawei", "honor" ->
            "华为 / 荣耀：建议在「应用启动管理」关闭自动管理，手动允许「后台活动」。"
        "samsung" ->
            "三星 OneUI：建议在「电池」中选择「不受限制」，防止息屏后网络降速。"
        else ->
            "开启「忽略电池优化」与下载通知权限后，切换后台或锁屏也能保持 8 路全速断点下载不中断。"
    }

    /** 构造系统「忽略电池优化」一键授权弹窗 Intent（带通用设置页兜底）。 */
    @SuppressLint("BatteryLife")
    fun requestIgnoreBatteryIntent(context: Context): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (direct.resolveActivity(context.packageManager) != null) return direct
            return Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return openAppDetailsIntent(context)
    }

    /** 打开本应用系统详情页（方便用户配置厂商自启动/省电白名单/通知权限）。 */
    fun openAppDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
}
