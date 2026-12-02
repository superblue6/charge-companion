package io.github.superblue6.chargecompanion.debug

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.superblue6.chargecompanion.R
import io.github.superblue6.chargecompanion.data.AppSettings
import io.github.superblue6.chargecompanion.service.MonitorService
import io.github.superblue6.chargecompanion.data.AppRuntime
import io.github.superblue6.chargecompanion.ui.ChargingIslandView

/** This entry point is deliberately absent from the release source set. */
class IslandPreviewActivity : Activity() {
    companion object {
        const val ACTION_STOP_PREVIEW = "STOP_PREVIEW"
        const val EXTRA_SCENARIO = "scenario"
        internal const val PREFERENCES = "island_preview"
        internal const val KEY_ACTIVE = "active"
        private const val KEY_WAS_MONITORING = "was_monitoring"
        private const val PERMISSION_REQUEST = 41
    }

    private val previewPreferences by lazy { getSharedPreferences(PREFERENCES, MODE_PRIVATE) }
    private lateinit var status: TextView
    private var pendingIntent: Intent? = null
    private var awaitingPermission = false
    private var resumed = false
    private lateinit var islandView: ChargingIslandView
    private val uiHandler = Handler(Looper.getMainLooper())
    private val redrawPreview = object : Runnable {
        override fun run() {
            islandView.setMotionEnabled(!getSystemService(android.os.PowerManager::class.java).isPowerSaveMode)
            islandView.setSnapshot(AppRuntime.islandPreviewSnapshot, true)
            uiHandler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildContent()
        if (savedInstanceState != null && !previewPreferences.getBoolean(KEY_ACTIVE, false)) {
            status.text = "模拟预览未运行。选择场景开始预览。"
        } else {
            pendingIntent = intent
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingIntent = intent
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        islandView.setMotionEnabled(true)
        uiHandler.removeCallbacks(redrawPreview)
        uiHandler.post(redrawPreview)
        // Restoring the real foreground service must originate from a visible activity.
        consumePendingIntent()
    }

    override fun onPause() {
        resumed = false
        uiHandler.removeCallbacks(redrawPreview)
        islandView.setMotionEnabled(false)
        // The preview intentionally stays active while the user observes the home screen.
        super.onPause()
    }

    private fun consumePendingIntent() {
        val request = pendingIntent ?: return
        if (request.hasExtra("native_island")) {
            io.github.superblue6.chargecompanion.data.AppRuntime.preferNativeIslandPreview =
                request.getBooleanExtra("native_island", false)
        }
        if (request.hasExtra("animate_island")) {
            io.github.superblue6.chargecompanion.data.AppRuntime.animateIslandPreview =
                request.getBooleanExtra("animate_island", false)
        }
        if (request.action == ACTION_STOP_PREVIEW) {
            pendingIntent = null
            finishPreview()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            if (!awaitingPermission) {
                awaitingPermission = true
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), PERMISSION_REQUEST)
            }
            return
        }
        pendingIntent = null
        startPreview(request.getStringExtra(EXTRA_SCENARIO)
            ?: previewPreferences.getString(EXTRA_SCENARIO, "balanced")
            ?: "balanced")
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != PERMISSION_REQUEST) return
        awaitingPermission = false
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            // The permission dialog may return before onResume; process it when visible.
            if (resumed) consumePendingIntent()
        } else {
            pendingIntent = null
            status.text = "通知权限未开启，无法观察灵动岛。允许通知后可重新选择场景。"
        }
    }

    private fun startPreview(requestedScenario: String) {
        val scenario = IslandPreviewService.normalizeScenario(requestedScenario)
        if (!previewPreferences.getBoolean(KEY_ACTIVE, false)) {
            previewPreferences.edit()
                .putBoolean(KEY_ACTIVE, true)
                .putBoolean(KEY_WAS_MONITORING, AppSettings(this).isMonitoringEnabled())
                .apply()
        }
        previewPreferences.edit().putString(EXTRA_SCENARIO, scenario).apply()
        MonitorService.stop(this)
        try {
            startForegroundService(Intent(this, IslandPreviewService::class.java)
                .putExtra(EXTRA_SCENARIO, scenario))
            status.text = getString(R.string.island_preview_running, IslandPreviewService.scenarioDescription(scenario))
        } catch (failure: RuntimeException) {
            status.text = getString(R.string.island_preview_failed, failure.message ?: failure.javaClass.simpleName)
        }
    }

    @SuppressLint("ImplicitSamInstance") // stopService matches this explicit component, not Intent identity.
    private fun finishPreview() {
        AppRuntime.islandPreviewActive = false
        AppRuntime.islandPreviewSnapshot = null
        io.github.superblue6.chargecompanion.data.AppRuntime.preferNativeIslandPreview = false
        io.github.superblue6.chargecompanion.data.AppRuntime.animateIslandPreview = false
        stopService(Intent(this, IslandPreviewService::class.java))
        val active = previewPreferences.getBoolean(KEY_ACTIVE, false)
        val wasMonitoring = previewPreferences.getBoolean(KEY_WAS_MONITORING, false)
        if (active && wasMonitoring) {
            try {
                MonitorService.start(this)
            } catch (failure: RuntimeException) {
                status.text = "模拟已停止，但监测恢复失败。请保持应用在前台，点击“结束预览并恢复监测”重试。"
                return
            }
        }
        previewPreferences.edit().clear().apply()
        status.text = if (active && wasMonitoring) "模拟预览已结束，已恢复真实监测。" else "模拟预览已结束，监测保持关闭。"
    }

    private fun buildContent() {
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val foreground = if (night) 0xfff1f5f3.toInt() else 0xff182720.toInt()
        val surface = if (night) 0xff101b16.toInt() else 0xfff4f7f5.toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            setBackgroundColor(surface)
        }
        val scroll = ScrollView(this).apply { addView(content) }
        if (Build.VERSION.SDK_INT >= 30) {
            scroll.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        content.addView(TextView(this).apply {
            text = "灵动岛模拟预览"
            textSize = 25f
            setTextColor(foreground)
            setPadding(0, 0, 0, dp(12))
        })
        content.addView(TextView(this).apply {
            text = "仅调试版 · 所有场景均为模拟值，与手机实际电池状态无关。预览期间暂停真实监测，模拟值不进入历史记录。"
            textSize = 15f
            setTextColor(foreground)
            setPadding(0, 0, 0, dp(16))
        })
        islandView = ChargingIslandView(this).apply { cameraGapDp = 34f }
        content.addView(islandView, LinearLayout.LayoutParams(dp(184), dp(36)).apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(16)
        })
        content.addView(Button(this).apply {
            text = "在状态栏启用这版充电岛"
            setOnClickListener { startActivity(Intent(this@IslandPreviewActivity,
                io.github.superblue6.chargecompanion.island.IslandSettingsActivity::class.java)) }
        }, LinearLayout.LayoutParams(-1, dp(52)))
        status = TextView(this).apply {
            textSize = 16f
            setTextColor(foreground)
            setPadding(0, 0, 0, dp(16))
        }
        content.addView(status)
        listOf(
            "balanced" to "均衡 balanced · 56.7 mAh/m · 26分钟",
            "fast" to "快速 fast · 135.8 mAh/m · 12分钟",
            "slow" to "慢速 slow · 20.0 mAh/m · 75分钟",
            "paused" to "暂停 paused · 不显示剩余时间",
            "full" to "充满 full · 已充满"
        ).forEach { (scenario, title) ->
            content.addView(Button(this).apply {
                text = title
                isAllCaps = false
                setOnClickListener {
                    pendingIntent = Intent().putExtra(EXTRA_SCENARIO, scenario)
                    consumePendingIntent()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        content.addView(Button(this).apply {
            text = "结束预览并恢复监测"
            setOnClickListener {
                pendingIntent = null
                finishPreview()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(16)
        })
        setContentView(scroll)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
