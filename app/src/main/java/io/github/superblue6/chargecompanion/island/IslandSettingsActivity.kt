package io.github.superblue6.chargecompanion.island

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import io.github.superblue6.chargecompanion.BuildConfig
import io.github.superblue6.chargecompanion.data.AppRuntime
import io.github.superblue6.chargecompanion.ui.ChargingIslandView

/** A concrete preview is available before the optional system service is enabled. */
class IslandSettingsActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var preview: ChargingIslandView
    private lateinit var status: TextView
    private val refresh = object : Runnable {
        override fun run() {
            preview.setMotionEnabled(!getSystemService(android.os.PowerManager::class.java).isPowerSaveMode)
            val simulated = AppRuntime.islandPreviewActive
            preview.setSnapshot(if (simulated) AppRuntime.islandPreviewSnapshot else AppRuntime.latest, simulated)
            status.text = when {
                !ChargingIslandService.connected -> "尚未开启状态栏显示，可先查看布局。"
                !getSharedPreferences(ChargingIslandService.PREFERENCES, MODE_PRIVATE)
                    .getBoolean(ChargingIslandService.KEY_ENABLED, true) -> "自绘充电岛已暂停。"
                AppRuntime.customIslandVisible -> if (simulated) "正在显示模拟充电岛，点击岛可展开详情。" else "正在显示充电岛，点击岛可展开详情。"
                else -> "已准备好，开始充电监测后显示；锁屏、熄屏和横屏时隐藏。"
            }
            main.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "自绘充电岛"
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(24), dp(24), dp(32))
            setBackgroundColor(Color.rgb(244, 247, 245))
        }
        val scroll = ScrollView(this).apply {
            addView(body)
            if (Build.VERSION.SDK_INT >= 30) setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom); insets
            }
        }
        body.addView(label("自绘充电岛", 26f))
        body.addView(label("剩余时间与电池功率在左，充入速度在右。单位单独缩小，保留一位小数。", 15f))
        preview = ChargingIslandView(this).apply { cameraGapDp = 34f }
        body.addView(preview, LinearLayout.LayoutParams(dp(184), dp(36)).apply { topMargin = dp(28); bottomMargin = dp(28) })
        status = label("正在读取…", 14f)
        body.addView(status)
        body.addView(label("这是本应用绘制的充电岛。开启专用无障碍服务后，才能覆盖状态栏；无需 Root，也不改变小米服务或系统网络规则。", 14f))
        body.addView(label("服务仅绘制本应用的数据，不读取屏幕、不读取其他应用通知，也不执行手势。可以随时关闭。省电模式和系统关闭动画时，保持静态显示。", 14f))
        body.addView(Button(this).apply {
            text = "前往系统开启充电岛"
            setOnClickListener {
                val intent = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").putExtra(Intent.EXTRA_COMPONENT_NAME,
                    ComponentName(this@IslandSettingsActivity, ChargingIslandService::class.java))
                runCatching { startActivity(intent) }.onFailure { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }
        }, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(20) })
        val preferences = getSharedPreferences(ChargingIslandService.PREFERENCES, MODE_PRIVATE)
        body.addView(Switch(this).apply {
            text = "显示自绘充电岛"
            minHeight = dp(52)
            isChecked = preferences.getBoolean(ChargingIslandService.KEY_ENABLED, true)
            setOnCheckedChangeListener { _, enabled -> preferences.edit().putBoolean(ChargingIslandService.KEY_ENABLED, enabled).apply() }
        }, LinearLayout.LayoutParams(-1, dp(52)))
        if (BuildConfig.DEBUG) body.addView(Button(this).apply {
            text = "使用模拟数据预览"
            setOnClickListener { startActivity(Intent().setClassName(packageName,
                "io.github.superblue6.chargecompanion.debug.IslandPreviewActivity")) }
        }, LinearLayout.LayoutParams(-1, dp(52)))
        body.addView(Button(this).apply { text = "返回"; setOnClickListener { finish() } }, LinearLayout.LayoutParams(-1, dp(52)))
        setContentView(scroll)
    }
    override fun onResume() { super.onResume(); preview.setMotionEnabled(true); main.removeCallbacks(refresh); main.post(refresh) }
    override fun onPause() { main.removeCallbacks(refresh); preview.setMotionEnabled(false); super.onPause() }
    private fun label(value: String, size: Float) = TextView(this).apply {
        text = value; textSize = size; setTextColor(Color.rgb(24, 49, 39)); setPadding(0, dp(8), 0, dp(8))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
