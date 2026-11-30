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

/**
 * Zarządza logowaniem (Supabase Auth), wiązaniem urządzenia (anty-multikonto)
 * oraz serwerowym limitem 2 godzin dziennie dla wersji FREE.
 */
object LicenseManager {
    // === KONFIGURACJA SUPABASE ===
    // Wklej tutaj swój Project URL i Anon Key z panelu Supabase (Settings -> API).
    // Dopóki zostawisz domyślne wartości, aplikacja działa w trybie lokalnym DEMO.
    const val SUPABASE_URL = "https://rcmwwowhgzrsyopemyyt.supabase.co"
    const val SUPABASE_ANON_KEY = "sb_publishable_GkNlWrP1bgFFb4vc0l2sgA_V4iTYNdM"

    const val FREE_DAILY_LIMIT_SEC = 7200 // 2 godziny = 7200 sekund
    private val io = Executors.newSingleThreadExecutor()

    fun isLocalDemoMode(): Boolean = SUPABASE_URL.contains("TWOJ_PROJEKT")

    /** Stabilny, zhashowany identyfikator fizycznego telefonu (odporny na multikonta). */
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

    /** Logowanie przez Supabase Auth (e-mail + hasło) i natychmiastowe sprawdzenie licencji/urządzenia. */
    fun login(c: Context, email: String, pass: String, onDone: (Boolean, String) -> Unit) {
        if (isLocalDemoMode()) {
            Prefs.setStr(c, Prefs.AUTH_TOKEN, "demo_token")
            Prefs.setStr(c, Prefs.USER_EMAIL, email)
            val plan = if (pass.equals("PRO2026", true)) "pro" else "free"
            Prefs.setStr(c, Prefs.USER_PLAN, plan)
            onDone(true, "Tryb lokalny DEMO ($plan). Podmień klucze Supabase przed udostępnieniem.")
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
                Prefs.setStr(c, Prefs.AUTH_TOKEN, token)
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

    /** Rejestracja nowego konta bezpośrednio z aplikacji (lub użyj strony WWW). */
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

    /** Wysyła heartbeat (+addSec sekund pracy) do Supabase RPC; aktualizuje plan, ban i limit urządzenia. */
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

    private fun syncLicenseBlocking(c: Context, addSec: Int): String? {
        val token = Prefs.str(c, Prefs.AUTH_TOKEN)
        if (token.isEmpty()) return "Brak sesji"
        return try {
            val payload = JSONObject()
                .put("p_device_hash", deviceHash(c))
                .put("p_add_seconds", addSec)
                .toString()
            val (code, resp) = post("$SUPABASE_URL/rest/v1/rpc/heartbeat_usage", payload, token)
            if (code !in 200..299) {
                Log.w("NettoKurs", "heartbeat HTTP $code: $resp")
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
