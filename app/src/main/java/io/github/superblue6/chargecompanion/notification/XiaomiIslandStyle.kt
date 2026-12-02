package io.github.superblue6.chargecompanion.notification

import android.app.Notification
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Bundle
import io.github.superblue6.chargecompanion.R
import io.github.superblue6.chargecompanion.core.EtaStatus
import io.github.superblue6.chargecompanion.core.ChargeState
import io.github.superblue6.chargecompanion.data.LiveSnapshot
import io.github.superblue6.chargecompanion.data.AppRuntime
import io.github.superblue6.chargecompanion.data.MonitorSettings
import org.json.JSONObject
import java.util.Locale
import kotlin.math.ceil

/** Xiaomi's documented OS3 client templates; the standard live notification remains intact. */
internal object XiaomiIslandStyle {
    fun extras(context: Context, snapshot: LiveSnapshot, settings: MonitorSettings, stop: Notification.Action): Bundle? {
        val prediction = snapshot.prediction ?: return null
        val rate = snapshot.chargeRate?.microAhPerMinute?.takeIf { it.isFinite() }
        val remaining = prediction.remainingTimeMs?.takeIf { prediction.status == EtaStatus.ESTIMATING }
        val eta = when (prediction.status) {
            EtaStatus.SYSTEM_FULL -> "已充满"
            EtaStatus.TARGET_REACHED -> "已达标"
            EtaStatus.PAUSED -> "已暂停"
            else -> remaining?.let { "${ceil(it / 60_000.0).toLong().coerceAtLeast(1)}m" } ?: "估算中"
        }
        val reading = snapshot.reading
        val currentUa = reading.currentMicroAmps
        val voltageMv = reading.voltageMilliVolts
        val power = if (currentUa != null && voltageMv != null) {
            String.format(Locale.US, "%.1fW", currentUa / 1_000_000.0 * voltageMv / 1000.0)
        } else "--W"
        val value = rate?.let { String.format(Locale.US, "%.1f", it / 1000.0) } ?: "--"
        val simulated = snapshot.statusText.startsWith("模拟")
        val activeCharging = reading.chargeState == ChargeState.CHARGING &&
            prediction.status == EtaStatus.ESTIMATING && rate != null && rate > 0
        val big = JSONObject().apply {
            // The A area's large title and trailing small text are the two relevant readings.
            put("imageTextInfoLeft", JSONObject().apply {
                put("type", 1)
                put("textInfo", JSONObject().apply {
                    put("title", eta)
                    put("content", power)
                    put("narrowFont", true)
                    put("showHighlightColor", false)
                })
            })
            put("fixedWidthDigitInfo", JSONObject().apply {
                put("digit", if (settings.iconMode == "eta") eta.removeSuffix("m") else value)
                put("content", if (settings.iconMode == "eta") "min" else "mAh/m")
                put("pic", "miui.focus.pic_charge")
                put("showHighlightColor", true)
            })
        }
        val root = JSONObject().put("param_v2", JSONObject().apply {
            put("protocol", 1)
            put("business", "charging")
            put("enableFloat", false)
            put("updatable", true)
            put("ticker", "${if (simulated) "模拟 · " else ""}$value mAh/m · $eta")
            put("aodTitle", "${if (simulated) "模拟 · " else ""}$eta · $value mAh/m")
            put("param_island", JSONObject().apply {
                put("islandProperty", 1)
                put("islandOrder", false)
                put("highlightColor", "#FFA7DFC3")
                put("bigIslandArea", big)
                put("smallIslandArea", JSONObject().put("picInfo", JSONObject().apply {
                    put("type", 1)
                    put("pic", "miui.focus.pic_charge")
                }))
            })
            put("baseInfo", JSONObject().apply {
                put("type", 1)
                put("title", "${if (simulated) "模拟 · " else ""}$value mAh/m")
                put("content", "${snapshot.statusText} · $power")
            })
            put("actions", org.json.JSONArray().put(JSONObject().put("action", "miui.focus.action_stop")))
        })
        return Bundle().apply {
            putString("miui.focus.param", root.toString())
            putBundle("miui.focus.pics", Bundle().apply {
                putParcelable("miui.focus.pic_charge", Icon.createWithResource(context,
                    if (activeCharging && AppRuntime.animateIslandPreview) R.drawable.ic_charge_motion else R.drawable.ic_stat_battery))
            })
            putBundle("miui.focus.actions", Bundle().apply { putParcelable("miui.focus.action_stop", stop) })
        }
    }
}
