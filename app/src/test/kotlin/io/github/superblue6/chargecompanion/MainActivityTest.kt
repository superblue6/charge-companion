package io.github.superblue6.chargecompanion

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.superblue6.chargecompanion.data.AppRuntime
import io.github.superblue6.chargecompanion.data.AppSettings
import io.github.superblue6.chargecompanion.data.BatteryStore
import io.github.superblue6.chargecompanion.service.MonitorService
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import java.util.concurrent.TimeUnit

/**
 * Host-side Android UI smoke checks. These do not simulate Xiaomi firmware, real charging,
 * status-bar placement, background survival, or the accuracy of a physical battery gauge.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class MainActivityTest {
    private lateinit var application: Application
    private var controller: ActivityController<MainActivity>? = null
    private val activity: MainActivity get() = checkNotNull(controller).get()

    @Before
    fun resetLocalState() {
        application = RuntimeEnvironment.getApplication()
        application.getSharedPreferences("monitor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        AppRuntime.latest = null
        val database = BatteryStore.get(application).writableDatabase
        database.delete("samples", null, null)
        database.delete("sessions", null, null)
        database.delete("segments", null, null)
        shadowOf(application).clearStartedServices()
        shadowOf(application).clearNextStartedActivities()
        shadowOf(application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse("Smoke checks must not inherit a running monitor", MonitorService.isRunning)
    }

    @After
    fun closeActivity() {
        controller?.close()
        controller = null
        shadowOf(Looper.getMainLooper()).idle()
        AppRuntime.latest = null
    }

    @Test
    fun firstLaunchShowsAnUntrainedEmptyStateWithoutCreatingChargeRecords() {
        launch()

        assertText("充电伴侣")
        assertText("开始记录后估算")
        assertText("开启充电监测")
        awaitUi { allText().any { it.contains("0 次记录") && it.contains("0 个学习区间") } }

        val summary = BatteryStore.get(application).summary()
        assertEquals(0, summary.sessionCount)
        assertEquals(0, summary.sampleCount)
        assertEquals(0, summary.segmentCount)
        assertNull(shadowOf(application).nextStartedService)
    }

    @Test
    fun allThreePagesCanBeOpenedAndEmptyHistoryHasNoDemoSessions() {
        launch()
        clickNavigation("记录")
        awaitUi { allText().contains("你的第一条曲线，从下一次充电开始") }
        assertText("最近 0 次记录")
        assertText("导出 CSV")

        clickNavigation("设置")
        assertText("让它适合你的习惯")
        assertText("预测到多少电量")
        assertText("设备能力诊断")

        clickNavigation("实时")
        assertText("开启充电监测")
        assertText("电池净电流")
        assertEquals(0, BatteryStore.get(application).summary().sessionCount)
    }

    @Test
    fun selectingNinetyPercentPersistsAcrossActivityRecreation() {
        launch()
        clickNavigation("设置")
        clickText("预测到多少电量")
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull("Target picker should open", dialog)
        val shadowDialog = shadowOf(checkNotNull(dialog))
        assertEquals("预测目标", shadowDialog.title.toString())
        shadowDialog.clickOnItem(1)

        assertEquals(90, AppSettings(application).read().targetPercent)
        assertTrue(allText().any { it.startsWith("90% ·") })
        controller = checkNotNull(controller).recreate()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(90, AppSettings(activity).read().targetPercent)
        assertText("让它适合你的习惯")
        assertTrue(allText().any { it.startsWith("90% ·") })
        assertFalse(AppSettings(application).isMonitoringEnabled())
    }

    @Test
    fun denyingNotificationPermissionDoesNotStartTheForegroundService() {
        launch()
        clickText("开启充电监测")

        val request = shadowOf(activity).lastRequestedPermission
        assertNotNull("Monitoring must request notification permission first", request)
        assertEquals(101, request.requestCode)
        assertArrayEquals(arrayOf(Manifest.permission.POST_NOTIFICATIONS), request.requestedPermissions)
        assertNull(shadowOf(application).nextStartedService)

        activity.onRequestPermissionsResult(
            request.requestCode,
            request.requestedPermissions,
            intArrayOf(PackageManager.PERMISSION_DENIED)
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(AppSettings(application).isMonitoringEnabled())
        assertFalse(MonitorService.isRunning)
        assertNull(shadowOf(application).nextStartedService)
        assertText("开启充电监测")
    }

    @Test
    fun exportingRequestsACsvDocumentThroughTheSystemFilePicker() {
        launch()
        clickNavigation("记录")
        clickText("导出 CSV")

        val request = shadowOf(activity).nextStartedActivityForResult
        assertNotNull("Export must delegate destination selection to SAF", request)
        assertEquals(201, request.requestCode)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.intent.action)
        assertEquals("text/csv", request.intent.type)
        assertTrue(request.intent.hasCategory(Intent.CATEGORY_OPENABLE))
        val name = request.intent.getStringExtra(Intent.EXTRA_TITLE)
        assertTrue(checkNotNull(name).startsWith("charge-companion-"))
        assertTrue(name.endsWith(".csv"))
        assertNull("No fixed shared-storage destination should be preselected", request.intent.data)
        assertEquals(0, BatteryStore.get(application).summary().sampleCount)
    }

    private fun launch() {
        controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun clickNavigation(label: String) {
        val view = descendants(root()).firstOrNull { it.contentDescription?.toString() == "$label 页面" }
        assertNotNull("Navigation entry $label must exist", view)
        assertTrue(checkNotNull(view).performClick())
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun clickText(text: String) {
        var view: View? = descendants(root()).filterIsInstance<TextView>().firstOrNull { it.text.toString() == text }
        assertNotNull("Visible control $text must exist", view)
        while (view != null && !view.isClickable) view = view.parent as? View
        assertNotNull("$text must have a clickable control", view)
        assertTrue(checkNotNull(view).performClick())
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun assertText(text: String) {
        assertTrue("Expected visible text: $text. Actual: ${allText()}", allText().contains(text))
    }

    private fun root(): ViewGroup = activity.findViewById(android.R.id.content)

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun allText(): List<String> = descendants(root()).filterIsInstance<TextView>().map { it.text.toString() }.toList()

    /** Wait only for the app's real SQLite executor to post its result; never run future tickers. */
    private fun awaitUi(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue("UI did not reach the expected state; actual text: ${allText()}", condition())
    }
}
