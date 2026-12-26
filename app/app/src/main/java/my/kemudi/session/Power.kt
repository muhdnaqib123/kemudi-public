package my.kemudi.session

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager

/** One log line on battery and heat: a hot phone slows itself down, which shows up as lag and broken sound. */
object Power {
    fun describe(ctx: Context): String {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val temp = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val source = when (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) {
            0 -> "not charging"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_AC -> "fast charger"
            else -> "other charger"
        }
        // Unit and sign differ between phone makers, so the raw number is logged.
        val now = ctx.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val heat = ctx.getSystemService(PowerManager::class.java).currentThermalStatus
        val screen = ctx.getSystemService(PowerManager::class.java).isInteractive
        return "power: battery $level%, $temp C, $source, current $now, heat level $heat, phone screen ${if (screen) "on" else "off"}"
    }
}
