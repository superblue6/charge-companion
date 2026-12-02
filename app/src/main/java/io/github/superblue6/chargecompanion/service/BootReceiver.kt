package io.github.superblue6.chargecompanion.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.superblue6.chargecompanion.data.AppSettings

/** Explicit opt-in only. System force-stop and OEM background rules remain authoritative. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val preferences = AppSettings(context)
        if (!preferences.read().resumeOnBoot || !preferences.isMonitoringEnabled()) return
        try {
            MonitorService.start(context)
        } catch (failure: RuntimeException) {
            preferences.recordError("系统未允许恢复监测，请打开应用后点“开启监测”。")
            Log.w("ChargeCompanion", "Automatic restart was denied by the operating system", failure)
        }
    }
}
