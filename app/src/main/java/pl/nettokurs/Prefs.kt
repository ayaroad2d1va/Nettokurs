package pl.nettokurs

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Prefs {
    const val ACTIVE = "active"
    const val VAT = "vat"
    const val GREEN = "green"
    const val ORANGE = "orange"
    const val SOUND = "sound"
    const val VIBRATE = "vibrate"
    const val HIDE_SEC = "hide_sec"
    const val POS_X = "pos_x"
    const val POS_Y = "pos_y"

    // PRO: koszty własne, TTS, strefy, filtr dolotu, inteligentne progi
    const val FUEL_L100 = "fuel_l100"
    const val FUEL_PRICE = "fuel_price"
    const val MAINT_KM = "maint_km"
    const val FLEET_PCT = "fleet_pct"
    const val MAX_PICKUP_KM = "max_pickup_km"
    const val TTS_ON = "tts_on"
    const val BLACKLIST = "blacklist"
    const val SMART_THRESHOLDS = "smart_thresholds"
    const val DEAD_ZONES = "dead_zones"
    const val DEFAULT_DEAD_ZONES = "dojlidy, zawady, bacieczki, starosielce, krywlany, pietrasze"

    // Sesja i licencja
    const val AUTH_TOKEN = "auth_token"
    const val REFRESH_TOKEN = "refresh_token"
    const val USER_EMAIL = "user_email"
    const val USER_PLAN = "user_plan"       // "free", "pro", "beta"
    const val USED_SEC = "used_sec"
    const val USED_DAY = "used_day"
    const val IS_BANNED = "is_banned"
    const val LIMIT_REACHED = "limit_reached"

    fun kOn(a: App) = "on_" + a.name
    fun kComm(a: App) = "comm_" + a.name
    fun kNet(a: App) = "net_" + a.name

    private val DEF_COMM = mapOf(App.BOLT to 25f, App.UBER to 25f, App.FREENOW to 22f)

    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("nk_prefs", Context.MODE_PRIVATE)
    fun bool(c: Context, k: String, d: Boolean) = sp(c).getBoolean(k, d)
    fun setBool(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean(k, v).apply()
    fun float(c: Context, k: String, d: Float) = sp(c).getFloat(k, d)
    fun setFloat(c: Context, k: String, v: Float) = sp(c).edit().putFloat(k, v).apply()
    fun int(c: Context, k: String, d: Int) = sp(c).getInt(k, d)
    fun setInt(c: Context, k: String, v: Int) = sp(c).edit().putInt(k, v).apply()
    fun str(c: Context, k: String, d: String = "") = sp(c).getString(k, d) ?: d
    fun setStr(c: Context, k: String, v: String) = sp(c).edit().putString(k, v).apply()

    fun appOn(c: Context, a: App) = bool(c, kOn(a), true)
    fun comm(c: Context, a: App) = float(c, kComm(a), DEF_COMM[a]!!)
    fun commDefault(a: App) = DEF_COMM[a]!!
    fun showsNet(c: Context, a: App) = bool(c, kNet(a), a != App.FREENOW)
    fun vat(c: Context) = bool(c, VAT, true)
    fun green(c: Context) = float(c, GREEN, 2.20f)
    fun orange(c: Context) = float(c, ORANGE, 1.80f)
    fun hideSec(c: Context) = int(c, HIDE_SEC, 10)

    // PRO parametry
    fun isPro(c: Context): Boolean {
        val p = str(c, USER_PLAN, "free").lowercase()
        return (p == "pro" || p == "beta") && !bool(c, IS_BANNED, false)
    }
    fun isLoggedIn(c: Context) = str(c, AUTH_TOKEN).isNotEmpty() || LicenseManager.isLocalDemoMode()
    fun fuelL100(c: Context) = float(c, FUEL_L100, 9.5f)
    fun fuelPrice(c: Context) = float(c, FUEL_PRICE, 2.95f)
    fun maintKm(c: Context) = float(c, MAINT_KM, 0.25f)
    fun fleetPct(c: Context) = float(c, FLEET_PCT, 0f)
    fun maxPickupKm(c: Context) = float(c, MAX_PICKUP_KM, 4.0f)
    fun ttsOn(c: Context) = bool(c, TTS_ON, false) && isPro(c)
    fun smartThresholds(c: Context) = bool(c, SMART_THRESHOLDS, true) && isPro(c)
    fun blacklistWords(c: Context): List<String> =
        str(c, BLACKLIST, "").split(",").map { it.trim().lowercase() }.filter { it.length >= 3 }
    fun deadZoneWords(c: Context): List<String> =
        str(c, DEAD_ZONES, DEFAULT_DEAD_ZONES).split(",").map { it.trim().lowercase() }.filter { it.length >= 3 }

    // --- statystyki dzienne (ogólne + per aplikacja dla PRO) ---
    fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    @Synchronized
    fun addStat(c: Context, app: App, perKm: Double) {
        val s = sp(c)
        val td = today()
        val same = s.getString("st_day", "") == td
        val ed = s.edit()
        if (!same) {
            ed.putString("st_day", td).putInt("st_n", 0).putFloat("st_sum", 0f)
            for (a in App.values()) {
                ed.putInt("st_n_${a.name}", 0).putFloat("st_sum_${a.name}", 0f)
            }
        }
        val n = if (same) s.getInt("st_n", 0) else 0
        val sum = if (same) s.getFloat("st_sum", 0f) else 0f
        val an = if (same) s.getInt("st_n_${app.name}", 0) else 0
        val asum = if (same) s.getFloat("st_sum_${app.name}", 0f) else 0f
        ed.putString("st_day", td)
            .putInt("st_n", n + 1)
            .putFloat("st_sum", sum + perKm.toFloat())
            .putInt("st_n_${app.name}", an + 1)
            .putFloat("st_sum_${app.name}", asum + perKm.toFloat())
            .apply()
    }

    fun stats(c: Context): Pair<Int, Float> {
        val s = sp(c)
        if (s.getString("st_day", "") != today()) return 0 to 0f
        val n = s.getInt("st_n", 0)
        return n to (if (n > 0) s.getFloat("st_sum", 0f) / n else 0f)
    }

    fun appStats(c: Context, app: App): Pair<Int, Float> {
        val s = sp(c)
        if (s.getString("st_day", "") != today()) return 0 to 0f
        val n = s.getInt("st_n_${app.name}", 0)
        return n to (if (n > 0) s.getFloat("st_sum_${app.name}", 0f) / n else 0f)
    }

   fun logout(c: Context) {
        sp(c).edit()
            .remove(AUTH_TOKEN)
            .remove(REFRESH_TOKEN)
            .remove(USER_EMAIL)
            .putString(USER_PLAN, "free")
            .putBoolean(IS_BANNED, false)
            .apply()
    }
    
}
