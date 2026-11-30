package pl.nettokurs

import android.content.Context

enum class App(val label: String) { BOLT("BOLT"), UBER("UBER"), FREENOW("FREENOW") }
enum class Level { GREEN, ORANGE, RED }

data class Offer(
    val app: App,
    val price: Double,
    val pickKm: Double,
    val pickMin: Double,
    val tripKm: Double,
    val tripMin: Double,
    val rawText: String = ""
)

data class Result(
    val level: Level,
    val net: Double,          // po prowizji aplikacji (i floty w PRO)
    val trueProfit: Double,   // po paliwie i serwisie (PRO)
    val perKm: Double,
    val perH: Double,
    val km: Double,
    val min: Double,
    val warning: String = ""  // np. "⚠ STREFA" lub "⚠ DALEKI DOLOT"
)

object Engine {
    fun detect(pkg: String): App? {
        val p = pkg.lowercase()
        return when {
            p == "ee.mtakso.driver" || p.contains("bolt") -> App.BOLT
            p == "com.ubercab.driver" || p.contains("ubercab") -> App.UBER
            p.contains("freenow") || p.contains("free_now") || p.contains("mytaxi") || p.contains("hailo") -> App.FREENOW
            else -> null
        }
    }

    /** Kwota po prowizji aplikacji (i ewentualnym VAT 23%). */
    fun afterAppComm(c: Context, a: App, price: Double): Double {
        if (Prefs.showsNet(c, a)) return price
        var comm = Prefs.comm(c, a).toDouble()
        if (Prefs.vat(c)) comm *= 1.23
        return price * (1.0 - comm.coerceIn(0.0, 100.0) / 100.0)
    }

    fun evaluate(c: Context, o: Offer): Result {
        val pro = Prefs.isPro(c)
        var net = afterAppComm(c, o.app, o.price)
        if (pro) {
            val fleet = Prefs.fleetPct(c).toDouble().coerceIn(0.0, 50.0)
            net *= (1.0 - fleet / 100.0)
        }

        // Sprawdzenie czarnej listy stref (PRO) — dolicza pusty powrót
        var warning = ""
        var effectiveTripKm = o.tripKm
        if (pro && o.rawText.isNotEmpty()) {
            val low = o.rawText.lowercase()
            val hit = Prefs.blacklistWords(c).firstOrNull { low.contains(it) }
            if (hit != null) {
                warning = "⚠ STREFA ($hit) · pusty powrót"
                effectiveTripKm = o.tripKm * 1.8
            }
        }

        val km = (o.pickKm + effectiveTripKm).coerceAtLeast(0.1)
        var min = o.pickMin + o.tripMin
        if (min <= 0.0) min = (o.pickKm + o.tripKm).coerceAtLeast(0.1) / 30.0 * 60.0

        // Koszty własne auta w PRO (paliwo/LPG + amortyzacja/serwis)
        val costPerKm = if (pro) {
            (Prefs.fuelL100(c) / 100.0 * Prefs.fuelPrice(c)) + Prefs.maintKm(c)
        } else 0.0
        val trueProfit = net - (km * costPerKm)

        val baseForRate = if (pro) trueProfit else net
        val perKm = baseForRate / km
        val perH = baseForRate / (min / 60.0)

        var level = when {
            perKm >= Prefs.green(c) -> Level.GREEN
            perKm >= Prefs.orange(c) -> Level.ORANGE
            else -> Level.RED
        }

        // Filtr maksymalnego dolotu (PRO)
        val maxPick = Prefs.maxPickupKm(c)
        if (pro && maxPick > 0f && o.pickKm > maxPick) {
            level = Level.RED
            warning = if (warning.isEmpty()) "⚠ DALEKI DOLOT (${String.format("%.1f", o.pickKm)} km)" else warning
        }

        return Result(level, net, trueProfit, perKm, perH, o.pickKm + o.tripKm, min, warning)
    }
}
