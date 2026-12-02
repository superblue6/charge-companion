package io.github.superblue6.chargecompanion.data

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import io.github.superblue6.chargecompanion.core.BatteryReading
import io.github.superblue6.chargecompanion.core.ChargeState
import io.github.superblue6.chargecompanion.core.PowerSource

/** Reads battery-side measurements. It never claims to measure charger-input power. */
class BatteryReader(context: Context) {
    private val app = context.applicationContext
    private val batteryManager = app.getSystemService(BatteryManager::class.java)
    private val powerManager = app.getSystemService(PowerManager::class.java)

    fun read(settings: MonitorSettings, batteryIntent: Intent? = null): RawBatteryReading {
        val intent = batteryIntent ?: app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        fun extra(key: String): Int? = intent?.getIntExtra(key, Int.MIN_VALUE)?.takeUnless { it == Int.MIN_VALUE }
        fun property(key: Int): Long? = runCatching { batteryManager?.getIntProperty(key) }
            .getOrNull()?.takeUnless { it == Int.MIN_VALUE }?.toLong()

        val level = extra(BatteryManager.EXTRA_LEVEL)
        val scale = extra(BatteryManager.EXTRA_SCALE)
        val percent = if (level != null && scale != null && scale > 0 && level in 0..scale) {
            ((level.toLong() * 100L) / scale).toInt()
        } else null

        val plug = extra(BatteryManager.EXTRA_PLUGGED)
        val source = when {
            plug == null -> PowerSource.UNKNOWN
            plug == 0 -> PowerSource.NONE
            plug and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> PowerSource.WIRELESS
            plug and BatteryManager.BATTERY_PLUGGED_AC != 0 -> PowerSource.AC
            plug and BatteryManager.BATTERY_PLUGGED_USB != 0 -> PowerSource.USB
            plug and 8 != 0 -> PowerSource.DOCK
            else -> PowerSource.UNKNOWN
        }
        val state = when (extra(BatteryManager.EXTRA_STATUS)) {
            BatteryManager.BATTERY_STATUS_CHARGING -> ChargeState.CHARGING
            BatteryManager.BATTERY_STATUS_FULL -> ChargeState.FULL
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> ChargeState.NOT_CHARGING
            BatteryManager.BATTERY_STATUS_DISCHARGING -> ChargeState.DISCHARGING
            else -> ChargeState.UNKNOWN
        }
        val rawCurrent = property(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val chargeCounter = property(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it >= 0 }
        val capacity = if (settings.batteryCapacityMah > 0) settings.batteryCapacityMah * 1000L else {
            // Charge counter is remaining charge, never full capacity by itself. Avoid low-SOC
            // division where integer percent rounding would make this approximation unstable.
            if (percent != null && percent in 20..95) chargeCounter?.let { it * 100L / percent } else null
        }?.takeIf { it in 1_000_000L..20_000_000L }
        // Keep raw OEM values for diagnostics. Implausible values do not become visible telemetry.
        val current = rawCurrent?.takeIf { it in -100_000_000L..100_000_000L }
            ?.let { if (settings.invertCurrent) -it else it }
        val systemEta = if (state == ChargeState.CHARGING && source != PowerSource.NONE) {
            runCatching { batteryManager?.computeChargeTimeRemaining() }.getOrNull()?.takeIf { it > 0 }
        } else null

        return RawBatteryReading(
            reading = BatteryReading(
                elapsedRealtimeMs = SystemClock.elapsedRealtime(),
                timestampEpochMs = System.currentTimeMillis(),
                levelPercent = percent,
                currentMicroAmps = current,
                voltageMilliVolts = extra(BatteryManager.EXTRA_VOLTAGE)?.takeIf { it in 1..30_000 },
                temperatureDeciCelsius = extra(BatteryManager.EXTRA_TEMPERATURE)?.takeIf { it in -500..1500 },
                chargeCounterMicroAh = chargeCounter,
                powerSource = source,
                chargeState = state,
                isScreenOn = powerManager?.isInteractive == true,
                systemRemainingTimeMs = systemEta,
                profileId = settings.chargerProfile,
                batteryCapacityMicroAh = capacity
            ),
            rawCurrentMicroAmps = rawCurrent
        )
    }
}
