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
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import io.github.superblue6.chargecompanion.MainActivity
import io.github.superblue6.chargecompanion.R
import io.github.superblue6.chargecompanion.core.EtaStatus
import io.github.superblue6.chargecompanion.core.PowerSource
import io.github.superblue6.chargecompanion.data.LiveSnapshot
import io.github.superblue6.chargecompanion.data.MonitorSettings
import io.github.superblue6.chargecompanion.service.MonitorService
import java.util.Locale
import kotlin.math.ceil

/** Ordinary notification first. Promotion is a request; the OS owns status-bar placement. */
class ChargeNotifier(private val context: Context) {
    companion object {
        const val CHANNEL_ID = "charging_monitor_v1"
        const val NOTIFICATION_ID = 1501
    }

    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "充电监测", NotificationManager.IMPORTANCE_LOW).apply {
            description = "接电时显示电池电流与预测；待命时保留监测状态，可随时停止。"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
    }

    fun build(snapshot: LiveSnapshot?, settings: MonitorSettings): Notification {
        val reading = snapshot?.reading
        val plugged = reading != null && reading.powerSource != PowerSource.NONE && reading.powerSource != PowerSource.UNKNOWN
        val openApp = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(context, 1, Intent(context, MonitorService::class.java).setAction(MonitorService.ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val title = if (plugged) {
            val level = reading?.levelPercent?.let { "$it%" } ?: "电量未知"
            "$level · ${snapshot?.statusText ?: "正在读取"}"
        } else "监测已开启 · 等待接入电源"
        val current = currentText(reading?.currentMicroAmps)
        val temperature = reading?.temperatureDeciCelsius?.let { String.format(Locale.US, "%.1f°C", it / 10.0) } ?: "温度未知"
        val body = if (plugged) "电池侧净电流 $current · $temperature" else "待命时不轮询；若系统终止进程，请重新打开应用。"
        val details = if (plugged) {
            val estimate = snapshot?.prediction
            val range = if (estimate?.lowerBoundMs != null && estimate.upperBoundMs != null) {
                "\n经验范围 ${minutes(estimate.lowerBoundMs!!)}–${minutes(estimate.upperBoundMs!!)} 分钟（非保证）"
            } else ""
            val source = if (estimate?.status == EtaStatus.PAUSED) "暂停预测" else when (estimate?.source?.name) {
                "LEARNED" -> "本机充电记录"
                "SYSTEM" -> "系统估计充满时间"
                else -> "等待足够的充电记录"
            }
            val pauseExplanation = if (estimate?.status == EtaStatus.PAUSED) {
                "\n充电可能暂停，或持续净放电且电量未增长；系统仍可能显示充电中。"
            } else ""
            "$body\n${snapshot?.statusText ?: ""} · $source$range$pauseExplanation\n通知位置及实时更新由系统决定。"
        } else body

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_battery)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(details))
            .setContentIntent(openApp)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setColor(Color.rgb(38, 120, 97))
            .addAction(Notification.Action.Builder(null, "停止监测", stop).build())

        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (plugged) {
            builder.setSmallIcon(Icon.createWithBitmap(renderIcon(snapshot, settings.iconMode)))
            reading?.levelPercent?.let { builder.setProgress(100, it.coerceIn(0, 100), false) }
            if (Build.VERSION.SDK_INT >= 36 && settings.enableLiveUpdates) {
                // The convenience setter was added in 36.1. The documented extra is safe to
                // send with compileSdk 36; OS builds that do not support it simply keep the card.
                builder.addExtras(Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
                builder.setShortCriticalText(shortCriticalText(snapshot, settings.iconMode))
            }
        }
        return builder.build()
    }

    fun publish(snapshot: LiveSnapshot, settings: MonitorSettings): String {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return "通知权限未开启"
        }
        if (!manager.areNotificationsEnabled()) return "通知权限未开启"
        if (manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE) return "监测通知渠道已关闭"
        manager.notify(NOTIFICATION_ID, build(snapshot, settings))
        if (Build.VERSION.SDK_INT >= 36 && settings.enableLiveUpdates && snapshot.reading.powerSource != PowerSource.NONE) {
            val notification = manager.activeNotifications.firstOrNull { it.id == NOTIFICATION_ID }?.notification
            if (notification != null && notification.flags and Notification.FLAG_PROMOTED_ONGOING != 0) return "实时更新已推广"
            return "普通通知（实时更新未获系统推广）"
        }
        return "普通通知"
    }

    private fun renderIcon(snapshot: LiveSnapshot, mode: String): Bitmap {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val current = currentText(snapshot.reading.currentMicroAmps)
        val eta = etaIcon(snapshot)
        if (mode == "both") {
            drawFit(canvas, paint, current, 31f, 36f)
            drawFit(canvas, paint, eta, 73f, 36f)
        } else {
            drawFit(canvas, paint, if (mode == "current") current else eta, 60f, 52f)
        }
        return bitmap
    }

    private fun drawFit(canvas: Canvas, paint: Paint, text: String, baseline: Float, preferredSize: Float) {
        paint.textSize = preferredSize
        if (paint.measureText(text) > 91f) paint.textSize *= 91f / paint.measureText(text)
        canvas.drawText(text, 48f, baseline, paint)
    }

    private fun shortCriticalText(snapshot: LiveSnapshot, mode: String): String {
        val current = currentText(snapshot.reading.currentMicroAmps)
        val eta = etaIcon(snapshot)
        return when (mode) {
            "current" -> current.take(7)
            "eta" -> eta.take(7)
            else -> (current + eta).takeIf { it.length <= 7 } ?: eta.take(7)
        }
    }

    private fun etaIcon(snapshot: LiveSnapshot): String = when (snapshot.prediction?.status) {
        EtaStatus.ESTIMATING -> snapshot.prediction.remainingTimeMs?.let { "${minutes(it)}m" } ?: "--"
        EtaStatus.SYSTEM_FULL -> "FULL"
        EtaStatus.TARGET_REACHED -> "${snapshot.prediction.targetPercent}%"
        EtaStatus.PAUSED -> "PAUS"
        else -> "--"
    }

    private fun currentText(currentMicroAmps: Long?): String = currentMicroAmps?.let {
        String.format(Locale.US, "%.1fA", it / 1_000_000.0)
    } ?: "--A"

    private fun minutes(timeMs: Long): Long = ceil(timeMs.coerceAtLeast(0) / 60_000.0).toLong().coerceAtLeast(1)
}
