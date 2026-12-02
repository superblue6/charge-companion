package io.github.superblue6.chargecompanion.data

import android.content.Context
import android.os.Build

data class MonitorSettings(
    val targetPercent: Int = 100,
    val invertCurrent: Boolean = false,
    val iconMode: String = "both",
    val enableLiveUpdates: Boolean = true,
    val resumeOnBoot: Boolean = false,
    val screenOnIntervalSeconds: Int = 5,
    val screenOffIntervalSeconds: Int = 30,
    val chargerProfile: String = "default",
    val batteryCapacityMah: Int = 0
)

class AppSettings(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("monitor_settings", Context.MODE_PRIVATE)
    // Calibrated on 25019PNF3C / HyperOS 4 against rising charge counter and SOC.
    // A saved user choice always takes precedence over this device-specific default.
    private val calibratedXiaomi = Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true) && Build.MODEL == "25019PNF3C"

    fun read(): MonitorSettings = MonitorSettings(
        targetPercent = preferences.getInt("target_percent", 100).coerceIn(50, 100),
        invertCurrent = preferences.getBoolean("invert_current", calibratedXiaomi),
        iconMode = preferences.getString("icon_mode", "both").orEmpty().takeIf { it in setOf("both", "current", "eta") } ?: "both",
        enableLiveUpdates = preferences.getBoolean("live_updates", true),
        resumeOnBoot = preferences.getBoolean("resume_on_boot", false),
        screenOnIntervalSeconds = preferences.getInt("screen_on_seconds", 5).coerceIn(2, 60),
        screenOffIntervalSeconds = preferences.getInt("screen_off_seconds", 30).coerceIn(15, 60),
        chargerProfile = preferences.getString("charger_profile", "default").orEmpty().trim().take(48).ifBlank { "default" },
        batteryCapacityMah = preferences.getInt("battery_capacity_mah", if (calibratedXiaomi) 6000 else 0).let {
            if (it in 1000..20_000) it else 0
        }
    )

    fun save(settings: MonitorSettings) {
        preferences.edit()
            .putInt("target_percent", settings.targetPercent.coerceIn(50, 100))
            .putBoolean("invert_current", settings.invertCurrent)
            .putString("icon_mode", settings.iconMode.takeIf { it in setOf("both", "current", "eta") } ?: "both")
            .putBoolean("live_updates", settings.enableLiveUpdates)
            .putBoolean("resume_on_boot", settings.resumeOnBoot)
            .putInt("screen_on_seconds", settings.screenOnIntervalSeconds.coerceIn(2, 60))
            .putInt("screen_off_seconds", settings.screenOffIntervalSeconds.coerceIn(15, 60))
            .putString("charger_profile", settings.chargerProfile.trim().take(48).ifBlank { "default" })
            .putInt("battery_capacity_mah", settings.batteryCapacityMah.let { if (it in 1000..20_000) it else 0 })
            .apply()
    }

    fun isMonitoringEnabled(): Boolean = preferences.getBoolean("monitoring_enabled", false)

    fun setMonitoringEnabled(enabled: Boolean) {
        preferences.edit().putBoolean("monitoring_enabled", enabled).apply()
    }

    fun lastError(): String? = preferences.getString("last_error", null)

    fun recordError(message: String?) {
        preferences.edit().putString("last_error", message).apply()
    }
}
