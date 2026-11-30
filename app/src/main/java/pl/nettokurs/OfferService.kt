package pl.nettokurs

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
    private var shownKey = ""
    private var dismissedKey = ""
    private val seenPkgs = HashSet<String>()

    private val goneR = Runnable { hideNow(); shownKey = ""; dismissedKey = "" }
    private val autoR = Runnable { hideNow() }

    // Co 60 sekund raportuje aktywne użycie do Supabase (licznik 2h dla FREE + sprawdzanie bana/licencji)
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
                Parser.parse(app, tx)?.let { found = it; Log.d("NettoKurs", "$pkg -> $it") }
            } finally { root.recycle() }
        }
        val o = found ?: return
        h.removeCallbacks(goneR); h.postDelayed(goneR, 2500)
        val key = "${o.app}_${o.price}_${o.pickKm}_${o.tripKm}"
        if (key == dismissedKey || key == shownKey) return
        shownKey = key
        val r = Engine.evaluate(this, o)
        Prefs.addStat(this, o.app, r.perKm)
        show(o, r)
        h.removeCallbacks(autoR); h.postDelayed(autoR, Prefs.hideSec(this).coerceIn(3, 60) * 1000L)
        if (r.level == Level.GREEN) alert()
        if (Prefs.ttsOn(this) && ttsReady) speakOffer(r)
    }

    private fun speakOffer(r: Result) {
        val zl = r.perKm.toInt()
        val gr = ((r.perKm - zl) * 100).toInt().coerceIn(0, 99)
        val verdict = when (r.level) {
            Level.GREEN -> "bierz"
            Level.ORANGE -> "średni"
            Level.RED -> "odpuść"
        }
        val text = if (r.warning.isNotEmpty()) "Uwaga strefa lub daleki dolot. $verdict"
                   else "$zl złote $gr za kilometr. $verdict"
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

    private fun show(o: Offer, r: Result) {
        if (!ensureOverlay()) return
        val color = when (r.level) {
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
            tvWarn?.text = r.warning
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
