package com.github.meypod.al_azan.core.data.network

import com.github.meypod.al_azan.core.data.model.swedish.SwptTimetable
import com.github.meypod.al_azan.core.data.model.swedish.SwptTimetableTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate

class SwedishCacheStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun atomicTimetableWritePreservesValidCacheWhenSubsequentPayloadIsCorrupt() {
        val dir = tempFolder.newFolder("cache")
        val storage = SwedishCacheStorage(dir)

        val validBytes = SwptTimetableTest.buildUniformSwptV2()
        storage.writeTimetableAtomically("stockholm", validBytes, "\"etag-v1\"")

        assertEquals("\"etag-v1\"", storage.readTimetableEtag("stockholm"))
        assertNotNull(storage.readTimetable("stockholm"))
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })

        // Attempt to overwrite with corrupt bytes (flipped bit -> CRC-32 failure)
        val corruptBytes = validBytes.copyOf().also { it[50] = (it[50].toInt() xor 0xFF).toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            storage.writeTimetableAtomically("stockholm", corruptBytes, "\"etag-bad\"")
        }

        // Valid cached timetable and ETag remain completely untouched
        assertEquals("\"etag-v1\"", storage.readTimetableEtag("stockholm"))
        val cached = storage.readTimetable("stockholm")
        assertNotNull(cached)
        assertEquals(720, cached!!.dayMinutes(LocalDate.of(2026, 1, 15)).dhuhr)
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun atomicCitiesWritePreservesValidCacheWhenSubsequentJsonIsInvalid() {
        val dir = tempFolder.newFolder("cities_cache")
        val storage = SwedishCacheStorage(dir)

        val validJson = """[{"id":"stockholm","name":"Stockholm"},{"id":"malmo","name":"Malmö"}]"""
        val written = storage.writeCitiesAtomically(validJson, "\"cities-etag-1\"")
        assertEquals(2, written.size)
        assertEquals("\"cities-etag-1\"", storage.readCitiesEtag())

        // Invalid JSON or empty list must not overwrite the valid cached cities
        assertThrows(Exception::class.java) {
            storage.writeCitiesAtomically("not-json", "\"cities-etag-bad\"")
        }
        assertThrows(IllegalArgumentException::class.java) {
            storage.writeCitiesAtomically("[]", "\"cities-etag-empty\"")
        }

        val cached = storage.readCities()
        assertNotNull(cached)
        assertEquals(2, cached!!.size)
        assertEquals("stockholm", cached[0].id)
        assertEquals("\"cities-etag-1\"", storage.readCitiesEtag())
    }
}
