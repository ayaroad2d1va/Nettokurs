package pl.nettokurs

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.MobileAds
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class MainActivity : Activity() {
    private val BG = 0xFF111315.toInt()
    private val CARD = 0xFF1A1D21.toInt()
    private val TXT = 0xFFF3F4F6.toInt()
    private val MUTED = 0xFF9CA3AF.toInt()
    private val ACC = 0xFF22C55E.toInt()
    private val WARN = 0xFFF59E0B.toInt()
    private val ERR = 0xFFEF4444.toInt()

    private val ADMOB_BANNER_ID = "ca-app-pub-3940256099942544/6300978111"

    private lateinit var content: FrameLayout
    private lateinit var adContainer: FrameLayout
    private lateinit var navBar: LinearLayout
    private var adView: AdView? = null
    private val pages = ArrayList<View>()

    private lateinit var tvAcc: TextView
    private lateinit var tvOvl: TextView
    private lateinit var tvLoc: TextView
    private lateinit var tvStats: TextView
    private lateinit var tvLicense: TextView
    private lateinit var tvAccountInfo: TextView
    private lateinit var swActive: Switch

    private lateinit var proLockBanner: LinearLayout
    private lateinit var proFieldsContainer: LinearLayout
    private lateinit var accountStatusCard: LinearLayout
    private lateinit var loginFormCard: LinearLayout

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        MobileAds.initialize(this) {}

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(8))
        }
        header.addView(label("NettoKurs", 22f, TXT, true), LinearLayout.LayoutParams(0, -2, 1f))
        tvLicense = label("WYMAGANE LOGOWANIE", 12f, WARN, true)
        header.addView(tvLicense)
        root.addView(header)

        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))

        pages += pageStart()
        pages += pageApps()
        pages += pagePro()
        pages += pageAccount()
        pages.forEach { content.addView(it) }

        adContainer = FrameLayout(this).apply { setBackgroundColor(0xFF0B0D0F.toInt()) }
        root.addView(adContainer, LinearLayout.LayoutParams(-1, -2))

        navBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(CARD) }
        listOf("START", "APKI", "PRO", "KONTO").forEachIndexed { i, n ->
            navBar.addView(Button(this).apply {
                text = n; textSize = 12f; setTextColor(TXT); setBackgroundColor(Color.TRANSPARENT)
                setOnClickListener {
                    if (isAccessAllowed()) select(i) else select(3)
                }
            }, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
        root.addView(navBar)
        setContentView(root)
        select(if (isAccessAllowed()) 0 else 3)
        checkForUpdate()
    }

    override fun onResume() {
        super.onResume()
        LicenseManager.sendHeartbeat(this, 0) { runOnUiThread { refresh() } }
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    override fun onDestroy() {
        adView?.destroy()
        super.onDestroy()
    }

    private fun currentVersionInfo(): Pair<Long, String> {
        return try {
            @Suppress("DEPRECATION")
            val pi = packageManager.getPackageInfo(packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
            code to (pi.versionName ?: "?")
        } catch (_: Throwable) {
            0L to "?"
        }
    }

    private fun checkForUpdate() {
        val repo = getString(R.string.github_repo).trim()
        if (repo.isEmpty()) return
        val (currentCode, _) = currentVersionInfo()
        Thread {
            try {
                val url = URL("https://github.com/$repo/releases/latest/download/version.json")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("User-Agent", "NettoKurs-Android")
                }
                if (conn.responseCode != 200) return@Thread
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val json = JSONObject(body)
                val remoteCode = json.optLong("versionCode", 0L)
                val remoteName = json.optString("versionName", "")
                val apkUrl = json.optString("apkUrl", "")
                if (remoteCode > currentCode && apkUrl.isNotEmpty()) {
                    runOnUiThread {
                        if (!isFinishing) {
                            AlertDialog.Builder(this)
                                .setTitle("Dostępna aktualizacja ($remoteName)")
                                .setMessage("Jest nowa wersja NettoKurs. Kliknij poniżej, aby pobrać i zainstalować bez utraty ustawień ani logowania.")
                                .setPositiveButton("Pobierz i zainstaluj") { _, _ ->
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl)))
                                }
                                .setNegativeButton("Później", null)
                                .show()
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }.start()
    }

    private fun isAccessAllowed(): Boolean {
        return Prefs.isLoggedIn(this) && !Prefs.bool(this, Prefs.IS_BANNED, false)
    }

    private fun select(i: Int) {
        pages.forEachIndexed { k, p -> p.visibility = if (k == i) View.VISIBLE else View.GONE }
    }

    private fun setEnabledRecursive(v: View, enabled: Boolean) {
        v.isEnabled = enabled
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                setEnabledRecursive(v.getChildAt(i), enabled)
            }
        }
    }

    private fun accOn(): Boolean {
        val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return s.contains("$packageName/") && s.contains("OfferService")
    }

    private fun ovlOn() = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)

    private fun locOn() = Build.VERSION.SDK_INT < 23 ||
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun refreshAds() {
        if (!isAccessAllowed() || Prefs.isPro(this)) {
            adContainer.visibility = View.GONE
            adView?.destroy(); adView = null; adContainer.removeAllViews()
        } else {
            adContainer.visibility = View.VISIBLE
            if (adView == null) {
                val av = AdView(this).apply {
                    setAdSize(AdSize.BANNER)
                    adUnitId = ADMOB_BANNER_ID
                }
                adContainer.addView(av, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
                av.loadAd(AdRequest.Builder().build())
                adView = av
            }
        }
    }

    private fun refresh() {
        val pro = Prefs.isPro(this)
        val logged = Prefs.isLoggedIn(this)
        val banned = Prefs.bool(this, Prefs.IS_BANNED, false)
        val allowed = logged && !banned

        navBar.visibility = if (allowed) View.VISIBLE else View.GONE
        if (!allowed) select(3)

        accountStatusCard.visibility = if (logged || banned) View.VISIBLE else View.GONE
        loginFormCard.visibility = if (!logged) View.VISIBLE else View.GONE

        proLockBanner.visibility = if (pro) View.GONE else View.VISIBLE
        setEnabledRecursive(proFieldsContainer, pro)
        proFieldsContainer.alpha = if (pro) 1.0f else 0.45f

        tvLicense.text = when {
            banned -> "ZABLOKOWANE"
            !logged -> "ZALOGUJ SIĘ"
            pro -> "PLAN PRO · BEZ LIMITU"
            else -> "FREE · Zostało ${LicenseManager.remainingFreeMinutes(this)} min/dziś"
        }
        tvLicense.setTextColor(when {
            banned -> ERR
            pro -> ACC
            else -> WARN
        })

        tvAcc.text = if (accOn()) "✔ Usługa dostępności: WŁĄCZONA" else "✖ Usługa dostępności: wyłączona"
        tvAcc.setTextColor(if (accOn()) ACC else ERR)
        tvOvl.text = if (ovlOn()) "✔ Nakładka ekranowa: włączona" else "• Nakładka ekranowa: wyłączona"
        tvOvl.setTextColor(if (ovlOn()) ACC else WARN)
        tvLoc.text = if (locOn()) "✔ Lokalizacja (mapa popytu): włączona" else "• Lokalizacja (mapa popytu): wyłączona"
        tvLoc.setTextColor(if (locOn()) ACC else WARN)

        val st = Prefs.stats(this)
        val sb = StringBuilder()
        sb.append(String.format(Locale("pl", "PL"), "Dziś: %d ofert · śr. %.2f zł/km", st.first, st.second))
        if (pro) {
            for (a in App.values()) {
                val ast = Prefs.appStats(this, a)
                if (ast.first > 0) sb.append(String.format(Locale("pl", "PL"), "\n• %s: %d ofert (%.2f zł/km)", a.label, ast.first, ast.second))
            }
        }
        tvStats.text = sb.toString()
        swActive.isChecked = Prefs.bool(this, Prefs.ACTIVE, true)

        val email = Prefs.str(this, Prefs.USER_EMAIL, "Nie zalogowano")
        val devShort = LicenseManager.deviceHash(this).take(10).uppercase()
        val (_, verName) = currentVersionInfo()
        val banNote = if (banned) "\n\n✖ To konto zostało zablokowane." else ""
        tvAccountInfo.text = "Konto: $email\nPlan: ${Prefs.str(this, Prefs.USER_PLAN, "free").uppercase()}\nWersja: $verName\nID urządzenia: $devShort$banNote"

        refreshAds()
    }

    // ---------- STRONA 1: START ----------
    private fun pageStart(): View = scroll { col ->
        swActive = Switch(this).apply {
            text = "Analiza ofert aktywna"; setTextColor(TXT); textSize = 18f
            setOnCheckedChangeListener { _, v -> Prefs.setBool(this@MainActivity, Prefs.ACTIVE, v) }
        }
        col.addView(card().apply { addView(swActive) })
        tvAcc = label("", 14f, TXT, false); tvOvl = label("", 14f, TXT, false); tvLoc = label("", 14f, TXT, false)
        col.addView(card().apply {
            addView(label("Uprawnienia systemowe", 12f, MUTED, false)); addView(tvAcc)
            addView(button("Włącz usługę dostępności") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
            addView(tvOvl)
            addView(button("Nadaj zgodę na nakładkę") {
                if (Build.VERSION.SDK_INT >= 23) startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            })
            addView(tvLoc)
            addView(button("Włącz lokalizację (mapa popytu)") {
                if (Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), 101)
            })
        })
        tvStats = label("", 16f, TXT, true)
        col.addView(card().apply { addView(label("Dzisiejsze statystyki", 12f, MUTED, false)); addView(tvStats) })
        col.addView(card().apply {
            addView(label("Progi kolorów (zł/km)", 15f, TXT, true))
            addView(num("ZIELONY od (≥)", Prefs.GREEN, 2.20f))
            addView(num("POMARAŃCZOWY od (≥), poniżej = CZERWONY", Prefs.ORANGE, 1.80f))
            addView(sw("Dźwięk przy zielonej ofercie", Prefs.SOUND, true))
            addView(sw("Wibracja przy zielonej ofercie", Prefs.VIBRATE, true))
            addView(num("Czas znikania nakładki (s, 3–60)", Prefs.HIDE_SEC, 10f))
            addView(button("Resetuj pozycję nakładki") {
                Prefs.setInt(this@MainActivity, Prefs.POS_X, dp(12)); Prefs.setInt(this@MainActivity, Prefs.POS_Y, dp(60))
            })
        })
    }

    // ---------- STRONA 2: APLIKACJE ----------
    private fun pageApps(): View = scroll { col ->
        col.addView(card().apply {
            addView(label("Obsługiwane aplikacje", 15f, TXT, true))
            for (a in App.values()) addView(sw(a.label + " Driver", Prefs.kOn(a), true))
        })
        col.addView(card().apply {
            addView(label("Prowizje aplikacji", 15f, TXT, true))
            addView(sw("Dolicz VAT 23% od prowizji", Prefs.VAT, true))
            for (a in App.values()) {
                addView(label(a.label, 14f, ACC, true).apply { setPadding(0, dp(10), 0, 0) })
                addView(sw("Kwota w ofercie jest już po prowizji", Prefs.kNet(a), Prefs.showsNet(this@MainActivity, a)))
                addView(num("Prowizja % (bez VAT)", Prefs.kComm(a), Prefs.commDefault(a)))
            }
        })
    }

    // ---------- STRONA 3: FUNKCJE PRO ----------
    private fun pagePro(): View = scroll { col ->
        proLockBanner = card().apply {
            setBackgroundColor(0xFF2B2111.toInt())
            addView(label("🔒 Funkcje dostępne w planie PRO", 15f, WARN, true))
            addView(label("W darmowym planie FREE poniższe ustawienia są zablokowane. Aktywuj plan PRO, aby liczyć realny zysk po paliwie, włączyć inteligentne progi, czarną listę stref i lektora głosowego.", 12f, TXT, false))
        }
        col.addView(proLockBanner)

        proFieldsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        proFieldsContainer.addView(card().apply {
            addView(label("Kalkulator realnego zysku NETTO (PRO)", 15f, ACC, true))
            addView(label("Odejmuje paliwo/LPG, serwis i prowizję partnera flotowego.", 12f, MUTED, false))
            addView(num("Spalanie auta (L / 100 km)", Prefs.FUEL_L100, 9.5f))
            addView(num("Cena paliwa / LPG (zł / L)", Prefs.FUEL_PRICE, 2.95f))
            addView(num("Serwis i amortyzacja (zł / km)", Prefs.MAINT_KM, 0.25f))
            addView(num("Prowizja partnera flotowego (%)", Prefs.FLEET_PCT, 0f))
        })
        proFieldsContainer.addView(card().apply {
            addView(label("Automatyzacja i inteligentne progi (PRO)", 15f, ACC, true))
            addView(sw("Inteligentne progi (pora dnia, postój 10m+, wyjazd)", Prefs.SMART_THRESHOLDS, true))
            addView(label("Martwe strefy / Peryferia (obniża próg na wyjazd o -0,35 zł/km)", 12f, MUTED, false).apply { setPadding(0, dp(8), 0, dp(4)) })
            val dz = EditText(this@MainActivity).apply {
                setText(Prefs.str(this@MainActivity, Prefs.DEAD_ZONES, Prefs.DEFAULT_DEAD_ZONES))
                setTextColor(Color.WHITE); setBackgroundColor(0xFF262B32.toInt()); setPadding(dp(12), dp(10), dp(12), dp(10))
                hint = "np. dojlidy, zawady, bacieczki"
                setHintTextColor(MUTED)
            }
            dz.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { Prefs.setStr(this@MainActivity, Prefs.DEAD_ZONES, s?.toString() ?: "") }
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
            addView(dz)

            addView(sw("Asystent głosowy TTS (czyta stawkę na głos)", Prefs.TTS_ON, false))
            addView(num("Maksymalny dolot do klienta (km, 0 = brak limitu)", Prefs.MAX_PICKUP_KM, 4.0f))
            addView(label("Czarna lista stref (czerwony alarm, oddziel przecinkiem)", 12f, MUTED, false).apply { setPadding(0, dp(8), 0, dp(4)) })
            val bl = EditText(this@MainActivity).apply {
                setText(Prefs.str(this@MainActivity, Prefs.BLACKLIST, ""))
                setTextColor(Color.WHITE); setBackgroundColor(0xFF262B32.toInt()); setPadding(dp(12), dp(10), dp(12), dp(10))
                hint = "np. choroszcz, kleosin, lotnisko"
                setHintTextColor(MUTED)
            }
            bl.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { Prefs.setStr(this@MainActivity, Prefs.BLACKLIST, s?.toString() ?: "") }
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            })
            addView(bl)
        })
        col.addView(proFieldsContainer)
    }

    // ---------- STRONA 4: KONTO I LICENCJA ----------
    private fun pageAccount(): View = scroll { col ->
        tvAccountInfo = label("", 14f, TXT, false)
        accountStatusCard = card().apply {
            addView(label("Status licencji", 12f, MUTED, false))
            addView(tvAccountInfo)
            addView(button("Wyloguj") {
                Prefs.logout(this@MainActivity)
                refresh()
                Toast.makeText(this@MainActivity, "Wylogowano", Toast.LENGTH_SHORT).show()
            })
        }
        col.addView(accountStatusCard)

        loginFormCard = card().apply {
            addView(label("Zaloguj się, aby korzystać z NettoKurs", 16f, TXT, true))
            addView(label("Dostęp do aplikacji wymaga aktywnego konta (FREE 2h/dzień lub PRO).", 12f, MUTED, false))
            val etEmail = EditText(this@MainActivity).apply {
                hint = "Adres e-mail"; setHintTextColor(MUTED); setTextColor(Color.WHITE)
                inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                setBackgroundColor(0xFF262B32.toInt()); setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            val etPass = EditText(this@MainActivity).apply {
                hint = "Hasło (min. 6 znaków)"; setHintTextColor(MUTED); setTextColor(Color.WHITE)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setBackgroundColor(0xFF262B32.toInt()); setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            val tvStatus = label("", 13f, WARN, false)
            addView(etEmail, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, dp(8)) })
            addView(etPass, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(8)) })
            addView(tvStatus)
            addView(button("Zaloguj się") {
                tvStatus.text = "Łączenie..."
                tvStatus.setTextColor(WARN)
                LicenseManager.login(this@MainActivity, etEmail.text.toString().trim(), etPass.text.toString()) { ok, msg ->
                    runOnUiThread {
                        tvStatus.text = msg
                        tvStatus.setTextColor(if (ok) ACC else ERR)
                        refresh()
                        if (ok && isAccessAllowed()) select(0)
                    }
                }
            })
            addView(button("Utwórz nowe konto (FREE)") {
                tvStatus.text = "Rejestracja..."
                tvStatus.setTextColor(WARN)
                LicenseManager.register(this@MainActivity, etEmail.text.toString().trim(), etPass.text.toString()) { ok, msg ->
                    runOnUiThread {
                        tvStatus.text = msg
                        tvStatus.setTextColor(if (ok) ACC else ERR)
                    }
                }
            })
        }
        col.addView(loginFormCard)
    }

    // ---------- pomocnicze ----------
    private fun scroll(build: (LinearLayout) -> Unit): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(4), dp(14), dp(14)) }
        build(col)
        return ScrollView(this).apply { addView(col) }
    }
    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(CARD); setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(6)) }
    }
    private fun label(t: String, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun button(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() } }
    private fun sw(t: String, key: String, def: Boolean) = Switch(this).apply {
        text = t; setTextColor(TXT); setPadding(0, dp(8), 0, dp(8))
        isChecked = Prefs.bool(this@MainActivity, key, def)
        setOnCheckedChangeListener { _, v -> Prefs.setBool(this@MainActivity, key, v) }
    }
    private fun num(t: String, key: String, def: Float): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
        box.addView(label(t, 12f, MUTED, false))
        val cur = if (key == Prefs.HIDE_SEC) Prefs.int(this, key, def.toInt()).toString()
                  else String.format(Locale.US, "%.2f", Prefs.float(this, key, def))
        val e = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(cur); setTextColor(Color.WHITE); setBackgroundColor(0xFF262B32.toInt()); setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        e.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val v = s.toString().replace(',', '.').toFloatOrNull() ?: return
                if (key == Prefs.HIDE_SEC) Prefs.setInt(this@MainActivity, key, v.toInt()) else Prefs.setFloat(this@MainActivity, key, v)
            }
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
        })
        box.addView(e)
        return box
    }
}
