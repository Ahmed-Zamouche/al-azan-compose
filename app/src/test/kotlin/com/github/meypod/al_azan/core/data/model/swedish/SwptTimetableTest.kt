package com.github.meypod.al_azan.core.data.model.swedish

import com.github.meypod.al_azan.core.domain.model.adhan.ShariaTimes
import com.github.meypod.al_azan.core.domain.usecase.IfisTimesOverride
import io.github.meypod.adhan_kotlin.data.DateComponents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDate
import java.time.LocalTime
import java.util.zip.CRC32
import kotlin.time.Instant

class SwptTimetableTest {

    @Test
    fun parseValidSwptV2PayloadAndReadRecords() {
        val records = Array(SwptTimetable.FULL_YEAR_DAYS) { dayIdx ->
            intArrayOf(
                240 + (dayIdx % 60), // fajr
                360 + (dayIdx % 60), // sunrise
                720,                 // dhuhr (12:00 CET)
                900,                 // asr (15:00 CET)
                1080,                // maghrib (18:00 CET)
                1200,                // isha (20:00 CET)
            )
        }
        val bytes = buildSwptV2(records)
        assertEquals(4408, bytes.size)

        val timetable = SwptTimetable.parse(bytes)

        assertEquals(60, timetable.utcOffsetMinutes)
        assertEquals(366, timetable.dayCount)
        assertEquals(0x0003, timetable.flags)
        assertTrue(timetable.applyDst)
        assertTrue(timetable.includesFeb29)

        val jan1 = timetable.dayMinutes(LocalDate.of(2026, 1, 1))
        assertEquals(SwptDayMinutes(240, 360, 720, 900, 1080, 1200), jan1)

        val dec31 = timetable.dayMinutes(LocalDate.of(2026, 12, 31))
        assertEquals(240 + (365 % 60), dec31.fajr)
    }

    @Test
    fun parseRejectsCorruptPayloadBytesViaCrc32() {
        val bytes = buildUniformSwptV2()
        // Flip a single bit in the payload (byte 100)
        bytes[100] = (bytes[100].toInt() xor 0x01).toByte()

        val error = assertThrows(IllegalArgumentException::class.java) {
            SwptTimetable.parse(bytes)
        }
        assertTrue(error.message.orEmpty().contains("CRC-32"))
    }

    @Test
    fun parseRejectsCorruptCrcHeader() {
        val bytes = buildUniformSwptV2()
        bytes[12] = (bytes[12].toInt() xor 0xFF).toByte()

        assertThrows(IllegalArgumentException::class.java) {
            SwptTimetable.parse(bytes)
        }
    }

    @Test
    fun parseRejectsInvalidMagicVersionScopeDayCountAndLength() {
        // Invalid magic
        val badMagic = buildUniformSwptV2().also { it[0] = 'X'.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) { SwptTimetable.parse(badMagic) }

        // Invalid version
        val badVersion = buildUniformSwptV2(version = 1)
        assertThrows(IllegalArgumentException::class.java) { SwptTimetable.parse(badVersion) }

        // Invalid scope
        val badScope = buildUniformSwptV2(scope = 1)
        assertThrows(IllegalArgumentException::class.java) { SwptTimetable.parse(badScope) }

        // Invalid dayCount
        val badDayCount = buildUniformSwptV2(dayCount = 365)
        assertThrows(IllegalArgumentException::class.java) { SwptTimetable.parse(badDayCount) }

        // Truncated length
        val truncated = buildUniformSwptV2().copyOf(4407)
        assertThrows(IllegalArgumentException::class.java) { SwptTimetable.parse(truncated) }

        // Oversized length
        val oversized = buildUniformSwptV2().copyOf(4409)
        assertThrows(IllegalArgumentException::class.java) { SwptTimetable.parse(oversized) }
    }

    @Test
    fun parseRejectsOutOfRangeMinutesEvenWithValidCrc() {
        val records = Array(SwptTimetable.FULL_YEAR_DAYS) {
            intArrayOf(300, 420, 720, 900, 1080, 1200)
        }
        records[10][5] = 1440 // 24:00 is invalid
        val bytes = buildSwptV2(records)

        assertThrows(IllegalArgumentException::class.java) {
            SwptTimetable.parse(bytes)
        }
    }

    @Test
    fun feb29AndLeapSafe366DayIndexing() {
        assertEquals(0, SwptTimetable.dayIndex(LocalDate.of(2024, 1, 1)))
        assertEquals(0, SwptTimetable.dayIndex(LocalDate.of(2026, 1, 1)))
        assertEquals(58, SwptTimetable.dayIndex(LocalDate.of(2024, 2, 28)))
        assertEquals(58, SwptTimetable.dayIndex(LocalDate.of(2026, 2, 28)))
        assertEquals(59, SwptTimetable.dayIndex(LocalDate.of(2024, 2, 29)))
        assertEquals(59, SwptTimetable.dayIndex(LocalDate.of(2028, 2, 29)))
        // March 1 must map to slot 60 in BOTH leap and non-leap years
        assertEquals(60, SwptTimetable.dayIndex(LocalDate.of(2024, 3, 1)))
        assertEquals(60, SwptTimetable.dayIndex(LocalDate.of(2026, 3, 1)))
        // Dec 31 must map to slot 365 in BOTH leap and non-leap years
        assertEquals(365, SwptTimetable.dayIndex(LocalDate.of(2024, 12, 31)))
        assertEquals(365, SwptTimetable.dayIndex(LocalDate.of(2026, 12, 31)))

        val records = Array(SwptTimetable.FULL_YEAR_DAYS) {
            intArrayOf(300, 420, 720, 900, 1080, 1200)
        }
        records[58] = intArrayOf(310, 410, 710, 890, 1070, 1190) // Feb 28
        records[59] = intArrayOf(315, 415, 715, 895, 1075, 1195) // Feb 29
        records[60] = intArrayOf(320, 420, 720, 900, 1080, 1200) // Mar 1

        val timetable = SwptTimetable.parse(buildSwptV2(records))

        assertEquals(310, timetable.dayMinutes(LocalDate.of(2024, 2, 28)).fajr)
        assertEquals(315, timetable.dayMinutes(LocalDate.of(2024, 2, 29)).fajr)
        assertEquals(320, timetable.dayMinutes(LocalDate.of(2024, 3, 1)).fajr)
        assertEquals(320, timetable.dayMinutes(LocalDate.of(2026, 3, 1)).fajr)
    }

    @Test
    fun winterCetVsSummerCestTimeConversion() {
        val records = Array(SwptTimetable.FULL_YEAR_DAYS) {
            // Fixed CET times: Fajr 05:00, Sunrise 07:00, Dhuhr 12:00, Asr 14:30, Maghrib 17:00, Isha 19:00
            intArrayOf(300, 420, 720, 870, 1020, 1140)
        }
        val timetable = SwptTimetable.parse(buildSwptV2(records))

        // Winter (CET = UTC+1): local wall-clock time matches stored CET time
        val winterDate = LocalDate.of(2026, 1, 15)
        val winterTimes = timetable.localTimes(winterDate)
        assertEquals(LocalTime.of(5, 0), winterTimes.fajr)
        assertEquals(LocalTime.of(7, 0), winterTimes.sunrise)
        assertEquals(LocalTime.of(12, 0), winterTimes.dhuhr)
        assertEquals(LocalTime.of(14, 30), winterTimes.asr)
        assertEquals(LocalTime.of(17, 0), winterTimes.maghrib)
        assertEquals(LocalTime.of(19, 0), winterTimes.isha)

        val winterInstants = timetable.prayerInstants(winterDate)
        assertEquals(Instant.parse("2026-01-15T11:00:00Z"), winterInstants.dhuhr)

        // Summer (CEST = UTC+2): local wall-clock time shifts +1 hour vs CET, while UTC instant stays 11:00Z
        val summerDate = LocalDate.of(2026, 7, 15)
        val summerTimes = timetable.localTimes(summerDate)
        assertEquals(LocalTime.of(6, 0), summerTimes.fajr)
        assertEquals(LocalTime.of(8, 0), summerTimes.sunrise)
        assertEquals(LocalTime.of(13, 0), summerTimes.dhuhr)
        assertEquals(LocalTime.of(15, 30), summerTimes.asr)
        assertEquals(LocalTime.of(18, 0), summerTimes.maghrib)
        assertEquals(LocalTime.of(20, 0), summerTimes.isha)

        val summerInstants = timetable.prayerInstants(summerDate)
        assertEquals(Instant.parse("2026-07-15T11:00:00Z"), summerInstants.dhuhr)
    }

    @Test
    fun dstTransitionSundaysInEuropeStockholm() {
        // Spring forward: 2026-03-29 (02:00 CET -> 03:00 CEST at 01:00Z)
        val springSunday = LocalDate.of(2026, 3, 29)
        assertEquals(
            LocalTime.of(1, 30),
            SwptTimetable.cetMinutesToLocalTime(springSunday, 90), // 01:30 CET -> 01:30 CET
        )
        assertEquals(
            LocalTime.of(4, 0),
            SwptTimetable.cetMinutesToLocalTime(springSunday, 180), // 03:00 CET -> 04:00 CEST
        )
        assertEquals(
            Instant.parse("2026-03-29T02:00:00Z"),
            SwptTimetable.cetMinutesToInstant(springSunday, 180),
        )

        // Autumn fall-back: 2026-10-25 (03:00 CEST -> 02:00 CET at 01:00Z)
        val autumnSunday = LocalDate.of(2026, 10, 25)
        assertEquals(
            LocalTime.of(1, 30),
            SwptTimetable.cetMinutesToLocalTime(autumnSunday, 30), // 00:30 CET (23:30Z prev day) -> 01:30 CEST
        )
        assertEquals(
            LocalTime.of(5, 0),
            SwptTimetable.cetMinutesToLocalTime(autumnSunday, 300), // 05:00 CET -> 05:00 CET
        )
        assertEquals(
            Instant.parse("2026-10-25T04:00:00Z"),
            SwptTimetable.cetMinutesToInstant(autumnSunday, 300),
        )
    }

    @Test
    fun lateSummerIshaCrossingMidnightPreservesChronologicalInstant() {
        val summerSolstice = LocalDate.of(2026, 6, 21)
        val maghribInstant = SwptTimetable.cetMinutesToInstant(summerSolstice, 21 * 60 + 0) // 21:00 CET = 22:00 CEST = 20:00Z
        val ishaLocal = SwptTimetable.cetMinutesToLocalTime(summerSolstice, 23 * 60 + 15)    // 23:15 CET = 00:15 CEST next day
        val ishaInstant = SwptTimetable.cetMinutesToInstant(summerSolstice, 23 * 60 + 15)    // 22:15Z same UTC date

        assertEquals(LocalTime.of(0, 15), ishaLocal)
        assertEquals(Instant.parse("2026-06-21T20:00:00Z"), maghribInstant)
        assertEquals(Instant.parse("2026-06-21T22:15:00Z"), ishaInstant)
        assertTrue(ishaInstant > maghribInstant)
    }

    @Test
    fun ifisTimesOverrideComputesMidnightAndTahajjudAcrossYearBoundary() {
        val records = Array(SwptTimetable.FULL_YEAR_DAYS) {
            intArrayOf(360, 520, 720, 810, 900, 1020) // Fajr 06:00 CET, Maghrib 15:00 CET
        }
        val timetable = SwptTimetable.parse(buildSwptV2(records))
        val dummy = Instant.parse("2026-12-31T00:00:00Z")
        val base = ShariaTimes(
            forInstant = dummy,
            forDate = DateComponents(2026, 12, 31),
            fajr = dummy,
            sunrise = dummy,
            dhuhr = dummy,
            asr = dummy,
            sunset = dummy,
            maghrib = dummy,
            isha = dummy,
            midnight = dummy,
            tahajjud = dummy,
        )

        val overridden = IfisTimesOverride.applyOverride(base, timetable, LocalDate.of(2026, 12, 31))

        // Maghrib Dec 31: 15:00 CET = 14:00Z; Fajr Jan 1: 06:00 CET = 05:00Z -> night = 15h
        assertEquals(Instant.parse("2026-12-31T14:00:00Z"), overridden.sunset)
        assertEquals(Instant.parse("2026-12-31T14:00:00Z"), overridden.maghrib)
        assertEquals(Instant.parse("2026-12-31T21:30:00Z"), overridden.midnight) // +7h30m
        assertEquals(Instant.parse("2027-01-01T00:00:00Z"), overridden.tahajjud) // +10h00m
    }

    @Test
    fun northernSummerIshaWrappingPastCetMidnightRollsToNextDateAndStaysMonotonic() {
        val records = Array(SwptTimetable.FULL_YEAR_DAYS) {
            // Fajr 00:45 CET (01:45 CEST), Maghrib 22:10 CET (23:10 CEST), Isha 00:05 CET (01:05 CEST next day)
            intArrayOf(45, 165, 725, 960, 1330, 5)
        }
        val timetable = SwptTimetable.parse(buildSwptV2(records))
        val date = LocalDate.of(2026, 6, 21)

        val instants = timetable.prayerInstants(date)
        // Maghrib: 2026-06-21 22:10 CET = 21:10Z; Isha: 2026-06-22 00:05 CET = 23:05Z (after Maghrib!)
        assertEquals(Instant.parse("2026-06-21T21:10:00Z"), instants.maghrib)
        assertEquals(Instant.parse("2026-06-21T23:05:00Z"), instants.isha)
        assertTrue(instants.isha > instants.maghrib)

        val dummy = Instant.parse("2026-06-21T00:00:00Z")
        val base = ShariaTimes(
            forInstant = dummy,
            forDate = DateComponents(2026, 6, 21),
            fajr = dummy,
            sunrise = dummy,
            dhuhr = dummy,
            asr = dummy,
            sunset = dummy,
            maghrib = dummy,
            isha = dummy,
            midnight = dummy,
            tahajjud = dummy,
        )
        val overridden = IfisTimesOverride.applyOverride(base, timetable, date)
        assertTrue(overridden.maghrib <= overridden.isha)
        assertTrue(overridden.isha <= overridden.midnight)
        assertTrue(overridden.midnight <= overridden.tahajjud)
    }

    companion object {
        fun buildUniformSwptV2(
            version: Int = SwptTimetable.VERSION,
            scope: Int = SwptTimetable.SCOPE_FULL_YEAR,
            utcOffsetMinutes: Int = 60,
            dayCount: Int = SwptTimetable.FULL_YEAR_DAYS,
            flags: Int = SwptTimetable.FLAG_APPLY_DST or SwptTimetable.FLAG_INCLUDES_FEB_29,
        ): ByteArray {
            val records = Array(SwptTimetable.FULL_YEAR_DAYS) {
                intArrayOf(300, 420, 720, 900, 1080, 1200)
            }
            return buildSwptV2(
                records = records,
                version = version,
                scope = scope,
                utcOffsetMinutes = utcOffsetMinutes,
                dayCount = dayCount,
                flags = flags,
            )
        }

        fun buildSwptV2(
            records: Array<IntArray>,
            version: Int = SwptTimetable.VERSION,
            scope: Int = SwptTimetable.SCOPE_FULL_YEAR,
            utcOffsetMinutes: Int = 60,
            dayCount: Int = SwptTimetable.FULL_YEAR_DAYS,
            flags: Int = SwptTimetable.FLAG_APPLY_DST or SwptTimetable.FLAG_INCLUDES_FEB_29,
        ): ByteArray {
            val bytes = ByteArray(SwptTimetable.EXPECTED_SIZE)
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put(0, 'S'.code.toByte())
            buffer.put(1, 'W'.code.toByte())
            buffer.put(2, 'P'.code.toByte())
            buffer.put(3, 'T'.code.toByte())
            buffer.put(4, version.toByte())
            buffer.put(5, scope.toByte())
            buffer.putShort(6, utcOffsetMinutes.toShort())
            buffer.putShort(8, dayCount.toShort())
            buffer.putShort(10, flags.toShort())

            var offset = SwptTimetable.HEADER_SIZE
            for (day in records) {
                for (minute in day) {
                    buffer.putShort(offset, minute.toShort())
                    offset += 2
                }
            }

            val crc = CRC32()
            crc.update(bytes, SwptTimetable.HEADER_SIZE, bytes.size - SwptTimetable.HEADER_SIZE)
            buffer.putInt(12, crc.value.toInt())
            return bytes
        }
    }
}
