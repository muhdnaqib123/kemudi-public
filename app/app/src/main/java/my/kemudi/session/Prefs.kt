package my.kemudi.session

import android.content.Context

/** User settings and a few facts Setup remembers between sessions. */
object Prefs {
    enum class Quality { AUTO, SHARP, SMOOTH }

    private fun p(c: Context) = c.getSharedPreferences("kemudi", Context.MODE_PRIVATE)

    fun quality(c: Context): Quality =
        runCatching { Quality.valueOf(p(c).getString("quality", Quality.AUTO.name)!!) }.getOrDefault(Quality.AUTO)

    fun setQuality(c: Context, q: Quality) = p(c).edit().putString("quality", q.name).apply()

    /** On: dark Android Auto map from 7 pm to 7 am. Off: always light. */
    fun nightAuto(c: Context): Boolean = p(c).getBoolean("night_auto", true)
    fun setNightAuto(c: Context, on: Boolean) = p(c).edit().putBoolean("night_auto", on).apply()

    /** Setup step 3: the car's Bluetooth was seen as a music output at least once. */
    fun carBluetoothSeen(c: Context): Boolean = p(c).getBoolean("bt_seen", false)
    fun markCarBluetooth(c: Context) = p(c).edit().putBoolean("bt_seen", true).apply()

    /** Setup step 4: a car has shown video from this phone at least once. */
    fun carSeen(c: Context): Boolean = p(c).getBoolean("car_seen", false)
    fun markCarSeen(c: Context) = p(c).edit().putBoolean("car_seen", true).apply()

    /** Setup steps 1 and 2: Android Auto's head unit server answered at least once. */
    fun serverSeen(c: Context): Boolean = p(c).getBoolean("server_seen", false)
    fun markServerSeen(c: Context) = p(c).edit().putBoolean("server_seen", true).apply()

    /** Setup step 1: Android Auto accepted a connection, or the user confirmed developer mode is on. */
    fun devModeSeen(c: Context): Boolean = p(c).getBoolean("dev_seen", false)
    fun markDevMode(c: Context) = p(c).edit().putBoolean("dev_seen", true).apply()

    /** Setup step the user ticked by hand ("I've done this"), because Android gives no way to read
     *  Android Auto's own settings. Set 0..4; auto-detected steps set their own flags too. */
    fun stepDone(c: Context, i: Int): Boolean = p(c).getBoolean("step_$i", false)

    fun markStepDone(c: Context, i: Int) {
        val e = p(c).edit().putBoolean("step_$i", true)
        when (i) {
            0 -> e.putBoolean("dev_seen", true)
            1 -> e.putBoolean("server_seen", true)
        }
        e.apply()
    }

    /** The one-time welcome sheet was shown. */
    fun welcomeSeen(c: Context): Boolean = p(c).getBoolean("welcome", false)
    fun markWelcome(c: Context) = p(c).edit().putBoolean("welcome", true).apply()
}
