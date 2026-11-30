package com.rakah.counter

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

enum class Prayer(val label: String, val rakahs: Int) {
    FAJR("الفجر", 2), DHUHR("الظهر", 4), ASR("العصر", 4), MAGHRIB("المغرب", 3), ISHA("العشاء", 4);

    fun next(): Prayer = entries[(ordinal + 1) % entries.size]
}

/**
 * Offline prayer-time calculation using the Diyanet (Turkey) method:
 * Fajr 18°, Isha 17°, standard Asr, plus Diyanet's minute adjustments.
 * Only used to guess which prayer is being prayed, so minute precision is plenty.
 */
object PrayerTimes {

    data class Times(
        val fajr: Double, val sunrise: Double, val dhuhr: Double,
        val asr: Double, val maghrib: Double, val isha: Double,
    )

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)
    private fun fix(a: Double, b: Double): Double { val r = a - b * floor(a / b); return if (r < 0) r + b else r }

    fun compute(lat: Double, lng: Double, cal: Calendar = Calendar.getInstance()): Times {
        val tz = TimeZone.getDefault().getOffset(cal.timeInMillis) / 3_600_000.0

        val noon = cal.clone() as Calendar
        noon.set(Calendar.HOUR_OF_DAY, 12); noon.set(Calendar.MINUTE, 0)
        noon.set(Calendar.SECOND, 0); noon.set(Calendar.MILLISECOND, 0)
        val jd = noon.timeInMillis / 86_400_000.0 + 2440587.5

        val d = jd - 2451545.0
        val g = fix(357.529 + 0.98560028 * d, 360.0)
        val q = fix(280.459 + 0.98564736 * d, 360.0)
        val l = fix(q + 1.915 * sin(rad(g)) + 0.020 * sin(rad(2 * g)), 360.0)
        val e = 23.439 - 0.00000036 * d
        val ra = fix(deg(atan2(cos(rad(e)) * sin(rad(l)), cos(rad(l)))) / 15.0, 24.0)
        val eqt = q / 15.0 - ra
        val decl = deg(asin(sin(rad(e)) * sin(rad(l))))

        val dhuhr = fix(12 - eqt, 24.0) + tz - lng / 15.0

        // Hours between solar noon and the sun reaching `angle` degrees below the horizon.
        fun t(angle: Double): Double {
            val x = (-sin(rad(angle)) - sin(rad(decl)) * sin(rad(lat))) / (cos(rad(decl)) * cos(rad(lat)))
            return deg(acos(x.coerceIn(-1.0, 1.0))) / 15.0
        }

        val asrAngle = -deg(atan(1.0 / (1.0 + tan(rad(abs(lat - decl))))))
        val min = 1 / 60.0
        return Times(
            fajr = dhuhr - t(18.0),
            sunrise = dhuhr - t(0.833) - 7 * min,
            dhuhr = dhuhr + 5 * min,
            asr = dhuhr + t(asrAngle) + 4 * min,
            maghrib = dhuhr + t(0.833) + 7 * min,
            isha = dhuhr + t(17.0),
        )
    }

    /** The fard prayer most likely being prayed right now. */
    fun guess(lat: Double, lng: Double, cal: Calendar = Calendar.getInstance()): Prayer {
        val t = compute(lat, lng, cal)
        val now = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60.0
        return when {
            now < t.fajr -> Prayer.ISHA
            now < t.dhuhr -> Prayer.FAJR
            now < t.asr -> Prayer.DHUHR
            now < t.maghrib -> Prayer.ASR
            now < t.isha -> Prayer.MAGHRIB
            else -> Prayer.ISHA
        }
    }
}
