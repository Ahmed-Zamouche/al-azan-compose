package com.github.meypod.al_azan.core.domain.usecase

import com.github.meypod.al_azan.core.data.model.swedish.SwptTimetable
import com.github.meypod.al_azan.core.data.network.SwedishDownloader
import com.github.meypod.al_azan.core.domain.model.adhan.ShariaTimes
import com.github.meypod.al_azan.core.domain.util.toLocalDate
import java.time.LocalDate
import kotlin.time.Instant

object IfisTimesOverride {
    fun applyOverride(shariaTimes: ShariaTimes, swedishCityId: String, instant: Instant): ShariaTimes {
        return try {
            val timetable = SwedishDownloader.getTimetableSync(swedishCityId)
                ?: return shariaTimes
            applyOverride(shariaTimes, timetable, instant)
        } catch (_: Exception) {
            // If Swedish timetable data is missing or invalid, fall back silently to mathematical times.
            shariaTimes
        }
    }

    fun applyOverride(shariaTimes: ShariaTimes, timetable: SwptTimetable, instant: Instant): ShariaTimes {
        val localDate = instant.toLocalDate()
        @Suppress("DEPRECATION")
        val todayDate = LocalDate.of(localDate.year, localDate.monthNumber, localDate.dayOfMonth)
        return applyOverride(shariaTimes, timetable, todayDate)
    }

    fun applyOverride(shariaTimes: ShariaTimes, timetable: SwptTimetable, date: LocalDate): ShariaTimes {
        val todayTimes = timetable.prayerInstants(date)
        val tomorrowTimes = timetable.prayerInstants(date.plusDays(1))

        val nightDuration = tomorrowTimes.fajr - todayTimes.maghrib
        val rawMidnight = todayTimes.maghrib + (nightDuration / 2)
        val rawTahajjud = todayTimes.maghrib + (nightDuration * 2 / 3)

        // Sunset, Midnight, and Tahajjud are hidden in the UI when a Swedish city is active, but
        // keep ShariaTimes timestamps strictly non-decreasing even during high-latitude summer
        // taqdir nights where IFIS Isha falls past the Maghrib->Fajr midpoint.
        val postIshaWindow = (tomorrowTimes.fajr - todayTimes.isha).coerceAtLeast(kotlin.time.Duration.ZERO)
        val ifisMidnight = if (rawMidnight >= todayTimes.isha) {
            rawMidnight
        } else {
            todayTimes.isha + (postIshaWindow / 2)
        }
        val ifisTahajjud = if (rawTahajjud >= ifisMidnight) {
            rawTahajjud
        } else {
            todayTimes.isha + (postIshaWindow * 2 / 3)
        }

        return shariaTimes.copy(
            fajr = todayTimes.fajr,
            sunrise = todayTimes.sunrise,
            dhuhr = todayTimes.dhuhr,
            asr = todayTimes.asr,
            sunset = todayTimes.maghrib,
            maghrib = todayTimes.maghrib,
            isha = todayTimes.isha,
            midnight = ifisMidnight,
            tahajjud = ifisTahajjud,
        )
    }
}
