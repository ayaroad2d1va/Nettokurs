package pl.nettokurs

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Calendar
import java.util.Locale

class OfferService : AccessibilityService() {
    private val h = Handler(Looper.getMainLooper())
    private val pl = Locale("pl", "PL")
    private var wm: WindowManager? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var box: LinearLayout? = null
    private var tvKm: TextView? = null
    private var tvH: TextView? = null
    private var tvApp: TextView? = null
    private var tvInfo: TextView? = null
    private var tvWarn: TextView? = null
    private var lastRun = 0L
    private var lastOfferTs = 0L
    private var shownKey = ""
    private var dismissedKey = ""
    private val seenPkgs = HashSet<String>()
    private val recentLogged = HashMap<String, Long>()

    private val goneR = Runnable { hideNow(); shownKey = ""; dismissedKey = "" }
    private val autoR = Runnable { hideNow() }

    private val heartbeatR = object : Runnable {
        override fun run() {
            if (Prefs.bool(this@OfferService, Prefs.ACTIVE, true) && Prefs.isLoggedIn(this@OfferService)) {
                LicenseManager.sendHeartbeat(this@OfferService, 60)
            }
            h.postDelayed(this, 60_000L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = pl
                ttsReady = true
            }
        }
        h.post(heartbeatR)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        try {
            if (!Prefs.bool(this, Prefs.ACTIVE, true)) { hideNow(); return }
            if (!LicenseManager.canUseOverlayNow(this)) { hideNow(); return }
            val now = System.currentTimeMillis()
            if (now - lastRun < 400) return
            lastRun = now
            scan()
        } catch (t: Throwable) { Log.e("NettoKurs", "event error", t) }
    }

    private fun scan() {
        var found: Offer? = null
        var foundTexts = ""
        for (w in windows) {
            val root = w.root ?: continue
            try {
                val pkg = root.packageName?.toString() ?: continue
                val app = Engine.detect(pkg)
                if (app == null) {
                    if ((pkg.contains("driver") || pkg.contains("taxi")) && seenPkgs.add(pkg)) {
                        Log.d("NettoKurs", "nieznany pakiet: $pkg")
                    }
                    continue
                }
                if (!Prefs.appOn(this, app)) continue
                val tx = ArrayList<String>(); Parser.texts(root, tx)
                Parser.parse(app, tx)?.let {
                    found = it
                    foundTexts = tx.joinToString(" ").lowercase(pl)
                    Log.d("NettoKurs", "$pkg ->$it")
                }
            } finally { root.recycle() }
        }
        val o = found ?: return
        h.removeCallbacks(goneR); h.postDelayed(goneR, 2500)
        val key = "${o.app}_${o.price}_${o.pickKm}_${o.tripKm}"
        if (key == dismissedKey || key == shownKey) return
        shownKey = key

        val nowMs = System.currentTimeMillis()
        val idleMin = if (lastOfferTs > 0L) ((nowMs - lastOfferTs) / 60_000L).toInt() else 0
        lastOfferTs = nowMs

        val r = Engine.evaluate(this, o)
        val matchedZone = Prefs.deadZoneWords(this).firstOrNull { foundTexts.contains(it) }
        val (effectiveLevel, smartTag) = applySmartThresholds(r, matchedZone, idleMin)

        // Deduplikacja zapisu (30 s cooldown dla identycznej oferty)
        val lastLogged = recentLogged[key] ?: 0L
        if (nowMs - lastLogged >= 30_000L) {
            recentLogged[key] = nowMs
            if (recentLogged.size > 50) {
                recentLogged.entries.removeAll { nowMs - it.value >= 30_000L }
            }

            Prefs.addStat(this, o.app, r.perKm)

            // Ciche zasilanie własnej mapy popytu w Supabase
            val grid = passiveGridLocation()
            LicenseManager.logDemand(
                this,
                o.app.label,
                grid?.first,
                grid?.second,
                matchedZone,
                o.price.toDouble(),
                r.km.toDouble(),
                o.pickKm.toDouble(),
                r.perKm.toDouble()
            )
        }

        show(o, r, effectiveLevel, smartTag)
        h.removeCallbacks(autoR); h.postDelayed(autoR, Prefs.hideSec(this).coerceIn(3, 60) * 1000L)
        if (effectiveLevel == Level.GREEN) alert()
        if (Prefs.ttsOn(this) && ttsReady) speakOffer(r, effectiveLevel)
    }

    private fun applySmartThresholds(r: Result, matchedZone: String?, idleMin: Int): Pair<Level, String> {
        if (!Prefs.smartThresholds(this) || r.warning.isNotEmpty()) return r.level to ""
        var delta = 0f
        val tags = ArrayList<String>()

        val cal = Calendar.getInstance()
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val isWeekday = dow in Calendar.MONDAY..Calendar.FRIDAY
        val isMonThu = dow in Calendar.MONDAY..Calendar.THURSDAY

        if (isMonThu && hour in 10..14) {
            delta -= 0.30f
            tags += "Dołek"
        } else if ((isWeekday && hour in 7..8) ||
            ((dow == Calendar.FRIDAY || dow == Calendar.SATURDAY) && hour >= 21) ||
            ((dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) && hour <= 3)
        ) {
            delta += 0.30f
            tags += "Szczyt"
        }

        if (matchedZone != null) {
            delta -= 0.35f
            tags += "WYJAZD (${matchedZone.uppercase(pl)})"
        }

        if (idleMin in 10..180) {
            delta -= if (idleMin >= 15) 0.35f else 0.20f
            tags += "Postój ${idleMin}m"
        }

        if (tags.isEmpty()) return r.level to ""

        val effGreen = (Prefs.green(this) + delta).coerceAtLeast(1.0f)
        val effOrange = (Prefs.orange(this) + delta).coerceAtLeast(0.8f)
        val level = when {
            r.perKm >= effGreen -> Level.GREEN
            r.perKm >= effOrange -> Level.ORANGE
            else -> Level.RED
        }
        return level to "⚡ ${tags.joinToString(" · ")}"
    }

    @Suppress("MissingPermission")
    private fun passiveGridLocation(): Pair<Double, Double>? {
        return try {
            val lm = getSystemService(LOCATION_SERVICE) as? LocationManager ?: return null
            val loc: Location = lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: return null
            // Siatka co 0.005 stopnia (~500m) — chroni prywatność i grupuje strefy popytu
            val latGrid = Math.round(loc.latitude * 200.0) / 200.0
            val lngGrid = Math.round(loc.longitude * 200.0) / 200.0
            latGrid to lngGrid
        } catch (_: Throwable) {
            null
        }
    }

    private fun speakOffer(r: Result, level: Level) {
        val zl = r.perKm.toInt()
        val gr = ((r.perKm - zl) * 100).toInt().coerceIn(0, 99)
        val verdict = when (level) {
            Level.GREEN -> "bierz"
            Level.ORANGE -> "średni"
            Level.RED -> "odpuść"
        }
        val text = if (r.warning.isNotEmpty()) "Uwaga strefa lub daleki dolot. $verdict"
                   else "$zl złote $gr za kilometr.$verdict"
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nk_offer")
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun ensureOverlay(): Boolean {
        if (box != null) return true
        val w = wm ?: return false
        val km = TextView(this).apply { setTextColor(Color.WHITE); textSize = 30f; setTypeface(typeface, Typeface.BOLD) }
        val hh = TextView(this).apply { setTextColor(Color.WHITE); textSize = 28f; setTypeface(typeface, Typeface.BOLD); setPadding(dp(14), 0, dp(8), 0) }
        val close = TextView(this).apply {
            text = "✕"; setTextColor(Color.WHITE); textSize = 22f; setPadding(dp(12), 0, dp(4), 0)
            setOnClickListener { dismissedKey = shownKey; hideNow() }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; addView(km); addView(hh); addView(close) }
        val app = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15f; setTypeface(typeface, Typeface.BOLD) }
        val info = TextView(this).apply { setTextColor(0xFFF2F2F2.toInt()); textSize = 13f }
        val warn = TextView(this).apply { setTextColor(0xFFFFEB3B.toInt()); textSize = 13f; setTypeface(typeface, Typeface.BOLD); visibility = View.GONE }
        val b = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(10), dp(12), dp(10))
            addView(row); addView(app); addView(info); addView(warn)
        }
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.START
        p.x = Prefs.int(this, Prefs.POS_X, dp(12)); p.y = Prefs.int(this, Prefs.POS_Y, dp(60))
        var dx = 0f; var dy = 0f; var sx = 0; var sy = 0
        b.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { dx = ev.rawX; dy = ev.rawY; sx = p.x; sy = p.y; true }
                MotionEvent.ACTION_MOVE -> {
                    p.x = sx + (ev.rawX - dx).toInt(); p.y = sy + (ev.rawY - dy).toInt()
                    try { w.updateViewLayout(b, p) } catch (_: Exception) {}
                    true
                }
                MotionEvent.ACTION_UP -> { Prefs.setInt(this, Prefs.POS_X, p.x); Prefs.setInt(this, Prefs.POS_Y, p.y); true }
                else -> false
            }
        }
        b.visibility = View.GONE
        return try {
            w.addView(b, p)
            box = b; tvKm = km; tvH = hh; tvApp = app; tvInfo = info; tvWarn = warn; true
        } catch (e: Exception) { Log.e("NettoKurs", "addView", e); false }
    }

    private fun fmtMin(m: Double): String {
        val t = m.toInt()
        return if (t >= 60) "${t / 60} h ${t % 60} min" else "$t min"
    }

    private fun show(o: Offer, r: Result, level: Level, smartTag: String) {
        if (!ensureOverlay()) return
        val color = when (level) {
            Level.GREEN -> 0xFF15803D.toInt()
            Level.ORANGE -> 0xFFD97706.toInt()
            Level.RED -> 0xFFB91C1C.toInt()
        }
        box?.background = GradientDrawable().apply { setColor(color); setStroke(dp(3), Color.WHITE); cornerRadius = dp(12).toFloat() }
        tvKm?.text = String.format(pl, "%.2f zł/km", r.perKm)
        tvH?.text = String.format(pl, "%.0f zł/h", r.perH)
        tvApp?.text = if (Prefs.isPro(this)) {
            String.format(pl, "%s · Na rękę: %.2f zł (po paliwie)", o.app.label, r.trueProfit)
        } else {
            String.format(pl, "%s · Netto: %.2f zł (FREE)", o.app.label, r.net)
        }
        tvInfo?.text = String.format(pl, "%.1f km · %s (dolot %.1f km)", r.km, fmtMin(r.min), o.pickKm)
        if (r.warning.isNotEmpty()) {
            tvWarn?.setTextColor(0xFFFFEB3B.toInt())
            tvWarn?.text = r.warning
            tvWarn?.visibility = View.VISIBLE
        } else if (smartTag.isNotEmpty()) {
            tvWarn?.setTextColor(0xFFE0F2FE.toInt())
            tvWarn?.text = smartTag
            tvWarn?.visibility = View.VISIBLE
        } else {
            tvWarn?.visibility = View.GONE
        }
        box?.visibility = View.VISIBLE
    }

    private fun hideNow() { box?.visibility = View.GONE }

    private fun alert() {
        try {
            if (Prefs.bool(this, Prefs.SOUND, true)) {
                val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
                tg.startTone(ToneGenerator.TONE_PROP_ACK, 150)
                h.postDelayed({ tg.release() }, 500)
            }
            if (Prefs.bool(this, Prefs.VIBRATE, true)) {
                @Suppress("DEPRECATION") val v = getSystemService(VIBRATOR_SERVICE) as? Vibrator
                if (Build.VERSION.SDK_INT >= 26) v?.vibrate(VibrationEffect.createOneShot(150, VibrationEffect.DEFAULT_AMPLITUDE))
                else @Suppress("DEPRECATION") v?.vibrate(150)
            }
        } catch (t: Throwable) { Log.e("NettoKurs", "alert", t) }
    }

    private fun removeOverlay() {
        h.removeCallbacksAndMessages(null)
        try { box?.let { wm?.removeView(it) } } catch (_: Exception) {}
        tts?.stop(); tts?.shutdown(); tts = null
        box = null; tvKm = null; tvH = null; tvApp = null; tvInfo = null; tvWarn = null
    }

    override fun onInterrupt() { hideNow() }
    override fun onUnbind(intent: android.content.Intent?): Boolean { removeOverlay(); return super.onUnbind(intent) }
    override fun onDestroy() { removeOverlay(); super.onDestroy() }
}
