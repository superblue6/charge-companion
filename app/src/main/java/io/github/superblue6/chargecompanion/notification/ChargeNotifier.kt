package io.github.superblue6.chargecompanion.notification

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import io.github.superblue6.chargecompanion.MainActivity
import io.github.superblue6.chargecompanion.R
import io.github.superblue6.chargecompanion.core.EtaStatus
import io.github.superblue6.chargecompanion.core.PowerSource
import io.github.superblue6.chargecompanion.data.LiveSnapshot
import io.github.superblue6.chargecompanion.data.AppRuntime
import io.github.superblue6.chargecompanion.data.MonitorSettings
import io.github.superblue6.chargecompanion.service.MonitorService
import java.util.Locale
import kotlin.math.ceil

/** Ordinary notification first. Promotion is a request; the OS owns status-bar placement. */
class ChargeNotifier(
    private val context: Context,
    private val channelId: String = CHANNEL_ID,
    private val channelImportance: Int = NotificationManager.IMPORTANCE_LOW
) {
    companion object {
        const val CHANNEL_ID = "charging_monitor_v1"
        const val NOTIFICATION_ID = 1501
    }

    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(NotificationChannel(channelId, if (channelId == CHANNEL_ID) "充电监测" else "灵动岛模拟预览", channelImportance).apply {
            description = "接电时显示每分钟充入量与剩余时间；待命时保留监测状态，可随时停止。"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
    }

    fun build(snapshot: LiveSnapshot?, settings: MonitorSettings, preview: Boolean = false): Notification {
        val reading = snapshot?.reading
        val plugged = reading != null && isPlugged(reading.powerSource)
        val current = reading?.currentMicroAmps
        val voltage = reading?.voltageMilliVolts
        val power = if (current != null && voltage != null && voltage > 0) {
            String.format(Locale.US, "%.1f", (current / 1_000_000.0) * (voltage / 1_000.0))
        } else null
        val openIntent = if (preview) Intent().setClassName(context.packageName,
            "io.github.superblue6.chargecompanion.debug.IslandPreviewActivity") else Intent(context, MainActivity::class.java)
        val openApp = PendingIntent.getActivity(context, if (preview) 20 else 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = if (preview) PendingIntent.getActivity(context, 21, Intent(openIntent).setAction("STOP_PREVIEW"), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            else PendingIntent.getService(context, 1, Intent(context, MonitorService::class.java).setAction(MonitorService.ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val rate = rateText(snapshot?.chargeRate?.microAhPerMinute)
        val title = if (plugged) {
            val level = reading?.levelPercent?.let { "$it%" } ?: "电量未知"
            "$level→${settings.targetPercent}% · $rate mAh/m"
        } else "等待接入电源"
        val body = if (plugged) {
            val estimate = snapshot?.prediction
            val source = if (estimate?.status == EtaStatus.ESTIMATING) when (estimate.source.name) {
                "LEARNED" -> " · 本机学习"
                "SYSTEM" -> " · 系统参考"
                "CAPACITY" -> " · 容量估算"
                "OBSERVED" -> " · 本次进度"
                "MIXED" -> " · 历史与缺口估算"
                else -> ""
            } else ""
            "${snapshot?.statusText ?: "正在读取"}$source"
        } else "监测已开启"

        val stopAction = Notification.Action.Builder(null, if (preview) "结束预览" else "停止监测", stop).build()
        val builder = Notification.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle(if (preview) "模拟 · $title" else title)
            .setContentText(body)
            .setContentIntent(openApp)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setColor(Color.rgb(38, 120, 97))
            .addAction(stopAction)

        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (plugged) {
            val island = Build.VERSION.SDK_INT >= 36 && settings.enableLiveUpdates
            builder.setSmallIcon(Icon.createWithBitmap(if (island) renderIslandIcon(snapshot, power) else renderIcon(snapshot, settings.iconMode)))
            if (Build.VERSION.SDK_INT >= 36 && settings.enableLiveUpdates) {
                if (power != null) {
                    builder.setStyle(Notification.BigTextStyle().bigText("$body\n电池功率 $power W"))
                }
                val nativePreview = preview && AppRuntime.preferNativeIslandPreview &&
                    AppRuntime.xiaomiFocusPermission == true && AppRuntime.xiaomiFocusProtocol >= 3
                // The convenience setter was added in 36.1. The documented extra is safe to
                // send with compileSdk 36; OS builds that do not support it simply keep the card.
                if (!nativePreview && !AppRuntime.customIslandVisible) builder.addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
                builder.setShortCriticalText(shortCriticalText(snapshot, settings.iconMode))
                if (nativePreview && !AppRuntime.customIslandVisible) {
                    XiaomiIslandStyle.extras(context, snapshot, settings, stopAction)?.let { builder.addExtras(it) }
                }
                if (!AppRuntime.customIslandVisible && AppRuntime.xiaomiFocusPermission == true && AppRuntime.xiaomiFocusProtocol >= 3) {
                    XiaomiIslandStyle.extras(context, snapshot, settings, stopAction)?.let { builder.addExtras(it) }
                }
            }
        }
        return builder.build()
    }

    fun publish(snapshot: LiveSnapshot, settings: MonitorSettings): String {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return "通知权限未开启"
        }
        if (!manager.areNotificationsEnabled()) return "通知权限未开启"
        if (manager.getNotificationChannel(channelId)?.importance == NotificationManager.IMPORTANCE_NONE) return "监测通知渠道已关闭"
        manager.notify(NOTIFICATION_ID, build(snapshot, settings))
        if (Build.VERSION.SDK_INT >= 36 && settings.enableLiveUpdates && isPlugged(snapshot.reading.powerSource)) {
            val notification = manager.activeNotifications.firstOrNull { it.id == NOTIFICATION_ID }?.notification
            if (notification != null && notification.flags and Notification.FLAG_PROMOTED_ONGOING != 0) return "实时更新已推广"
            return "普通通知（实时更新未获系统推广）"
        }
        return "普通通知"
    }

    private fun isPlugged(source: PowerSource): Boolean = source != PowerSource.NONE && source != PowerSource.UNKNOWN

    private fun renderIcon(snapshot: LiveSnapshot, mode: String): Bitmap {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val rate = rateText(snapshot.chargeRate?.microAhPerMinute)
        val eta = etaIcon(snapshot)
        if (mode == "both") {
            drawFit(canvas, paint, rate, 31f, 36f)
            drawFit(canvas, paint, eta, 73f, 36f)
        } else {
            drawFit(canvas, paint, if (mode == "current") rate else eta, 60f, 52f)
        }
        return bitmap
    }

    private fun drawFit(canvas: Canvas, paint: Paint, text: String, baseline: Float?, preferredSize: Float) {
        paint.textSize = preferredSize
        if (paint.measureText(text) > 91f) paint.textSize *= 91f / paint.measureText(text)
        val y = baseline ?: Rect().let { bounds ->
            paint.getTextBounds(text, 0, text.length, bounds)
            48f - bounds.exactCenterY()
        }
        canvas.drawText(text, 48f, y, paint)
    }

    /** HyperOS can size the icon slot from this bitmap's aspect ratio. */
    private fun renderIslandIcon(snapshot: LiveSnapshot, power: String?): Bitmap {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val eta = etaIcon(snapshot)
        if (power == null || eta == "--" || snapshot.prediction?.status != EtaStatus.ESTIMATING) {
            val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            drawFit(Canvas(bitmap), paint, eta, baseline = null, preferredSize = 64f)
            return bitmap
        }

        val watts = "${power}W"
        val bounds = Rect()
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = 60f
        val etaSize = paint.textSize * (96f / paint.measureText(eta)).coerceAtMost(1f)
        paint.textSize = etaSize
        val etaWidth = paint.measureText(eta)
        paint.getTextBounds(eta, 0, eta.length, bounds)
        val baseline = 48f - bounds.exactCenterY()

        paint.textSize = 48f
        paint.textSize *= (122f / paint.measureText(watts)).coerceAtMost(1f)
        val powerSize = paint.textSize
        val powerWidth = paint.measureText(watts)
        val padding = 4f
        val gap = 14f
        val width = ceil(padding * 2 + etaWidth + gap + powerWidth).toInt()
        val bitmap = Bitmap.createBitmap(width, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        paint.textSize = etaSize
        canvas.drawText(eta, padding, baseline, paint)
        paint.textSize = powerSize
        canvas.drawText(watts, padding + etaWidth + gap, baseline, paint)
        return bitmap
    }

    internal fun shortCriticalText(snapshot: LiveSnapshot, mode: String): String {
        val prediction = snapshot.prediction
        when (prediction?.status) {
            EtaStatus.SYSTEM_FULL -> return "已充满"
            EtaStatus.TARGET_REACHED -> return "已达${prediction.targetPercent}%"
            EtaStatus.PAUSED -> return "充电暂停"
            EtaStatus.NOT_PLUGGED -> return "未接电源"
            else -> Unit
        }
        val rate = shortRateText(snapshot.chargeRate?.microAhPerMinute)
        if (mode == "eta") {
            val remaining = prediction?.takeIf { it.status == EtaStatus.ESTIMATING }?.remainingTimeMs
            val eta = remaining?.let { "${minutes(it)}分" } ?: return "估算中"
            return eta.takeIf { it.length <= 7 } ?: "查看通知"
        }
        return rate
    }

    private fun etaIcon(snapshot: LiveSnapshot): String {
        val prediction = snapshot.prediction
        return when (prediction?.status) {
        EtaStatus.ESTIMATING -> prediction.remainingTimeMs?.let { "${minutes(it)}m" } ?: "--"
        EtaStatus.SYSTEM_FULL -> "FULL"
        EtaStatus.TARGET_REACHED -> "${prediction.targetPercent}%"
        EtaStatus.PAUSED -> "PAUS"
        else -> "--"
        }
    }

    private fun rateText(microAhPerMinute: Double?): String = microAhPerMinute?.takeIf { it.isFinite() }?.let {
        String.format(Locale.US, "%.1f", it / 1_000.0)
    } ?: "--"

    private fun shortRateText(microAhPerMinute: Double?): String {
        val rate = microAhPerMinute?.takeIf { it.isFinite() } ?: return "采集中"
        // Keep one decimal and the full requested unit. Seven characters is an Android
        // recommendation, not a hard limit; the device decides how the chip fits the text.
        val decimal = "${rateText(rate)}mAh/m"
        if (decimal.length <= 11) return decimal
        val whole = String.format(Locale.US, "%.0fmAh/m", rate / 1_000.0)
        return whole.takeIf { it.length <= 10 } ?: "查看通知"
    }

    private fun minutes(timeMs: Long): Long = ceil(timeMs.coerceAtLeast(0) / 60_000.0).toLong().coerceAtLeast(1)
}
