package io.github.superblue6.chargecompanion

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import io.github.superblue6.chargecompanion.core.*
import io.github.superblue6.chargecompanion.data.*
import io.github.superblue6.chargecompanion.service.MonitorService
import io.github.superblue6.chargecompanion.ui.ChargeTrendView
import io.github.superblue6.chargecompanion.ui.LevelMeter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.ceil

/** Small native interface: all readings are real; an empty history is never filled with demo data. */
class MainActivity : Activity() {
    private val uiHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var appSettings: AppSettings
    private lateinit var store: BatteryStore
    private lateinit var content: LinearLayout
    private lateinit var pageScroll: ScrollView
    private lateinit var navigation: LinearLayout
    private var page = 0
    private var refreshCount = 0
    private var night = false
    private var backgroundColor = 0
    private var surfaceColor = 0
    private var textColor = 0
    private var secondaryColor = 0
    private var accentColor = 0
    private var dividerColor = 0
    private val fields = mutableMapOf<String, TextView>()
    private var meter: LevelMeter? = null
    private var chart: ChargeTrendView? = null
    private var monitorButton: Button? = null
    private var pendingStart = false
    private val previewRateEstimator = ChargeRateEstimator()

    private val ticker = object : Runnable {
        override fun run() {
            if (page == 0) refreshHome()
            uiHandler.postDelayed(this, 2_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appSettings = AppSettings(this)
        store = BatteryStore.get(this)
        page = savedInstanceState?.getInt("page") ?: 0
        configureColors()
        buildShell()
        renderPage()
    }

    override fun onResume() {
        super.onResume()
        if (::content.isInitialized) {
            if (page == 0) refreshHome() else if (page == 1) loadHistory()
        }
        uiHandler.removeCallbacks(ticker)
        uiHandler.postDelayed(ticker, 2_000)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("page", page)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun configureColors() {
        night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        backgroundColor = Color.parseColor(if (night) "#111A16" else "#F5F6F2")
        surfaceColor = Color.parseColor(if (night) "#1D2923" else "#FFFFFF")
        textColor = Color.parseColor(if (night) "#EDF4EE" else "#172D24")
        secondaryColor = Color.parseColor(if (night) "#A7B9AD" else "#6B7D71")
        accentColor = Color.parseColor(if (night) "#A7DFC3" else "#176950")
        dividerColor = Color.parseColor(if (night) "#354339" else "#E7ECE5")
    }

    private fun buildShell() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(backgroundColor)
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        val header = column().apply { setPadding(dp(24), dp(22), dp(24), dp(12)) }
        header.addView(label("CHARGE COMPANION", 10f, secondaryColor).apply { letterSpacing = 0.14f })
        header.addView(label("充电伴侣", 28f, textColor, true), spaced(0, 6))
        header.addView(label("每分钟充入多少，还要多久", 13f, secondaryColor), spaced(0, 5))
        root.addView(header)
        pageScroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        content = column().apply { setPadding(dp(20), dp(8), dp(20), dp(24)) }
        pageScroll.addView(content)
        root.addView(pageScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        navigation = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(18), dp(10), dp(18), dp(12))
            setBackgroundColor(surfaceColor)
        }
        root.addView(navigation)
        setContentView(root)
        root.requestApplyInsets()
    }

    private fun renderPage() {
        content.removeAllViews()
        fields.clear()
        meter = null
        chart = null
        monitorButton = null
        when (page) {
            0 -> buildHome()
            1 -> buildHistory()
            else -> buildSettings()
        }
        navigation.removeAllViews()
        listOf("实时", "记录", "设置").forEachIndexed { index, title ->
            val item = label(title, 14f, if (index == page) accentColor else secondaryColor, index == page).apply {
                gravity = Gravity.CENTER
                minHeight = dp(48)
                background = rounded(if (index == page) blendAccent() else surfaceColor, 18)
                contentDescription = "$title 页面"
                isFocusable = true
                setOnClickListener { if (page != index) { page = index; renderPage(); pageScroll.scrollTo(0, 0) } }
            }
            navigation.addView(item, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                marginStart = dp(4); marginEnd = dp(4)
            })
        }
    }

    private fun buildHome() {
        val hero = card(Color.parseColor("#173F32"), 24)
        hero.addView(field("state", "读取电池状态…", 13f, Color.parseColor("#BFD8CA")))
        hero.addView(field("rate", "— mAh/m", 40f, Color.WHITE, true), spaced(0, 16))
        hero.addView(label("每分钟充入电量", 13f, Color.parseColor("#C1D9CD")), spaced(0, 3))
        meter = LevelMeter(this, Color.parseColor("#A9E0BF"), Color.parseColor("#365C49"))
        hero.addView(meter, LinearLayout.LayoutParams(-1, dp(10)).apply { topMargin = dp(23) })
        hero.addView(field("level", "—%  →  100%", 14f, Color.parseColor("#E1EFE7"), true), spaced(0, 12))
        content.addView(hero)

        val eta = card()
        val etaTitle = row()
        etaTitle.addView(label("预计剩余", 13f, secondaryColor), LinearLayout.LayoutParams(0, -2, 1f))
        etaTitle.addView(field("source", "等待数据", 11f, accentColor))
        eta.addView(etaTitle)
        eta.addView(field("eta", "开始记录后估算", 29f, textColor, true), spaced(0, 12))
        eta.addView(field("range", "本机逐段学习；历史不足时参考系统或电池容量估算。", 12f, secondaryColor), spaced(0, 7))
        content.addView(eta, spaced(14))

        val metrics = row()
        listOf(Triple("temperature", "温度", "— °C"), Triple("voltage", "电压", "— V"), Triple("power", "电池功率", "— W")).forEachIndexed { index, metric ->
            val box = card(surfaceColor, 18).apply { setPadding(dp(14), dp(16), dp(10), dp(16)) }
            box.addView(label(metric.second, 11f, secondaryColor))
            box.addView(field(metric.first, metric.third, 19f, textColor, true), spaced(0, 9))
            metrics.addView(box, LinearLayout.LayoutParams(0, -2, 1f).apply { if (index > 0) marginStart = dp(8) })
        }
        content.addView(metrics, spaced(12))

        monitorButton = actionButton("开启充电监测") { toggleMonitoring() }
        content.addView(monitorButton, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(20) })
        content.addView(field("service", "开启后保留一条安静的监测通知；充电时记录，拔电后待命。", 12f, secondaryColor), spaced(0, 9))

        val trendCard = card()
        trendCard.addView(label("这次的充电曲线", 16f, textColor, true))
        trendCard.addView(label("电量随时间的变化", 12f, secondaryColor), spaced(0, 4))
        chart = ChargeTrendView(this, accentColor, secondaryColor, dividerColor)
        trendCard.addView(chart, LinearLayout.LayoutParams(-1, dp(156)).apply { topMargin = dp(14) })
        content.addView(trendCard, spaced(20))

        val learning = card()
        learning.addView(label("只为这台手机学习", 16f, textColor, true))
        learning.addView(field("learning", "正在读取历史…", 13f, secondaryColor), spaced(0, 8))
        learning.addView(label("中途拔线也能积累已完成区间。尾段样本不足时，不会把前段的快充速度直接推算到充满。", 12f, secondaryColor), spaced(0, 8))
        content.addView(learning, spaced(12))
        content.addView(field("updated", "", 11f, secondaryColor), spaced(0, 14))
        content.addView(textAction("电池净电流") { showDiagnostics() }, spaced(4))
        refreshCount = 0
        refreshHome()
    }

    private fun refreshHome() {
        if (page != 0 || !::appSettings.isInitialized) return
        val preferences = appSettings.read()
        val active = MonitorService.isRunning
        val live = if (active) AppRuntime.latest else null
        val raw = if (live == null) runCatching { BatteryReader(this).read(preferences) }.getOrNull() else null
        val reading = live?.reading ?: raw?.reading
        val prediction = live?.prediction
        val sampleAgeMs = reading?.let { (SystemClock.elapsedRealtime() - it.elapsedRealtimeMs).coerceAtLeast(0) } ?: 0
        val stale = live != null && sampleAgeMs > 120_000
        monitorButton?.text = if (active) "停止监测" else "开启充电监测"
        fields["state"]?.text = reading?.let { "${powerSourceName(it.powerSource)} · ${stateName(it.chargeState)}" } ?: "电池数据暂不可用"
        val rate = live?.chargeRate ?: if (live == null && reading != null) previewRateEstimator.observe(reading) else null
        fields["rate"]?.text = rate?.let { String.format(Locale.US, "%.1f mAh/m", it.microAhPerMinute / 1000.0) } ?: "— mAh/m"
        val level = reading?.levelPercent
        fields["level"]?.text = "${level?.toString() ?: "—"}%  →  ${preferences.targetPercent}%"
        meter?.setLevel(level)
        fields["temperature"]?.text = reading?.temperatureDeciCelsius?.let { String.format(Locale.US, "%.1f °C", it / 10.0) } ?: "— °C"
        fields["voltage"]?.text = reading?.voltageMilliVolts?.let { String.format(Locale.US, "%.2f V", it / 1_000.0) } ?: "— V"
        val currentUa = reading?.currentMicroAmps
        val voltageMv = reading?.voltageMilliVolts
        fields["power"]?.text = if (currentUa != null && voltageMv != null)
            String.format(Locale.US, "%.1f W", currentUa / 1_000_000.0 * voltageMv / 1_000.0) else "— W"
        fields["eta"]?.text = if (stale) "等待新的充电读数" else prediction?.let { predictionTitle(it, sampleAgeMs) } ?: if (active) "正在读取…" else "开始记录后估算"
        fields["source"]?.text = when (prediction?.source) {
            EtaSource.LEARNED -> "本机学习"
            EtaSource.SYSTEM -> "系统参考 · 至满充"
            EtaSource.CAPACITY -> "容量估算"
            EtaSource.OBSERVED -> "本次进度估算"
            EtaSource.MIXED -> "历史与缺口估算"
            else -> "等待数据"
        }
        fields["range"]?.text = if (stale) "上一次采样已超过 2 分钟，暂停显示过时的预测。" else prediction?.let {
            predictionDetail(it, reading?.timestampEpochMs ?: System.currentTimeMillis())
        } ?: "充电数据只保存在本机，不上传云端。"
        fields["service"]?.text = live?.errorMessage ?: if (active) {
            "${live?.notificationMode ?: "监测已开启"} · ${if (reading?.powerSource == PowerSource.NONE) "拔电待命，不轮询电池" else "熄屏后降低采样频率"}"
        } else appSettings.lastError() ?: "开启后保留一条安静的监测通知；充电时记录，拔电后待命。"
        fields["updated"]?.text = reading?.let {
            "读数 ${time(it.timestampEpochMs, "HH:mm:ss")} · " + when (rate?.source) {
                ChargeRateSource.CHARGE_COUNTER -> "充入速度按电荷计数变化计算"
                ChargeRateSource.CURRENT -> "充入速度暂按净电流折算"
                else -> "等待有效的充电读数"
            } +
                if (live?.samplingGapMs != null) "\n检测到采样间断，间断区间不用于学习。" else ""
        } ?: ""
        if (refreshCount++ % 5 == 0) {
            worker.execute {
                val summary = runCatching { store.summary() }.getOrNull()
                val session = live?.sessionId
                val points = if (session != null) runCatching { store.getRecentSamples(session) }.getOrDefault(emptyList()) else emptyList()
                runOnUiThread {
                    if (!isFinishing && page == 0) {
                        fields["learning"]?.text = summary?.let { "${it.sessionCount} 次记录  ·  ${it.segmentCount} 个学习区间  ·  ${it.sampleCount} 条读数" } ?: "暂无历史数据"
                        chart?.setReadings(points.map { it.reading })
                    }
                }
            }
        }
    }

    private fun predictionTitle(prediction: EtaPrediction, sampleAgeMs: Long): String = when (prediction.status) {
        EtaStatus.ESTIMATING -> prediction.remainingTimeMs?.let { "约 ${minutes((it - sampleAgeMs).coerceAtLeast(0))} 分钟" } ?: "正在估算"
        EtaStatus.TARGET_REACHED -> "已达到 ${prediction.targetPercent}%"
        EtaStatus.SYSTEM_FULL -> "系统报告充满"
        EtaStatus.PAUSED -> "暂未有效充电"
        EtaStatus.NOT_PLUGGED -> "等待接入电源"
        EtaStatus.LEARNING -> "正在学习充电曲线"
        EtaStatus.DATA_UNAVAILABLE -> "暂时无法估算"
    }

    private fun predictionDetail(prediction: EtaPrediction, measuredAtMs: Long): String {
        val remaining = prediction.remainingTimeMs
        val low = prediction.lowerBoundMs
        val high = prediction.upperBoundMs
        if (prediction.status == EtaStatus.ESTIMATING && remaining != null) {
            val finish = time(measuredAtMs + remaining, "HH:mm")
            val window = if (low != null && high != null)
                "约 ${minutes(low)}–${minutes(high)} 分钟 · " else ""
            return window + "预计 $finish ${if (prediction.target == PredictionTarget.SYSTEM_FULL) "系统满充" else "达到目标"}" + when (prediction.source) {
                EtaSource.LEARNED -> "\n参考 ${prediction.observedSessionCount} 次记录；区间为经验范围。"
                EtaSource.CAPACITY -> "\n按电池容量与近期净电流粗估；尾段降速时会延长。"
                EtaSource.OBSERVED -> "\n根据本次最近几个百分点的实际耗时粗估。"
                EtaSource.MIXED -> "\n参考相似历史区间，中间缺少的一段按相邻区间粗估。"
                else -> "\n系统提供的参考值；尚未形成完整的个人曲线。"
            }
        }
        return when (prediction.status) {
            EtaStatus.TARGET_REACHED -> "预测目标已经达到。系统是否停止充电，以系统充电状态为准。"
            EtaStatus.SYSTEM_FULL -> "系统已报告 FULL；继续接电不再显示倒计时。"
            EtaStatus.PAUSED -> "充电可能暂停，或当前用电负载导致持续净放电。恢复时间未知，系统仍可能显示充电中。"
            EtaStatus.LEARNING -> "剩余电量区间的历史还不完整。继续正常使用即可，不需要刻意放空电池。"
            EtaStatus.NOT_PLUGGED -> "接上电源后开始新记录；已学到的区间会保留。"
            else -> "设备没有提供足够的有效数据。可在设置中查看诊断信息。"
        }
    }

    private fun toggleMonitoring() {
        if (MonitorService.isRunning) {
            MonitorService.stop(this)
            uiHandler.postDelayed({ refreshHome() }, 300)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingStart = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
        } else startMonitoring()
    }

    private fun startMonitoring() {
        if (!getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            AlertDialog.Builder(this).setTitle("需要显示充电通知")
                .setMessage("状态栏数字通过通知显示。请先允许充电伴侣的通知，然后返回开启监测。")
                .setPositiveButton("通知设置") { _, _ -> openNotificationSettings() }
                .setNegativeButton("稍后", null).show()
            return
        }
        runCatching { MonitorService.start(this) }.onFailure {
            AlertDialog.Builder(this).setTitle("暂时无法启动监测").setMessage(it.message ?: "请检查系统后台限制后重试。")
                .setPositiveButton("知道了", null).show()
        }
        uiHandler.postDelayed({ refreshHome() }, 500)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && pendingStart) {
            pendingStart = false
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startMonitoring()
            else toast("未获得通知权限，状态栏显示暂未开启。")
        }
    }

    private fun buildHistory() {
        val top = row()
        top.addView(label("充电记录", 20f, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(textAction("导入记录") { importHistory() })
        top.addView(textAction("导出 CSV") { exportHistory() })
        content.addView(top, spaced(0, 8))
        content.addView(label("每一次接电都是一个真实记录。", 13f, secondaryColor), spaced(0, 7))
        content.addView(field("historyStatus", "正在读取…", 12f, secondaryColor), spaced(0, 18))
        val list = column().apply { tag = "historyList" }
        content.addView(list, spaced(12))
        loadHistory()
    }

    private fun loadHistory() {
        worker.execute {
            val sessions = runCatching { store.listSessions(100) }
            runOnUiThread {
                if (isFinishing || page != 1) return@runOnUiThread
                val list = content.findViewWithTag<LinearLayout>("historyList") ?: return@runOnUiThread
                list.removeAllViews()
                val records = sessions.getOrDefault(emptyList())
                fields["historyStatus"]?.text = if (sessions.isFailure) "读取失败，请稍后重试" else "最近 ${records.size} 次记录"
                if (sessions.isFailure) {
                    val errorCard = card()
                    errorCard.addView(label("暂时无法读取记录", 18f, textColor, true))
                    errorCard.addView(label("请重新打开记录页。现有数据不会因为读取失败而清除。", 13f, secondaryColor), spaced(0, 10))
                    list.addView(errorCard)
                    return@runOnUiThread
                }
                if (records.isEmpty()) {
                    val empty = card()
                    empty.addView(label("你的第一条曲线，从下一次充电开始", 18f, textColor, true))
                    empty.addView(label("到实时页开启监测，再接上电源。记录和学习数据会自动保存在这台手机上。", 14f, secondaryColor), spaced(0, 12))
                    list.addView(empty)
                }
                records.forEach { session ->
                    val item = card()
                    val titleRow = row()
                    titleRow.addView(label(time(session.startedAtMs, "MM月dd日  HH:mm"), 15f, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
                    titleRow.addView(label(if (session.endedAtMs == null) "进行中" else if (session.completed) "系统充满" else "已结束", 11f, accentColor))
                    item.addView(titleRow)
                    item.addView(label("${session.startPercent ?: "—"}%  →  ${session.endPercent ?: "—"}%", 27f, textColor, true), spaced(0, 14))
                    val duration = (session.endedAtMs ?: System.currentTimeMillis()) - session.startedAtMs
                    item.addView(label("${durationText(duration)} · ${sourceLabel(session.source)} · ${profileLabel(session.profileId)}", 12f, secondaryColor), spaced(0, 7))
                    item.addView(label("${session.sampleCount} 条读数  ·  点击查看曲线", 11f, secondaryColor), spaced(0, 5))
                    item.isFocusable = true
                    item.contentDescription = "${time(session.startedAtMs, "MM月dd日 HH:mm")}充电记录，${session.startPercent}%至${session.endPercent}%"
                    item.setOnClickListener { showSession(session) }
                    list.addView(item, spaced(12))
                }
            }
        }
    }

    private fun showSession(session: SessionSummary) {
        worker.execute {
            val result = runCatching { store.getSamples(session.id) }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val body = column().apply { setPadding(dp(24), dp(10), dp(24), dp(16)) }
                body.addView(label("${session.startPercent ?: "—"}% → ${session.endPercent ?: "—"}% · ${sourceLabel(session.source)}", 20f, textColor, true))
                val trend = ChargeTrendView(this, accentColor, secondaryColor, dividerColor)
                trend.setReadings(result.getOrDefault(emptyList()).map { it.reading })
                body.addView(trend, LinearLayout.LayoutParams(-1, dp(190)).apply { topMargin = dp(20) })
                body.addView(label("开始 ${time(session.startedAtMs, "MM-dd HH:mm:ss")}\n结束 ${session.endedAtMs?.let { time(it, "MM-dd HH:mm:ss") } ?: "进行中"}\n配置 ${profileLabel(session.profileId)}\n结束原因 ${endReasonName(session.endReason)}", 13f, secondaryColor), spaced(0, 18))
                val gaps = result.getOrDefault(emptyList()).count { it.gapMs != null }
                body.addView(label("采样间断 $gaps 次。间断不会被拼接成连续的学习样本。完整读数与预测值可导出 CSV。", 12f, secondaryColor), spaced(0, 12))
                if (result.isFailure) body.addView(label("本次曲线读取失败", 13f, Color.RED))
                AlertDialog.Builder(this).setTitle(time(session.startedAtMs, "MM月dd日充电记录"))
                    .setView(ScrollView(this).apply { addView(body) }).setPositiveButton("关闭", null).show()
            }
        }
    }

    private fun buildSettings() {
        content.addView(label("让它适合你的习惯", 20f, textColor, true), spaced(0, 8))
        content.addView(label("所有偏好和学习数据都保存在本机。", 13f, secondaryColor), spaced(0, 7))
        val preferences = appSettings.read()

        sectionTitle("显示与目标")
        settingRow("预测到多少电量", "${preferences.targetPercent}% · 只影响预测，不控制充电开关") {
            val choices = arrayOf("80%", "90%", "100%", "自定义 50–100%")
            AlertDialog.Builder(this).setTitle("预测目标").setItems(choices) { _, which ->
                if (which < 3) updatePreferences { it.copy(targetPercent = listOf(80, 90, 100)[which]) }
                else numberDialog("预测目标", preferences.targetPercent, 50..100) { value -> updatePreferences { it.copy(targetPercent = value) } }
            }.show()
        }
        settingRow("状态栏与灵动岛", when (preferences.iconMode) { "current" -> "仅充入速度（mAh/分钟）"; "eta" -> "仅剩余时间"; else -> "充入速度优先 · 图标同时显示剩余时间" }) {
            AlertDialog.Builder(this).setTitle("显示内容")
                .setItems(arrayOf("充入速度 + 剩余时间", "只显示充入速度", "只显示剩余时间")) { _, index ->
                    updatePreferences { it.copy(iconMode = listOf("both", "current", "eta")[index]) }
                }.show()
        }
        toggleRow("灵动岛实时显示", "收起看关键数字，展开看电量与估算；由系统决定是否展示。", preferences.enableLiveUpdates) {
            updatePreferences(false) { old -> old.copy(enableLiveUpdates = it) }
        }
        settingRow("自绘充电岛", "大剩余时间、小功率与独立小单位 · 点此预览和开启") {
            startActivity(Intent(this, io.github.superblue6.chargecompanion.island.IslandSettingsActivity::class.java))
        }
        settingRow("通知权限", if (getSystemService(NotificationManager::class.java).areNotificationsEnabled()) "已允许 · 点此调整显示方式" else "未允许，状态栏数字无法显示") { openNotificationSettings() }

        sectionTitle("充电与采样")
        settingRow("电池容量", if (preferences.batteryCapacityMah > 0) "${preferences.batteryCapacityMah} mAh · 历史不足时用于粗估" else "自动 · 按电荷计数与电量粗估容量") {
            AlertDialog.Builder(this).setTitle("电池容量")
                .setItems(arrayOf("6000 mAh", "5410 mAh", "自动估算", "自定义")) { _, index ->
                    if (index < 3) updatePreferences { it.copy(batteryCapacityMah = listOf(6000, 5410, 0)[index]) }
                    else numberDialog("电池容量（mAh）", preferences.batteryCapacityMah.takeIf { it > 0 } ?: 6000, 1000..20_000) { value ->
                        updatePreferences { it.copy(batteryCapacityMah = value) }
                    }
                }.show()
        }
        settingRow("当前充电配置", "${profileLabel(preferences.chargerProfile)} · 手动标签，不自动识别充电器") {
            val edit = EditText(this).apply {
                setSingleLine(true)
                hint = "例如：床头无线充"
                setText(if (preferences.chargerProfile == "default") "" else preferences.chargerProfile)
                setPadding(dp(24), dp(12), dp(24), dp(12))
            }
            AlertDialog.Builder(this).setTitle("充电配置名称").setView(edit)
                .setPositiveButton("保存") { _, _ -> updatePreferences { it.copy(chargerProfile = edit.text.toString().trim().take(48).ifEmpty { "default" }) } }
                .setNeutralButton("默认") { _, _ -> updatePreferences { it.copy(chargerProfile = "default") } }
                .setNegativeButton("取消", null).show()
        }
        settingRow("采样频率", "亮屏 ${preferences.screenOnIntervalSeconds} 秒 / 熄屏 ${preferences.screenOffIntervalSeconds} 秒") {
            AlertDialog.Builder(this).setTitle("采样频率")
                .setItems(arrayOf("节能 · 亮屏10秒 / 熄屏60秒", "均衡 · 亮屏5秒 / 熄屏30秒", "细致 · 亮屏2秒 / 熄屏15秒")) { _, index ->
                    val values = listOf(10 to 60, 5 to 30, 2 to 15)[index]
                    updatePreferences { it.copy(screenOnIntervalSeconds = values.first, screenOffIntervalSeconds = values.second) }
                }.show()
        }
        toggleRow("反转设备电流方向", "仅当设备持续把充电电流报告为负值时开启；原始值仍会保留。", preferences.invertCurrent) {
            updatePreferences(false) { old -> old.copy(invertCurrent = it) }
        }
        toggleRow("重启后尝试恢复监测", "仅恢复此前主动开启的监测；仍受 HyperOS 自启动设置约束。", preferences.resumeOnBoot) {
            updatePreferences(false) { old -> old.copy(resumeOnBoot = it) }
        }
        settingRow("后台运行设置", "进入系统应用设置，检查自启动与电量策略") {
            safeStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        settingRow("系统电池优化", "若后台记录被中断，可检查此应用的限制") {
            safeStart(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }

        sectionTitle("数据与诊断")
        settingRow("导出充电读数", "CSV 包含真实读数、预测来源和采样间断，便于回放分析") { exportHistory() }
        settingRow("设备能力诊断", "查看原始电流、系统估算与通知支持情况") { showDiagnostics() }
        val about = card()
        about.addView(label("充电伴侣  ${BuildConfig.VERSION_NAME}", 15f, textColor, true))
        about.addView(label("没有联网权限、账号或广告。电流为电池侧净值，不能直接当作充电器输入电流。", 12f, secondaryColor), spaced(0, 8))
        about.addView(label("普通模式使用系统分配的通知图标位置。固定在时钟旁的一整行文字，需要另行适配系统。", 12f, secondaryColor), spaced(0, 8))
        about.addView(textAction("项目源码") {
            safeStart(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/superblue6/charge-companion")))
        }, spaced(8))
        content.addView(about, spaced(20))
    }

    private fun showDiagnostics() {
        val raw = runCatching { BatteryReader(this).read(appSettings.read()) }.getOrNull()
        val reading = raw?.reading
        val manager = getSystemService(NotificationManager::class.java)
        val promoted = if (Build.VERSION.SDK_INT >= 36) runCatching { manager.canPostPromotedNotifications().toString() }.getOrDefault("无法读取") else "Android版本不支持"
        val info = "设备：${Build.MANUFACTURER} ${Build.MODEL}\nAndroid：${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}\n" +
            "通知权限：${manager.areNotificationsEnabled()}\n实时通知资格：$promoted\n监测进程：${MonitorService.isRunning}\n\n" +
            "小米图文岛权限：${AppRuntime.xiaomiFocusPermission?.toString() ?: "未查询或接口不可用"}\n" +
            "原始电流：${raw?.rawCurrentMicroAmps?.let { "$it µA" } ?: "不可用"}\n" +
            "规范化电流：${reading?.currentMicroAmps?.let { "$it µA" } ?: "不可用"}\n" +
            "电荷计数：${reading?.chargeCounterMicroAh?.let { "$it µAh" } ?: "不可用"}\n" +
            "估算所用容量：${reading?.batteryCapacityMicroAh?.let { "${it / 1000} mAh" } ?: "不可用"}\n" +
            "系统剩余时间：${reading?.systemRemainingTimeMs?.let { "${minutes(it)} 分钟" } ?: "不可用"}\n" +
            "充电状态：${reading?.chargeState}\n供电类别：${reading?.powerSource}\n\n" +
            "资格查询不代表系统一定展示胶囊。原始符号是否符合本机实际行为，需要对照充放电趋势确认。"
        val text = label(info, 13f, textColor).apply { setPadding(dp(24), dp(8), dp(24), dp(16)); setTextIsSelectable(true) }
        AlertDialog.Builder(this).setTitle("设备能力诊断").setView(ScrollView(this).apply { addView(text) })
            .setPositiveButton("关闭", null).show()
    }

    private fun updatePreferences(rebuild: Boolean = true, transform: (MonitorSettings) -> MonitorSettings) {
        appSettings.save(transform(appSettings.read()))
        MonitorService.refresh(this)
        if (rebuild) renderPage()
    }

    private fun importHistory() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, 202)
    }

    private fun exportHistory() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/csv"
            putExtra(Intent.EXTRA_TITLE, "charge-companion-${time(System.currentTimeMillis(), "yyyyMMdd-HHmm")}.csv")
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, 201)
    }

    @Deprecated("Platform Activity result callback retained to avoid an unnecessary UI runtime dependency")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode !in 201..202 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == 202) {
            worker.execute {
                val result = runCatching {
                    contentResolver.openInputStream(uri)?.use { store.importHistory(it) } ?: error("无法打开历史备份")
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    result.onSuccess { imported ->
                        runCatching { MonitorService.refresh(this, reloadHistory = true) }
                        if (page == 1) loadHistory()
                        AlertDialog.Builder(this).setTitle("导入完成")
                            .setMessage("新增 ${imported.sessionCount} 次记录、${imported.sampleCount} 条读数、${imported.segmentCount} 个学习区间。")
                            .setPositiveButton("确定", null).show()
                    }.onFailure { failure ->
                        android.util.Log.w("ChargeHistory", "History import failed", failure)
                        AlertDialog.Builder(this).setTitle("无法导入这份备份")
                            .setMessage("请选择充电伴侣的历史备份 JSON 文件。")
                            .setPositiveButton("确定", null).show()
                    }
                }
            }
            return
        }
        worker.execute {
            val result = runCatching {
                contentResolver.openOutputStream(uri, "wt")?.use { store.exportCsv(it) } ?: error("无法打开保存位置")
            }
            runOnUiThread {
                if (!isFinishing) toast(if (result.isSuccess) "充电读数已导出" else "导出失败：${result.exceptionOrNull()?.message}")
            }
        }
    }

    private fun numberDialog(title: String, current: Int, range: IntRange, onSave: (Int) -> Unit) {
        val edit = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(current.toString()); setPadding(dp(24), dp(12), dp(24), dp(12)) }
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(edit).setPositiveButton("保存", null).setNegativeButton("取消", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = edit.text.toString().toIntOrNull()
                if (value != null && value in range) { onSave(value); dialog.dismiss() }
                else edit.error = "请输入 ${range.first}–${range.last}"
            }
        }
        dialog.show()
    }

    private fun openNotificationSettings() = safeStart(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    private fun safeStart(intent: Intent) { runCatching { startActivity(intent) }.onFailure { toast("当前系统没有提供这个入口，请从系统设置中打开。") } }
    private fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }

    private fun sectionTitle(title: String) { content.addView(label(title, 12f, secondaryColor, true), spaced(0, 25).apply { bottomMargin = dp(10) }) }

    private fun settingRow(title: String, subtitle: String, action: () -> Unit) {
        val box = card(surfaceColor, 18)
        val heading = row()
        heading.addView(label(title, 15f, textColor, true), LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(label("›", 23f, secondaryColor))
        box.addView(heading)
        box.addView(label(subtitle, 12f, secondaryColor), spaced(0, 7))
        box.isFocusable = true
        box.contentDescription = "$title，$subtitle"
        box.setOnClickListener { action() }
        content.addView(box, spaced(8))
    }

    private fun toggleRow(title: String, subtitle: String, checked: Boolean, onChanged: (Boolean) -> Unit) {
        val box = card(surfaceColor, 18)
        val horizontal = row()
        val copy = column()
        copy.addView(label(title, 15f, textColor, true))
        copy.addView(label(subtitle, 12f, secondaryColor), spaced(0, 7))
        horizontal.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        val toggle = Switch(this).apply {
            isChecked = checked
            contentDescription = title
            minHeight = dp(48)
            minWidth = dp(48)
            setPadding(dp(14), 0, 0, 0)
            setOnCheckedChangeListener { _, value -> onChanged(value) }
        }
        horizontal.addView(toggle)
        box.addView(horizontal)
        content.addView(box, spaced(8))
    }

    private fun card(color: Int = surfaceColor, radius: Int = 22): LinearLayout = column().apply {
        background = rounded(color, radius)
        setPadding(dp(20), dp(20), dp(20), dp(20))
    }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color)
        typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        setLineSpacing(dp(3).toFloat(), 1f)
        includeFontPadding = false
    }
    private fun field(key: String, text: String, size: Float, color: Int, bold: Boolean = false) = label(text, size, color, bold).also { fields[key] = it }
    private fun actionButton(title: String, action: () -> Unit) = Button(this).apply {
        text = title; isAllCaps = false; textSize = 15f
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        setTextColor(if (night) Color.parseColor("#173F32") else Color.WHITE)
        background = rounded(accentColor, 18)
        stateListAnimator = null
        setOnClickListener { action() }
    }
    private fun textAction(title: String, action: () -> Unit) = label(title, 13f, accentColor, true).apply {
        gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(8), 0, dp(8), 0)
        isFocusable = true; setOnClickListener { action() }
    }
    private fun blendAccent() = Color.parseColor(if (night) "#304B3C" else "#E5EFE6")
    private fun spaced(top: Int = 0, innerTop: Int = top) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(innerTop) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun minutes(ms: Long) = ceil(ms.coerceAtLeast(0) / 60_000.0).toInt().coerceAtLeast(1)
    private fun durationText(ms: Long): String { val m = ms.coerceAtLeast(0) / 60_000; return if (m >= 60) "${m / 60}小时${m % 60}分" else "${m}分钟" }
    private fun time(ms: Long, pattern: String) = SimpleDateFormat(pattern, Locale.CHINA).format(Date(ms))
    private fun profileLabel(profile: String) = if (profile == "default" || profile.isBlank()) "默认配置" else profile
    private fun sourceLabel(source: String) = runCatching { powerSourceName(PowerSource.valueOf(source)) }.getOrDefault(source)
    private fun powerSourceName(source: PowerSource) = when (source) {
        PowerSource.AC -> "有线电源"; PowerSource.USB -> "USB 电源"; PowerSource.WIRELESS -> "无线充电"
        PowerSource.DOCK -> "底座电源"; PowerSource.NONE -> "未接电源"; PowerSource.UNKNOWN -> "未知供电"
    }
    private fun stateName(state: ChargeState) = when (state) {
        ChargeState.CHARGING -> "正在充电"; ChargeState.FULL -> "系统已充满"; ChargeState.NOT_CHARGING -> "暂停充电"
        ChargeState.DISCHARGING -> "正在放电"; ChargeState.UNKNOWN -> "状态未知"
    }
    private fun endReasonName(reason: String?) = when (reason) {
        null -> "进行中"; "unplugged" -> "已拔电"; "user_stopped" -> "手动停止"; "source_changed" -> "供电方式变化"
        "process_restarted", "process_interrupted" -> "监测进程中断"
        "power_source_or_profile_changed" -> "电源或充电配置变化"
        "power_source_unavailable" -> "供电状态不可用"
        "system_full" -> "系统报告充满"
        "service_destroyed", "service_stopped" -> "监测服务结束"
        else -> reason
    }
}
