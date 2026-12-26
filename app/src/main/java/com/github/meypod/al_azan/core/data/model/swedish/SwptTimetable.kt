package com.github.meypod.al_azan.core.data.model.swedish

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.zip.CRC32
import kotlin.time.Instant

/** Raw prayer times for a single day as minutes since midnight in fixed CET (UTC+1). */
data class SwptDayMinutes(
    val fajr: Int,
    val sunrise: Int,
    val dhuhr: Int,
    val asr: Int,
    val maghrib: Int,
    val isha: Int,
)

/** Local Swedish wall-clock prayer times (Europe/Stockholm) for a specific Gregorian date. */
data class SwedishPrayerLocalTimes(
    val fajr: LocalTime,
    val sunrise: LocalTime,
    val dhuhr: LocalTime,
    val asr: LocalTime,
    val maghrib: LocalTime,
    val isha: LocalTime,
)

/** Exact prayer instants for a specific Gregorian date in Europe/Stockholm. */
data class SwedishPrayerInstants(
    val fajr: Instant,
    val sunrise: Instant,
    val dhuhr: Instant,
    val asr: Instant,
    val maghrib: Instant,
    val isha: Instant,
)

/**
 * Perennial 366-day Swedish prayer timetable parsed from the SWPT v2 binary format.
 *
 * All prayer entries are stored as minutes since midnight in fixed CET (UTC+1) so one file works
 * for every year, including leap years (February always occupies 29 slots).
 */
class SwptTimetable private constructor(
    val utcOffsetMinutes: Int,
    val dayCount: Int,
    val flags: Int,
    private val records: IntArray,
) {
    val applyDst: Boolean
        get() = (flags and FLAG_APPLY_DST) != 0

    val includesFeb29: Boolean
        get() = (flags and FLAG_INCLUDES_FEB_29) != 0

    /** Returns raw minutes since midnight CET for [date] in O(1). */
    fun dayMinutes(date: LocalDate): SwptDayMinutes {
        val base = dayIndex(date) * PRAYERS_PER_DAY
        return SwptDayMinutes(
            fajr = records[base],
            sunrise = records[base + 1],
            dhuhr = records[base + 2],
            asr = records[base + 3],
            maghrib = records[base + 4],
            isha = records[base + 5],
        )
    }

    /** Returns local Swedish wall-clock times (Europe/Stockholm) for [date]. */
    fun localTimes(date: LocalDate): SwedishPrayerLocalTimes {
        val raw = dayMinutes(date)
        return SwedishPrayerLocalTimes(
            fajr = cetMinutesToLocalTime(date, raw.fajr, utcOffsetMinutes, applyDst),
            sunrise = cetMinutesToLocalTime(date, raw.sunrise, utcOffsetMinutes, applyDst),
            dhuhr = cetMinutesToLocalTime(date, raw.dhuhr, utcOffsetMinutes, applyDst),
            asr = cetMinutesToLocalTime(date, raw.asr, utcOffsetMinutes, applyDst),
            maghrib = cetMinutesToLocalTime(date, raw.maghrib, utcOffsetMinutes, applyDst),
            isha = cetMinutesToLocalTime(date, raw.isha, utcOffsetMinutes, applyDst),
        )
    }

    /**
     * Returns exact prayer [Instant]s for [date] in Europe/Stockholm.
     *
     * If a late-night summer prayer (such as Isha in northern Sweden) wraps past 00:00 in fixed
     * CET (so its minutes value is smaller than the preceding prayer's), it is anchored to
     * `date + 1 day` so all 6 instants remain strictly chronological.
     */
    fun prayerInstants(date: LocalDate): SwedishPrayerInstants {
        val raw = dayMinutes(date)
        var currentDate = date
        var prevMinutes = raw.fajr
        fun nextInstant(minutes: Int): Instant {
            if (minutes < prevMinutes) {
                currentDate = currentDate.plusDays(1)
            }
            prevMinutes = minutes
            return cetMinutesToInstant(currentDate, minutes, utcOffsetMinutes, applyDst)
        }
        return SwedishPrayerInstants(
            fajr = cetMinutesToInstant(currentDate, raw.fajr, utcOffsetMinutes, applyDst),
            sunrise = nextInstant(raw.sunrise),
            dhuhr = nextInstant(raw.dhuhr),
            asr = nextInstant(raw.asr),
            maghrib = nextInstant(raw.maghrib),
            isha = nextInstant(raw.isha),
        )
    }

    companion object {
        const val VERSION = 2
        const val SCOPE_FULL_YEAR = 0
        const val FULL_YEAR_DAYS = 366
        const val PRAYERS_PER_DAY = 6
        const val HEADER_SIZE = 16
        const val RECORD_SIZE = PRAYERS_PER_DAY * 2
        const val EXPECTED_SIZE = HEADER_SIZE + FULL_YEAR_DAYS * RECORD_SIZE // 4,408 bytes

        const val FLAG_APPLY_DST = 0x0001
        const val FLAG_INCLUDES_FEB_29 = 0x0002

        val EUROPE_STOCKHOLM: ZoneId = ZoneId.of("Europe/Stockholm")
        val MONTH_OFFSETS: IntArray = intArrayOf(0, 31, 60, 91, 121, 152, 182, 213, 244, 274, 305, 335)

        private val MAGIC_BYTES = byteArrayOf(
            'S'.code.toByte(),
            'W'.code.toByte(),
            'P'.code.toByte(),
            'T'.code.toByte(),
        )

        /**
         * Leap-safe O(1) day index into the 366-day perennial table where February always occupies
         * 29 slots (Feb 29 = 59, Mar 1 = 60, Dec 31 = 365).
         */
        fun dayIndex(date: LocalDate): Int = MONTH_OFFSETS[date.monthValue - 1] + (date.dayOfMonth - 1)

        /**
         * Converts fixed CET (UTC+1) minutes on [date] to a [ZonedDateTime] in Europe/Stockholm,
         * automatically handling CEST (+1 hour in summer) and exact DST transition Sundays.
         */
        fun cetMinutesToSwedishZonedDateTime(
            date: LocalDate,
            minutes: Int,
            utcOffsetMinutes: Int = 60,
            applyDst: Boolean = true,
        ): ZonedDateTime {
            require(minutes in 0 until 1440) { "Minutes out of range: $minutes" }
            val localDateTime = date.atTime(minutes / 60, minutes % 60)
            if (!applyDst) {
                return localDateTime.atZone(EUROPE_STOCKHOLM)
            }
            val cetOffset = ZoneOffset.ofTotalSeconds(utcOffsetMinutes * 60)
            return localDateTime
                .atOffset(cetOffset)
                .atZoneSameInstant(EUROPE_STOCKHOLM)
        }

        /** Converts fixed CET minutes on [date] to exact local Swedish wall-clock [LocalTime]. */
        fun cetMinutesToLocalTime(
            date: LocalDate,
            minutes: Int,
            utcOffsetMinutes: Int = 60,
            applyDst: Boolean = true,
        ): LocalTime = cetMinutesToSwedishZonedDateTime(date, minutes, utcOffsetMinutes, applyDst).toLocalTime()

        /** Converts fixed CET minutes on [date] to an exact [kotlin.time.Instant]. */
        fun cetMinutesToInstant(
            date: LocalDate,
            minutes: Int,
            utcOffsetMinutes: Int = 60,
            applyDst: Boolean = true,
        ): Instant {
            val zdt = cetMinutesToSwedishZonedDateTime(date, minutes, utcOffsetMinutes, applyDst)
            return Instant.fromEpochMilliseconds(zdt.toInstant().toEpochMilli())
        }

        /**
         * Parses and validates an SWPT v2 binary payload.
         *
         * @throws IllegalArgumentException if magic, version, scope, dayCount, length, CRC-32, or
         *   payload minute values fail validation.
         */
        fun parse(bytes: ByteArray): SwptTimetable {
            if (bytes.size != EXPECTED_SIZE) {
                throw IllegalArgumentException(
                    "Invalid SWPT v2 length: expected $EXPECTED_SIZE bytes, got ${bytes.size}",
                )
            }
            for (i in MAGIC_BYTES.indices) {
                if (bytes[i] != MAGIC_BYTES[i]) {
                    throw IllegalArgumentException("Invalid SWPT magic header")
                }
            }

            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val version = buffer.get(4).toInt() and 0xFF
            if (version != VERSION) {
                throw IllegalArgumentException("Unsupported SWPT version: expected $VERSION, got $version")
            }

            val scope = buffer.get(5).toInt() and 0xFF
            if (scope != SCOPE_FULL_YEAR) {
                throw IllegalArgumentException("Unsupported SWPT scope: expected $SCOPE_FULL_YEAR, got $scope")
            }

            val utcOffsetMinutes = buffer.getShort(6).toInt()
            val dayCount = buffer.getShort(8).toInt() and 0xFFFF
            if (dayCount != FULL_YEAR_DAYS) {
                throw IllegalArgumentException("Invalid SWPT dayCount: expected $FULL_YEAR_DAYS, got $dayCount")
            }

            val flags = buffer.getShort(10).toInt() and 0xFFFF
            val expectedCrc = buffer.getInt(12).toLong() and 0xFFFF_FFFFL

            val crc32 = CRC32()
            crc32.update(bytes, HEADER_SIZE, bytes.size - HEADER_SIZE)
            if (crc32.value != expectedCrc) {
                throw IllegalArgumentException(
                    "SWPT CRC-32 mismatch: expected 0x${expectedCrc.toString(16)}, computed 0x${crc32.value.toString(16)}",
                )
            }

            val records = IntArray(FULL_YEAR_DAYS * PRAYERS_PER_DAY)
            var offset = HEADER_SIZE
            for (i in records.indices) {
                val minutes = buffer.getShort(offset).toInt() and 0xFFFF
                if (minutes >= 1440) {
                    throw IllegalArgumentException("Invalid prayer minute value $minutes at record index $i")
                }
                records[i] = minutes
                offset += 2
            }

            return SwptTimetable(
                utcOffsetMinutes = utcOffsetMinutes,
                dayCount = dayCount,
                flags = flags,
                records = records,
            )
        }
    }
}
