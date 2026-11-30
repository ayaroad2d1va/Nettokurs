package pl.nettokurs

import android.view.accessibility.AccessibilityNodeInfo

object Parser {
    class Rule(val accept: List<String>, val pickupHint: Regex)

    private val BOLT = Rule(
        listOf("zaakceptuj", "akceptuj", "accept"),
        Regex("(?i)^.{0,18}(dojazd|do klienta|odbiór|away|pickup)")
    )
    private val UBER = Rule(
        listOf("akceptuj", "zaakceptuj", "przyjmij", "accept"),
        Regex("(?i)^.{0,18}(od ciebie|stąd|away|dojazd|odbiór)")
    )
    private val FREENOW = Rule(
        listOf("akceptuj", "przyjmij", "zaakceptuj", "accept"),
        Regex("(?i)^.{0,18}(do klienta|dojazd|odbiór|od ciebie|away)")
    )
    fun rule(a: App) = when (a) { App.BOLT -> BOLT; App.UBER -> UBER; App.FREENOW -> FREENOW }

    private val PRICE = Regex("""(?:(\d{1,4}(?:[.,]\d{1,2})?)\s*(?:zł|PLN)|(?:zł|PLN)\s*(\d{1,4}(?:[.,]\d{1,2})?))(?!\s*/)""", RegexOption.IGNORE_CASE)
    private val DIST = Regex("""(\d{1,3}(?:[.,]\d{1,2})?)\s*(km|m)(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
    private val TIME = Regex("""(?:(\d{1,2})\s*(?:h|godz\.?)\s*)?(\d{1,3})\s*min|(\d{1,2})\s*(?:h|godz\.?)(?![\p{L}])""", RegexOption.IGNORE_CASE)

    fun texts(n: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int = 0) {
        if (n == null || depth > 40 || out.size > 600) return
        n.text?.let { out += it.toString() }
        n.contentDescription?.let { out += it.toString() }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            try { texts(c, out, depth + 1) } finally { c.recycle() }
        }
    }

    private fun num(s: String) = s.replace(',', '.').toDouble()
    private class V(val v: Double, val end: Int)

    private fun pick(vals: List<V>, s: String, hint: Regex): Pair<Double, Double> {
        if (vals.isEmpty()) return 0.0 to 0.0
        if (vals.size == 1) return 0.0 to vals[0].v
        val idx = vals.indexOfFirst { hint.containsMatchIn(s.substring(it.end, minOf(s.length, it.end + 24))) }
        if (idx >= 0) return vals[idx].v to vals.filterIndexed { i, _ -> i != idx }.first().v
        return vals[0].v to vals[1].v
    }

    fun parse(app: App, t: List<String>): Offer? = try {
        val r = rule(app)
        val s = t.joinToString(" | ")
        val low = s.lowercase()
        if (r.accept.none { low.contains(it) }) null else {
            val pm = PRICE.find(s)
            val price = pm?.let { num(it.groupValues[1].ifEmpty { it.groupValues[2] }) } ?: 0.0
            val dists = DIST.findAll(s).map { m ->
                val v = num(m.groupValues[1]); V(if (m.groupValues[2].equals("m", true)) v / 1000.0 else v, m.range.last + 1)
            }.toList()
            val times = TIME.findAll(s).map { m ->
                val h = (m.groupValues[1].ifEmpty { m.groupValues[3] }).toIntOrNull() ?: 0
                V(h * 60.0 + (m.groupValues[2].toIntOrNull() ?: 0), m.range.last + 1)
            }.toList()
            if (price <= 0.0 || dists.isEmpty()) null else {
                val (pk, tk) = pick(dists, s, r.pickupHint)
                val (pm2, tm) = pick(times, s, r.pickupHint)
                Offer(app, price, pk, pm2, tk, tm, s)
            }
        }
    } catch (e: Exception) { null }
}
