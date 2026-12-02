package io.github.superblue6.chargecompanion.island

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import io.github.superblue6.chargecompanion.MainActivity
import io.github.superblue6.chargecompanion.core.PowerSource
import io.github.superblue6.chargecompanion.data.AppRuntime
import io.github.superblue6.chargecompanion.data.AppSettings
import io.github.superblue6.chargecompanion.data.LiveSnapshot
import io.github.superblue6.chargecompanion.notification.ChargeNotifier
import io.github.superblue6.chargecompanion.service.MonitorService
import io.github.superblue6.chargecompanion.ui.ChargingIslandView
import java.util.Locale

/** An opt-in visual overlay. No accessibility events, window contents or gestures are requested. */
class ChargingIslandService : AccessibilityService() {
    companion object {
        const val PREFERENCES = "custom_charging_island"
        const val KEY_ENABLED = "enabled"
        @Volatile var connected = false
            private set
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var windows: WindowManager
    private lateinit var preferences: SharedPreferences
    private var root: LinearLayout? = null
    private var island: ChargingIslandView? = null
    private var details: LinearLayout? = null
    private var expanded = false
    private var receiverRegistered = false
    private val update = Runnable { render() }
    private val collapse = Runnable { expanded = false; render() }
    private val presentationChanged: () -> Unit = {
        main.removeCallbacks(update)
        main.post(update)
    }
    private val preferenceChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> presentationChanged() }
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { presentationChanged() }
    }

    override fun onServiceConnected() {
        windows = getSystemService(WindowManager::class.java)
        preferences = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        preferences.registerOnSharedPreferenceChangeListener(preferenceChanged)
        connected = true
        AppRuntime.islandPresentationChanged = presentationChanged
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenReceiver, filter)
        receiverRegistered = true
        render()
    }

    private fun currentSnapshot(): LiveSnapshot? = if (AppRuntime.islandPreviewActive)
        AppRuntime.islandPreviewSnapshot else AppRuntime.latest

    private fun render() {
        if (!connected || !::windows.isInitialized) return
        val snapshot = currentSnapshot()
        val simulated = AppRuntime.islandPreviewActive
        val power = getSystemService(PowerManager::class.java)
        val allowed = preferences.getBoolean(KEY_ENABLED, true) && power.isInteractive &&
            !getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
            resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
            (simulated || (MonitorService.isRunning && AppSettings(this).isMonitoringEnabled()))
        val fresh = simulated || snapshot?.reading?.elapsedRealtimeMs?.let {
            SystemClock.elapsedRealtime() - it in 0..90_000
        } == true
        if (!allowed || !fresh || snapshot == null || snapshot.errorMessage != null ||
            snapshot.reading.powerSource in setOf(PowerSource.NONE, PowerSource.UNKNOWN)) {
            removeOverlay()
            return
        }
        if (root == null) {
            val content = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                clipChildren = false
            }
            island = ChargingIslandView(this).apply {
                cameraGapDp = 34f
                setOnClickListener {
                    expanded = !expanded
                    render()
                    main.removeCallbacks(collapse)
                    if (expanded) main.postDelayed(collapse, 10_000)
                }
            }
            content.addView(island, LinearLayout.LayoutParams(dp(184), dp(36)))
            details = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(16), dp(20), dp(12))
                background = GradientDrawable().apply {
                    setColor(Color.rgb(16, 40, 33)); cornerRadius = dp(22).toFloat()
                }
            }
            content.addView(details, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            try {
                windows.addView(content, layoutParameters())
                root = content
                setVisible(true)
            } catch (failure: RuntimeException) {
                island = null; details = null
                Log.w("ChargingIsland", "Overlay could not be attached", failure)
                return
            }
        }
        island?.setSnapshot(snapshot, simulated)
        island?.setMotionEnabled(!power.isPowerSaveMode)
        updateDetails(snapshot, simulated)
        root?.let { windows.updateViewLayout(it, layoutParameters()) }
        // Expire a disconnected monitor's last value instead of leaving a stale island forever.
        main.removeCallbacks(update)
        if (!simulated) main.postDelayed(update, 91_000)
    }

    private fun layoutParameters(): WindowManager.LayoutParams {
        @Suppress("DEPRECATION")
        val screenWidth = if (Build.VERSION.SDK_INT >= 30) windows.currentWindowMetrics.bounds.width()
            else resources.displayMetrics.widthPixels
        val cutout = if (Build.VERSION.SDK_INT >= 30)
            windows.currentWindowMetrics.windowInsets.displayCutout?.boundingRects?.firstOrNull { it.top == 0 }
            else null
        val cameraX = cutout?.centerX() ?: screenWidth / 2
        val cameraY = cutout?.centerY() ?: dp(22)
        val width = dp(if (expanded) 320 else 184).coerceAtMost(screenWidth - dp(24))
        val safeX = (cameraX - screenWidth / 2).coerceIn(-(screenWidth - width) / 2, (screenWidth - width) / 2)
        return WindowManager.LayoutParams(width, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = safeX
            y = (cameraY - dp(18)).coerceAtLeast(0)
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            setTitle("Charging companion custom island")
        }
    }

    private fun updateDetails(snapshot: LiveSnapshot, simulated: Boolean) {
        details?.apply {
            visibility = if (expanded) View.VISIBLE else View.GONE
            if (!expanded) return@apply
            removeAllViews()
            addView(text(if (simulated) "模拟充电 · 非真实读数" else "本次充电", 16f))
            addView(text(snapshot.statusText, 13f))
            val temperature = snapshot.reading.temperatureDeciCelsius?.let { String.format(Locale.US, "%.1f °C", it / 10.0) } ?: "暂无数据"
            addView(text("电池温度  $temperature", 13f))
            addView(text(if (simulated) "速度来源  模拟数据" else "速度来源  ${when (snapshot.chargeRate?.source?.name) {
                "CHARGE_COUNTER" -> "电荷计数变化"; "CURRENT" -> "电池净电流折算"; else -> "等待数据"
            }}", 13f))
            addView(Button(this@ChargingIslandService).apply {
                text = if (simulated) "返回模拟预览" else "查看充电曲线"
                isAllCaps = false
                setOnClickListener {
                    expanded = false; render()
                    val destination = if (simulated) Intent().setClassName(packageName,
                        "io.github.superblue6.chargecompanion.debug.IslandPreviewActivity")
                        else Intent(this@ChargingIslandService, MainActivity::class.java)
                    startActivity(destination.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }, LinearLayout.LayoutParams(-1, dp(48)))
        }
    }

    private fun text(value: String, size: Float) = TextView(this).apply {
        text = value; textSize = size; setTextColor(Color.rgb(222, 247, 235))
        setPadding(0, dp(3), 0, dp(3))
    }

    private fun setVisible(visible: Boolean) {
        if (AppRuntime.customIslandVisible == visible) return
        AppRuntime.customIslandVisible = visible
        val simulated = AppRuntime.islandPreviewActive
        val snapshot = currentSnapshot() ?: return
        if (!simulated && !MonitorService.isRunning) return
        // Keep the ordinary notification, but avoid putting a second charging island underneath.
        val settings = AppSettings(this).read().let { if (simulated)
            it.copy(targetPercent = 100, iconMode = "both", enableLiveUpdates = true) else it }
        val notifier = if (simulated) ChargeNotifier(this, "island_preview_v1", NotificationManager.IMPORTANCE_DEFAULT)
            else ChargeNotifier(this)
        getSystemService(NotificationManager::class.java).notify(if (simulated) 1502 else ChargeNotifier.NOTIFICATION_ID,
            notifier.build(snapshot, settings, simulated))
    }

    private fun removeOverlay() {
        main.removeCallbacks(collapse)
        expanded = false
        island?.setMotionEnabled(false)
        root?.let { runCatching { windows.removeViewImmediate(it) } }
        root = null; island = null; details = null
        setVisible(false)
    }

    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); presentationChanged() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() { removeOverlay() }
    override fun onDestroy() {
        connected = false
        if (AppRuntime.islandPresentationChanged === presentationChanged) AppRuntime.islandPresentationChanged = null
        if (::preferences.isInitialized) preferences.unregisterOnSharedPreferenceChangeListener(preferenceChanged)
        if (receiverRegistered) unregisterReceiver(screenReceiver)
        removeOverlay()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
