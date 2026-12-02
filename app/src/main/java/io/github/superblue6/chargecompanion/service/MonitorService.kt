package io.github.superblue6.chargecompanion.service

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Bundle
import android.os.SystemClock
import android.net.Uri
import android.provider.Settings
import android.util.Log
import io.github.superblue6.chargecompanion.core.BatteryReading
import io.github.superblue6.chargecompanion.core.ChargeState
import io.github.superblue6.chargecompanion.core.ChargeRateEstimator
import io.github.superblue6.chargecompanion.core.EtaEngine
import io.github.superblue6.chargecompanion.core.EtaPrediction
import io.github.superblue6.chargecompanion.core.EtaStatus
import io.github.superblue6.chargecompanion.core.PowerSource
import io.github.superblue6.chargecompanion.core.PredictionTarget
import io.github.superblue6.chargecompanion.data.AppRuntime
import io.github.superblue6.chargecompanion.data.AppSettings
import io.github.superblue6.chargecompanion.data.BatteryReader
import io.github.superblue6.chargecompanion.data.BatteryStore
import io.github.superblue6.chargecompanion.data.LiveSnapshot
import io.github.superblue6.chargecompanion.data.MonitorSettings
import io.github.superblue6.chargecompanion.notification.ChargeNotifier
import kotlin.math.ceil

class MonitorService : Service() {
    companion object {
        const val ACTION_START = "io.github.superblue6.chargecompanion.START"
        const val ACTION_STOP = "io.github.superblue6.chargecompanion.STOP"
        const val ACTION_REFRESH = "io.github.superblue6.chargecompanion.REFRESH"
        @Volatile var isRunning: Boolean = false
            private set

        /** Start from a visible user action. Android may reject starts from the background. */
        fun start(context: Context) {
            val settings = AppSettings(context)
            settings.setMonitoringEnabled(true)
            try {
                context.startForegroundService(Intent(context, MonitorService::class.java).setAction(ACTION_START))
            } catch (failure: RuntimeException) {
                settings.setMonitoringEnabled(false)
                settings.recordError("无法启动监测，请在应用前台重试并检查系统后台限制。")
                throw failure
            }
        }

        fun stop(context: Context) {
            AppSettings(context).setMonitoringEnabled(false)
            context.stopService(Intent(context, MonitorService::class.java))
        }

        fun refresh(context: Context, reloadHistory: Boolean = false) {
            if (isRunning) context.startService(Intent(context, MonitorService::class.java).setAction(ACTION_REFRESH)
                .putExtra("reload_history", reloadHistory))
        }
    }

    private lateinit var workerThread: HandlerThread
    private lateinit var worker: Handler
    private lateinit var preferences: AppSettings
    private lateinit var reader: BatteryReader
    private lateinit var notifier: ChargeNotifier
    private lateinit var store: BatteryStore
    private lateinit var engine: EtaEngine
    private val chargeRateEstimator = ChargeRateEstimator()
    private var initialized = false
    private var initializationRequested = false
    private var receiverRegistered = false
    @Volatile private var destroyed = false
    private var activeSessionId: Long? = null
    private var currentPlugSessionId: Long? = null
    private var completedOnCurrentPlug = false
    private var previousReading: BatteryReading? = null
    private var plannedIntervalMs = 5_000L
    private val poll = Runnable { sampleNow() }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!initialized || destroyed) return
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                val old = previousReading
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                val newState = when (status) {
                    BatteryManager.BATTERY_STATUS_CHARGING -> ChargeState.CHARGING
                    BatteryManager.BATTERY_STATUS_FULL -> ChargeState.FULL
                    BatteryManager.BATTERY_STATUS_NOT_CHARGING -> ChargeState.NOT_CHARGING
                    BatteryManager.BATTERY_STATUS_DISCHARGING -> ChargeState.DISCHARGING
                    else -> ChargeState.UNKNOWN
                }
                val isNowPlugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                val wasPlugged = old?.let { isPlugged(it) } == true
                val sinceLast = old?.let { SystemClock.elapsedRealtime() - it.elapsedRealtimeMs } ?: Long.MAX_VALUE
                // Ordinary battery broadcasts can be frequent. State transitions are immediate;
                // telemetry-only broadcasts respect the current sampling cadence.
                if (old?.chargeState == newState && isNowPlugged == wasPlugged && sinceLast < plannedIntervalMs) return
            }
            sampleNow()
        }
    }

    override fun onCreate() {
        super.onCreate()
        preferences = AppSettings(this)
        reader = BatteryReader(this)
        notifier = ChargeNotifier(this)
        workerThread = HandlerThread("charging-observer").apply { start() }
        worker = Handler(workerThread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            preferences.setMonitoringEnabled(false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null && !preferences.isMonitoringEnabled()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!isRunning) {
            val notification = notifier.build(null, preferences.read())
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ChargeNotifier.NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(ChargeNotifier.NOTIFICATION_ID, notification)
            }
            isRunning = true
            preferences.recordError(null)
        }
        if (!initializationRequested) {
            initializationRequested = true
            worker.post { initialize() }
        } else {
            val reloadHistory = intent?.action == ACTION_REFRESH && intent.getBooleanExtra("reload_history", false)
            worker.post {
                if (!initialized) return@post
                if (reloadHistory) engine.mergeHistory(store.loadSegments())
                sampleNow()
            }
        }
        return START_STICKY
    }

    private fun initialize() {
        if (destroyed) return
        try {
            store = BatteryStore.get(this)
            store.closeInterruptedSessions()
            engine = EtaEngine(initialSegments = store.loadSegments())
            if (Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)) {
                AppRuntime.xiaomiFocusProtocol = Settings.System.getInt(contentResolver, "notification_focus_protocol", 0)
                // Xiaomi documents this package-scoped read-only capability query. Execute
                // under this app's own identity, off the main thread; never change the switch.
                AppRuntime.xiaomiFocusPermission = runCatching {
                    contentResolver.call(Uri.parse("content://miui.statusbar.notification.public"),
                        "canShowFocus", null, Bundle().apply { putString("package", packageName) })
                        ?.getBoolean("canShowFocus", false)
                }.getOrNull()
                Log.i("ChargeCompanion", "XiaomiFocusPermission=${AppRuntime.xiaomiFocusPermission}")
            }
            initialized = true
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(receiver, filter, null, worker, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(receiver, filter, null, worker)
            }
            receiverRegistered = true
            sampleNow()
        } catch (failure: Exception) {
            reportFailure("无法初始化本地监测，记录尚未开始。", failure)
            stopSelf()
        }
    }

    private fun sampleNow() {
        if (!initialized || destroyed) return
        worker.removeCallbacks(poll)
        val settings = preferences.read()
        try {
            val raw = reader.read(settings)
            val reading = raw.reading
            val plugged = isPlugged(reading)
            val old = previousReading
            val sourceChanged = old != null && (old.powerSource != reading.powerSource || old.profileId != reading.profileId)
            if (sourceChanged) {
                if (activeSessionId != null && plugged) closeActive(reading, "power_source_or_profile_changed")
                currentPlugSessionId = null
                completedOnCurrentPlug = false
            }
            if (!plugged) {
                closeActive(reading, if (reading.powerSource == PowerSource.NONE) "unplugged" else "power_source_unavailable")
                currentPlugSessionId = null
                completedOnCurrentPlug = false
            } else if (activeSessionId == null && (!completedOnCurrentPlug || reading.chargeState == ChargeState.CHARGING)) {
                activeSessionId = store.beginSession(reading)
                currentPlugSessionId = activeSessionId
                completedOnCurrentPlug = false
            }

            val result = engine.record(reading, settings.targetPercent)
            val delta = old?.let { reading.elapsedRealtimeMs - it.elapsedRealtimeMs }
            val gap = delta?.takeIf {
                plugged && old?.let { previous -> isPlugged(previous) } == true && !sourceChanged &&
                    it > 120_000L
            }
            var snapshot = LiveSnapshot(
                reading = reading,
                rawCurrentMicroAmps = raw.rawCurrentMicroAmps,
                prediction = result.prediction,
                sessionId = currentPlugSessionId,
                statusText = statusText(result.prediction),
                samplingGapMs = gap,
                chargeRate = chargeRateEstimator.observe(reading)
            )
            activeSessionId?.let { store.recordSample(it, snapshot, result.segmentsAdded) }
            if (plugged && reading.chargeState == ChargeState.FULL) {
                closeActive(reading, "system_full", completed = true)
                completedOnCurrentPlug = true
            }
            previousReading = reading
            val notificationMode = notifier.publish(snapshot, settings)
            snapshot = snapshot.copy(notificationMode = notificationMode)
            AppRuntime.latest = snapshot
            preferences.recordError(null)
            if (plugged) {
                plannedIntervalMs = intervalMs(reading, settings)
                // No wake lock, exact alarm, or high-frequency wakeups: elapsed time records real sleep gaps.
                worker.postDelayed(poll, plannedIntervalMs)
            }
        } catch (failure: Exception) {
            reportFailure("本次读取或保存失败；保留已有记录，稍后重试。", failure)
            // A failed first read has no previous power state. Retry it as well; a successful
            // unplugged read returns to broadcast-only standby without scheduling another poll.
            if (!destroyed) worker.postDelayed(poll, 30_000L)
        }
    }

    private fun intervalMs(reading: BatteryReading, settings: MonitorSettings): Long {
        val seconds = if (reading.isScreenOn) settings.screenOnIntervalSeconds else settings.screenOffIntervalSeconds
        return if (reading.chargeState == ChargeState.FULL || reading.chargeState == ChargeState.NOT_CHARGING) {
            maxOf(30, seconds) * 1_000L
        } else seconds * 1_000L
    }

    private fun closeActive(reading: BatteryReading?, reason: String, completed: Boolean = false) {
        activeSessionId?.let { store.closeSession(it, reading, reason, completed) }
        activeSessionId = null
    }

    private fun reportFailure(message: String, failure: Exception) {
        Log.e("ChargeCompanion", message, failure)
        preferences.recordError(message)
        AppRuntime.latest = AppRuntime.latest?.copy(errorMessage = message, statusText = "监测异常")
    }

    override fun onDestroy() {
        destroyed = true
        isRunning = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        worker.removeCallbacksAndMessages(null)
        worker.post {
            try {
                if (receiverRegistered) {
                    unregisterReceiver(receiver)
                    receiverRegistered = false
                }
                if (initialized) closeActive(previousReading, if (preferences.isMonitoringEnabled()) "service_stopped" else "user_stopped")
                AppRuntime.latest = AppRuntime.latest?.copy(prediction = null, statusText = "监测已停止", notificationMode = "已停止")
            } catch (failure: Exception) {
                Log.w("ChargeCompanion", "Could not finish monitoring cleanup", failure)
            } finally {
                workerThread.quitSafely()
            }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun isPlugged(reading: BatteryReading): Boolean = reading.powerSource !in setOf(PowerSource.NONE, PowerSource.UNKNOWN)

    private fun statusText(prediction: EtaPrediction): String = when (prediction.status) {
        EtaStatus.ESTIMATING -> {
            val minutes = prediction.remainingTimeMs?.let { ceil(it / 60_000.0).toLong().coerceAtLeast(1) }
            val target = if (prediction.target == PredictionTarget.SYSTEM_FULL) "系统充满" else "${prediction.targetPercent}%"
            if (minutes == null) "正在估算" else "约 $minutes 分钟至$target"
        }
        EtaStatus.TARGET_REACHED -> "已达到 ${prediction.targetPercent}%"
        EtaStatus.SYSTEM_FULL -> "系统已报告充满"
        EtaStatus.NOT_PLUGGED -> "未接入电源"
        EtaStatus.PAUSED -> "暂未有效充电 · 暂不估时"
        EtaStatus.LEARNING -> "正在学习充电曲线"
        EtaStatus.DATA_UNAVAILABLE -> "电池数据暂不可用"
    }
}
