package com.headunit.launcher

import org.json.JSONArray
import org.json.JSONObject

/**
 * Car care (1.0.1049): trip summaries, oil changes, fuel consumption and maintenance reminders.
 * Everything is kept in SharedPreferences (through [Prefs]); no network, no paid service.
 *
 * All calculations are exact: distances come from odometer readings the user types in, litres are
 * amount paid divided by price per litre, and km/l is shown with one decimal. Nothing is rounded
 * away before the final display, so the figures never drift.
 */
object CarCare {

    /** One finished trip: when it ended, how long it took, how far it went, how fast it went. */
    data class TripSummary(val atMs: Long, val durMin: Int, val distKm: Double, val maxKmh: Double, val dest: String)

    /** One fill-up: when, the odometer then, what was paid, and the price per litre that day. */
    data class FillUp(val t: Long, val odoKm: Double, val paid: Double, val pricePerL: Double) {
        /** Litres this fill-up put in the tank (exact: paid divided by price). */
        val liters: Double get() = if (pricePerL > 0) paid / pricePerL else 0.0
    }

    /** One maintenance item: its service interval and the odometer reading it was last done at. */
    data class MaintItem(val id: String, val name: String, val intervalKm: Int, val lastOdoKm: Double)

    // ------------------------------------------------------------------ last trip

    fun saveLastTrip(prefs: Prefs, s: TripSummary) {
        prefs.put(PreferenceKeys.CAR_LAST_TRIP, JSONObject()
            .put("t", s.atMs).put("m", s.durMin).put("d", s.distKm).put("v", s.maxKmh).put("to", s.dest).toString())
    }

    fun lastTrip(prefs: Prefs): TripSummary? {
        val s = prefs.s(PreferenceKeys.CAR_LAST_TRIP, "")
        if (s.isBlank()) return null
        return try {
            val o = JSONObject(s)
            TripSummary(o.getLong("t"), o.getInt("m"), o.getDouble("d"), o.getDouble("v"), o.optString("to"))
        } catch (e: Exception) { null }
    }

    // ------------------------------------------------------------------ odometer

    /** The latest odometer reading the user has entered (km). 0 = not known yet. */
    fun odometerKm(prefs: Prefs): Double = prefs.s(PreferenceKeys.CAR_ODO, "").toDoubleOrNull() ?: 0.0

    fun setOdometer(prefs: Prefs, odoKm: Double) {
        if (odoKm > 0) prefs.put(PreferenceKeys.CAR_ODO, odoKm.toString())
    }

    // ------------------------------------------------------------------ oil

    fun oilIntervalKm(prefs: Prefs): Int = prefs.s(PreferenceKeys.CAR_OIL_INTERVAL, "").toIntOrNull() ?: 5000

    fun oilOdoKm(prefs: Prefs): Double = prefs.s(PreferenceKeys.CAR_OIL_ODO, "").toDoubleOrNull() ?: 0.0

    /** Kilometres left until the next oil change, or null when the oil change has not been set up yet. */
    fun oilRemainingKm(prefs: Prefs): Long? {
        val oilOdo = oilOdoKm(prefs)
        val odo = odometerKm(prefs)
        if (oilOdo <= 0 || odo <= 0) return null
        return (oilIntervalKm(prefs) - (odo - oilOdo)).toLong()
    }

    /** Record an oil change at this odometer reading (and remember the interval used). */
    fun recordOilChange(prefs: Prefs, odoKm: Double, intervalKm: Int) {
        prefs.put(PreferenceKeys.CAR_OIL_INTERVAL, intervalKm.coerceIn(1000, 20000).toString())
        prefs.put(PreferenceKeys.CAR_OIL_ODO, odoKm.toString())
        prefs.put(PreferenceKeys.CAR_OIL_AT, System.currentTimeMillis().toString())
        setOdometer(prefs, odoKm)
    }

    // ------------------------------------------------------------------ fuel log

    fun fuelLog(prefs: Prefs): List<FillUp> {
        val s = prefs.s(PreferenceKeys.CAR_FUEL_LOG, "")
        if (s.isBlank()) return emptyList()
        return try {
            val a = JSONArray(s)
            (0 until a.length()).mapNotNull {
                try {
                    val o = a.getJSONObject(it)
                    FillUp(o.getLong("t"), o.getDouble("o"), o.getDouble("p"), o.getDouble("r"))
                } catch (e: Exception) { null }
            }
        } catch (e: Exception) { emptyList() }
    }

    /**
     * Add a fill-up. The odometer must be further on than the last fill-up's, and the price per
     * litre must be above zero; anything else is refused (returns false) so a mistyped reading
     * can never corrupt the consumption figures.
     */
    fun addFillUp(prefs: Prefs, f: FillUp): Boolean {
        if (f.odoKm <= 0 || f.paid <= 0 || f.pricePerL <= 0) return false
        val log = fuelLog(prefs)
        if (log.isNotEmpty() && f.odoKm <= log.first().odoKm) return false
        val a = JSONArray()
        (listOf(f) + log).take(100).forEach {
            a.put(JSONObject().put("t", it.t).put("o", it.odoKm).put("p", it.paid).put("r", it.pricePerL))
        }
        prefs.put(PreferenceKeys.CAR_FUEL_LOG, a.toString())
        setOdometer(prefs, f.odoKm)
        return true
    }

    fun clearFuelLog(prefs: Prefs) = prefs.put(PreferenceKeys.CAR_FUEL_LOG, "")

    /**
     * Consumption from the latest two fill-ups (fill-to-fill: the litres of the newest fill-up
     * are what was used over the distance since the one before). Null when there are not two
     * usable fill-ups yet.
     */
    fun latestKmPerL(log: List<FillUp>): Double? {
        if (log.size < 2) return null
        val newer = log[0]; val older = log[1]
        val dist = newer.odoKm - older.odoKm
        val liters = newer.liters
        if (dist <= 0 || liters <= 0) return null
        return dist / liters
    }

    /** Average consumption over every fill-to-fill pair in the log. Null when none is usable. */
    fun avgKmPerL(log: List<FillUp>): Double? {
        var dist = 0.0; var liters = 0.0
        for (i in 0 until log.size - 1) {
            val d = log[i].odoKm - log[i + 1].odoKm
            val l = log[i].liters
            if (d > 0 && l > 0) { dist += d; liters += l }
        }
        if (dist <= 0 || liters <= 0) return null
        return dist / liters
    }

    /** One decimal, exact (never rounded to a whole number). */
    fun fmtKmPerL(v: Double): String = String.format(java.util.Locale.US, "%.1f", v)

    /** An odometer reading: whole when it is whole, one decimal otherwise. */
    fun fmtOdo(v: Double): String = if (v == kotlin.math.floor(v)) v.toLong().toString() else String.format(java.util.Locale.US, "%.1f", v)

    /** Litres with two decimals (what a fill-up really is). */
    fun fmtLitres(v: Double): String = String.format(java.util.Locale.US, "%.2f", v)

    // ------------------------------------------------------------------ maintenance

    private data class MaintDef(val id: String, val name: String, val defaultInterval: Int)

    private val MAINT_DEFS = listOf(
        MaintDef("oil", "Engine oil", 5000),
        MaintDef("air", "Air filter", 10000),
        MaintDef("plugs", "Spark plugs", 20000),
        MaintDef("brakes", "Brake pads", 15000),
    )

    private fun maintOverrides(prefs: Prefs): JSONObject {
        return try { JSONObject(prefs.s(PreferenceKeys.CAR_MAINT, "")) } catch (e: Exception) { JSONObject() }
    }

    fun maintItems(prefs: Prefs): List<MaintItem> {
        val ov = maintOverrides(prefs)
        return MAINT_DEFS.map { d ->
            val o = ov.optJSONObject(d.id)
            val interval = o?.optInt("i", d.defaultInterval) ?: d.defaultInterval
            // (the oil item follows the oil counter's own baseline, so changing the oil resets both)
            val last = if (d.id == "oil") oilOdoKm(prefs) else o?.optDouble("l", 0.0) ?: 0.0
            MaintItem(d.id, d.name, interval, last)
        }
    }

    /** Change an item's interval and/or the odometer reading it was last done at. */
    fun setMaint(prefs: Prefs, id: String, intervalKm: Int, lastOdoKm: Double) {
        if (id == "oil") {
            // (the oil change itself is recorded through recordOilChange, which keeps both in step)
            prefs.put(PreferenceKeys.CAR_OIL_INTERVAL, intervalKm.coerceIn(1000, 20000).toString())
            return
        }
        val ov = maintOverrides(prefs)
        ov.put(id, JSONObject().put("i", intervalKm.coerceIn(1000, 100000)).put("l", lastOdoKm))
        prefs.put(PreferenceKeys.CAR_MAINT, ov.toString())
    }

    /** Kilometres left before this item is due, or null when the odometer is not known yet. */
    fun maintRemainingKm(item: MaintItem, odoKm: Double): Long? {
        if (odoKm <= 0 || item.lastOdoKm <= 0) return null
        return (item.intervalKm - (odoKm - item.lastOdoKm)).toLong()
    }

    /** Due within 500 km counts as due soon (the user asked for the warning at 500 km). */
    fun isDueSoon(remainingKm: Long?): Boolean = remainingKm != null && remainingKm <= 500
}
