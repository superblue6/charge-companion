package io.github.superblue6.chargecompanion.debug

import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import io.github.superblue6.chargecompanion.core.BatteryReading
import io.github.superblue6.chargecompanion.core.ChargeRate
import io.github.superblue6.chargecompanion.core.ChargeRateSource
import io.github.superblue6.chargecompanion.core.ChargeState
import io.github.superblue6.chargecompanion.core.EtaPrediction
import io.github.superblue6.chargecompanion.core.EtaStatus
import io.github.superblue6.chargecompanion.core.PowerSource
import io.github.superblue6.chargecompanion.data.AppRuntime
import io.github.superblue6.chargecompanion.data.AppSettings
import io.github.superblue6.chargecompanion.data.LiveSnapshot
import io.github.superblue6.chargecompanion.notification.ChargeNotifier

/** Static, memory-only fixtures: no battery broadcasts, history writes, or estimator calls. */
class IslandPreviewService : Service() {
    companion object {
        const val PREVIEW_NOTIFICATION_ID = 1502
        private val scenarios = setOf("balanced", "fast", "slow", "paused", "full")

        internal fun normalizeScenario(value: String): String = value.takeIf { it in scenarios } ?: "balanced"

        internal fun scenarioDescription(value: String): String = when (value) {
            "fast" -> "快速 · 62% · 135.8 mAh/m · 8.15 A · 4.22 V · 约12分钟"
            "slow" -> "慢速 · 62% · 20.0 mAh/m · 1.20 A · 4.18 V · 约75分钟"
            "paused" -> "充电暂停 · 62% · 无剩余时间预测"
            "full" -> "已充满 · 100% · 无剩余时间预测"
            else -> "均衡 · 62% · 56.7 mAh/m · 3.40 A · 4.18 V · 约26分钟"
        }
    }

    private lateinit var notifier: ChargeNotifier
    private lateinit var workerThread: HandlerThread
    private lateinit var worker: Handler
    private val main = Handler(Looper.getMainLooper())
    private var foregroundStarted = false
    @Volatile private var destroyed = false
    @Volatile private var requestVersion = 0

    override fun onCreate() {
        super.onCreate()
        notifier = ChargeNotifier(this, "island_preview_v1", NotificationManager.IMPORTANCE_DEFAULT)
        workerThread = HandlerThread("island-preview").apply { start() }
        worker = Handler(workerThread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val active = getSharedPreferences(IslandPreviewActivity.PREFERENCES, MODE_PRIVATE)
            .getBoolean(IslandPreviewActivity.KEY_ACTIVE, false)
        if (intent == null || !active) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Preview controls are independent of the user's saved monitoring configuration.
        val settings = AppSettings(this).read().copy(targetPercent = 100, iconMode = "both", enableLiveUpdates = true)
        if (!foregroundStarted) {
            val ordinary = notifier.build(null, settings, true)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(PREVIEW_NOTIFICATION_ID, ordinary, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(PREVIEW_NOTIFICATION_ID, ordinary)
            }
            foregroundStarted = true
        }
        val scenario = normalizeScenario(intent.getStringExtra(IslandPreviewActivity.EXTRA_SCENARIO) ?: "balanced")
        val version = ++requestVersion
        worker.post {
            if (destroyed || version != requestVersion) return@post
            if (Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)) {
                AppRuntime.xiaomiFocusProtocol = runCatching {
                    Settings.System.getInt(contentResolver, "notification_focus_protocol", 0)
                }.getOrDefault(0)
                AppRuntime.xiaomiFocusPermission = runCatching {
                    contentResolver.call(Uri.parse("content://miui.statusbar.notification.public"),
                        "canShowFocus", null, Bundle().apply { putString("package", packageName) })
                        ?.getBoolean("canShowFocus", false)
                }.getOrNull()
                Log.i("IslandPreview", "XiaomiFocusPermission=${AppRuntime.xiaomiFocusPermission}, protocol=${AppRuntime.xiaomiFocusProtocol}")
            }
            if (destroyed || version != requestVersion) return@post
            val snapshot = createSnapshot(scenario)
            val notification = notifier.build(snapshot, settings, true)
            main.post {
                // Serialize publication with onDestroy so a stopped preview cannot reappear.
                if (!destroyed && version == requestVersion) {
                    AppRuntime.islandPreviewActive = true
                    AppRuntime.islandPreviewSnapshot = snapshot
                    getSystemService(NotificationManager::class.java).notify(PREVIEW_NOTIFICATION_ID, notification)
                }
            }
        }
        // Intentionally no polling: each selected scenario is a static layout fixture.
        return START_NOT_STICKY
    }

    private fun createSnapshot(scenario: String): LiveSnapshot {
        val paused = scenario == "paused"
        val full = scenario == "full"
        val rateMahPerMinute = when (scenario) {
            "fast" -> 135.8
            "slow" -> 20.0
            "balanced" -> 56.7
            else -> null
        }
        val currentUa = when (scenario) {
            "fast" -> 8_150_000L
            "slow" -> 1_200_000L
            "balanced" -> 3_400_000L
            else -> null
        }
        val minutes = when (scenario) {
            "fast" -> 12L
            "slow" -> 75L
            "balanced" -> 26L
            else -> null
        }
        return LiveSnapshot(
            reading = BatteryReading(
                elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                timestampEpochMs = System.currentTimeMillis(),
                levelPercent = if (full) 100 else 62,
                currentMicroAmps = currentUa,
                voltageMilliVolts = if (scenario == "fast") 4220 else 4180,
                powerSource = PowerSource.AC,
                chargeState = when {
                    full -> ChargeState.FULL
                    paused -> ChargeState.NOT_CHARGING
                    else -> ChargeState.CHARGING
                },
                profileId = "island_preview"
            ),
            rawCurrentMicroAmps = currentUa,
            prediction = EtaPrediction(
                status = when {
                    full -> EtaStatus.SYSTEM_FULL
                    paused -> EtaStatus.PAUSED
                    else -> EtaStatus.ESTIMATING
                },
                targetPercent = 100,
                remainingTimeMs = minutes?.times(60_000L)
            ),
            statusText = when {
                full -> "模拟 · 已充满"
                paused -> "模拟 · 充电暂停"
                else -> "模拟 · 约${minutes}分钟充满"
            },
            notificationMode = "模拟预览（非真实读数）",
            chargeRate = rateMahPerMinute?.let { ChargeRate(it * 1000.0, ChargeRateSource.CURRENT) }
        )
    }

    override fun onDestroy() {
        destroyed = true
        requestVersion++
        worker.removeCallbacksAndMessages(null)
        main.removeCallbacksAndMessages(null)
        workerThread.quitSafely()
        AppRuntime.islandPreviewSnapshot = null
        AppRuntime.islandPreviewActive = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
