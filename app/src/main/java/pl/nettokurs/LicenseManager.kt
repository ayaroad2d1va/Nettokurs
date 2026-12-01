package pl.nettokurs

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import android.util.Log
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

object LicenseManager {
    const val SUPABASE_URL = "https://rcmwwowhgzrsyopemyyt.supabase.co"
    const val SUPABASE_ANON_KEY = "sb_publishable_GkNlWrP1bgFFb4vc0l2sgA_V4iTYNdM"

    const val FREE_DAILY_LIMIT_SEC = 7200
    private val io = Executors.newSingleThreadExecutor()

    fun isLocalDemoMode(): Boolean = SUPABASE_URL.contains("TWOJ_PROJEKT")

    @SuppressLint("HardwareIds")
    fun deviceHash(c: Context): String {
        val raw = Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
        val salted = "nk_v2_salt:$raw"
        val digest = MessageDigest.getInstance("SHA-256").digest(salted.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun canUseOverlayNow(c: Context): Boolean {
        if (Prefs.bool(c, Prefs.IS_BANNED, false)) return false
        if (!Prefs.isLoggedIn(c)) return false
        if (Prefs.isPro(c)) return true
        val used = localUsedToday(c)
        return used < FREE_DAILY_LIMIT_SEC && !Prefs.bool(c, Prefs.LIMIT_REACHED, false)
    }

    fun remainingFreeMinutes(c: Context): Int {
        val left = (FREE_DAILY_LIMIT_SEC - localUsedToday(c)).coerceAtLeast(0)
        return left / 60
    }

    private fun localUsedToday(c: Context): Int {
        if (Prefs.str(c, Prefs.USED_DAY) != Prefs.today()) {
            Prefs.setStr(c, Prefs.USED_DAY, Prefs.today())
            Prefs.setInt(c, Prefs.USED_SEC, 0)
            Prefs.setBool(c, Prefs.LIMIT_REACHED, false)
            return 0
        }
        return Prefs.int(c, Prefs.USED_SEC, 0)
    }

    fun login(c: Context, email: String, pass: String, onDone: (Boolean, String) -> Unit) {
        if (isLocalDemoMode()) {
            Prefs.setStr(c, Prefs.AUTH_TOKEN, "demo_token")
            Prefs.setStr(c, Prefs.USER_EMAIL, email)
            val plan = if (pass.equals("PRO2026", true)) "pro" else "free"
            Prefs.setStr(c, Prefs.USER_PLAN, plan)
            onDone(true, "Tryb lokalny DEMO ($plan).")
            return
        }
        io.execute {
            try {
                val body = JSONObject().put("email", email).put("password", pass).toString()
                val (code, resp) = post("$SUPABASE_URL/auth/v1/token?grant_type=password", body, null)
                if (code !in 200..299) {
                    val msg = runCatching { JSONObject(resp).optString("error_description", "Błędny e-mail lub hasło") }.getOrDefault("Błąd logowania")
                    onDone(false, msg)
                    return@execute
                }
                val json = JSONObject(resp)
                val token = json.getString("access_token")
                val refresh = json.optString("refresh_token", "")
                Prefs.setStr(c, Prefs.AUTH_TOKEN, token)
                if (refresh.isNotEmpty()) Prefs.setStr(c, Prefs.REFRESH_TOKEN, refresh)
                Prefs.setStr(c, Prefs.USER_EMAIL, email)
                val syncErr = syncLicenseBlocking(c, 0)
                if (syncErr != null) {
                    Prefs.logout(c)
                    onDone(false, syncErr)
                } else {
                    onDone(true, "Zalogowano (${Prefs.str(c, Prefs.USER_PLAN, "free").uppercase()})")
                }
            } catch (e: Exception) {
                Log.e("NettoKurs", "login error", e)
                onDone(false, "Brak połączenia z serwerem.")
            }
        }
    }

    fun register(c: Context, email: String, pass: String, onDone: (Boolean, String) -> Unit) {
        if (isLocalDemoMode()) {
            login(c, email, pass, onDone)
            return
        }
        io.execute {
            try {
                val body = JSONObject().put("email", email).put("password", pass).toString()
                val (code, resp) = post("$SUPABASE_URL/auth/v1/signup", body, null)
                if (code !in 200..299) {
                    val msg = runCatching { JSONObject(resp).optString("msg", "Nie udało się założyć konta") }.getOrDefault("Błąd rejestracji")
                    onDone(false, msg)
                    return@execute
                }
                onDone(true, "Konto utworzone! Możesz się teraz zalogować.")
            } catch (e: Exception) {
                onDone(false, "Brak połączenia z serwerem.")
            }
        }
    }

    fun sendHeartbeat(c: Context, addSec: Int, onDone: (() -> Unit)? = null) {
        if (isLocalDemoMode()) {
            if (!Prefs.isPro(c) && addSec > 0) {
                val next = localUsedToday(c) + addSec
                Prefs.setInt(c, Prefs.USED_SEC, next)
                if (next >= FREE_DAILY_LIMIT_SEC) Prefs.setBool(c, Prefs.LIMIT_REACHED, true)
            }
            onDone?.invoke()
            return
        }
        if (Prefs.str(c, Prefs.AUTH_TOKEN).isEmpty()) { onDone?.invoke(); return }
        io.execute {
            syncLicenseBlocking(c, addSec)
            onDone?.invoke()
        }
    }

    /** Cicho wysyła zanonimizowany sygnał popytu do tabeli demand_logs w Supabase. */
    fun logDemand(
        c: Context,
        appName: String,
        latGrid: Double?,
        lngGrid: Double?,
        zoneHint: String?,
        pricePln: Double,
        totalKm: Double,
        pickupKm: Double,
        ratePerKm: Double
    ) {
        if (isLocalDemoMode()) return
        if (Prefs.str(c, Prefs.AUTH_TOKEN).isEmpty()) return
        io.execute {
            try {
                val body = JSONObject().apply {
                    put("app_name", appName)
                    if (latGrid != null && lngGrid != null) {
                        put("lat_grid", latGrid)
                        put("lng_grid", lngGrid)
                    }
                    if (!zoneHint.isNullOrBlank()) put("zone_hint", zoneHint)
                    put("price_pln", Math.round(pricePln * 100.0) / 100.0)
                    put("total_km", Math.round(totalKm * 100.0) / 100.0)
                    put("pickup_km", Math.round(pickupKm * 100.0) / 100.0)
                    put("rate_per_km", Math.round(ratePerKm * 100.0) / 100.0)
                }.toString()
                val (code, resp) = postWithAuth(c, "$SUPABASE_URL/rest/v1/demand_logs", body)
                if (code !in 200..299) {
                    Log.w("NettoKurs", "demand_log HTTP $code:$resp")
                }
            } catch (e: Exception) {
                Log.e("NettoKurs", "demand_log error", e)
            }
        }
    }

    private fun syncLicenseBlocking(c: Context, addSec: Int): String? {
        if (Prefs.str(c, Prefs.AUTH_TOKEN).isEmpty()) return "Brak sesji"
        return try {
            val payload = JSONObject()
                .put("p_device_hash", deviceHash(c))
                .put("p_add_seconds", addSec)
                .toString()
            val (code, resp) = postWithAuth(c, "$SUPABASE_URL/rest/v1/rpc/heartbeat_usage", payload)
            if (code !in 200..299) {
                Log.w("NettoKurs", "heartbeat HTTP $code:$resp")
                return null
            }
            val j = JSONObject(resp)
            if (j.optBoolean("device_mismatch", false)) {
                return "To konto PRO jest już przypisane do innego telefonu."
            }
            val banned = j.optBoolean("is_banned", false)
            val plan = j.optString("plan", "free")
            val used = j.optInt("used_seconds", 0)
            val allowed = j.optBoolean("allowed", true)

            Prefs.setBool(c, Prefs.IS_BANNED, banned)
            Prefs.setStr(c, Prefs.USER_PLAN, plan)
            Prefs.setStr(c, Prefs.USED_DAY, Prefs.today())
            Prefs.setInt(c, Prefs.USED_SEC, used)
            Prefs.setBool(c, Prefs.LIMIT_REACHED, !allowed)
            if (banned) "Konto zostało zablokowane przez administratora." else null
        } catch (e: Exception) {
            Log.e("NettoKurs", "sync error", e)
            null
        }
    }

    private fun refreshSessionBlocking(c: Context): String? {
        val refresh = Prefs.str(c, Prefs.REFRESH_TOKEN)
        if (refresh.isEmpty()) return null
        return try {
            val body = JSONObject().put("refresh_token", refresh).toString()
            val (code, resp) = post("$SUPABASE_URL/auth/v1/token?grant_type=refresh_token", body, null)
            if (code !in 200..299) {
                Log.w("NettoKurs", "refresh HTTP $code:$resp")
                return null
            }
            val json = JSONObject(resp)
            val newToken = json.optString("access_token", "")
            val newRefresh = json.optString("refresh_token", "")
            if (newToken.isEmpty()) return null
            Prefs.setStr(c, Prefs.AUTH_TOKEN, newToken)
            if (newRefresh.isNotEmpty()) Prefs.setStr(c, Prefs.REFRESH_TOKEN, newRefresh)
            newToken
        } catch (e: Exception) {
            Log.e("NettoKurs", "refresh error", e)
            null
        }
    }

    private fun postWithAuth(c: Context, urlStr: String, body: String): Pair<Int, String> {
        val token = Prefs.str(c, Prefs.AUTH_TOKEN)
        if (token.isEmpty()) return 401 to "no token"
        val res = post(urlStr, body, token)
        if (res.first == 401) {
            val newToken = refreshSessionBlocking(c)
            if (newToken != null) {
                return post(urlStr, body, newToken)
            }
        }
        return res
    }

    private fun post(urlStr: String, body: String, bearer: String?): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000
            readTimeout = 8000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("apikey", SUPABASE_ANON_KEY)
            if (bearer != null) setRequestProperty("Authorization", "Bearer $bearer")
        }
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        conn.disconnect()
        return code to text
    }
}
