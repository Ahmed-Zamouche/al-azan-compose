package com.github.meypod.al_azan.core.data.network

import com.github.meypod.al_azan.core.data.model.swedish.SwedishCity
import com.github.meypod.al_azan.core.data.model.swedish.SwedishCityMapper
import com.github.meypod.al_azan.core.data.model.swedish.SwptTimetable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Atomic, corruption-safe on-disk cache for `bonetider-api.pages.dev/v1` payloads and ETags.
 *
 * All writes validate the payload first and commit via `.tmp` -> rename so valid cached data is
 * never truncated or overwritten by malformed/partial writes.
 */
class SwedishCacheStorage(
    private val cacheDir: File,
    private val json: Json = Json { ignoreUnknownKeys = true },
) {
    fun readCities(): List<SwedishCity>? {
        val file = citiesFile()
        if (!file.exists()) return null
        return runCatching {
            val cities = json.decodeFromString<List<SwedishCity>>(file.readText(Charsets.UTF_8))
            cities.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    fun readCitiesEtag(): String? = readEtag(citiesEtagFile())

    /**
     * Parses and validates [rawJson] as a non-empty [List] of [SwedishCity] before atomically
     * writing `cities.json` and its optional [etag].
     */
    fun writeCitiesAtomically(rawJson: String, etag: String?): List<SwedishCity> {
        val cities = json.decodeFromString<List<SwedishCity>>(rawJson)
        require(cities.isNotEmpty()) { "Refusing to cache empty cities.json" }
        writeBytesAtomically(citiesFile(), rawJson.toByteArray(Charsets.UTF_8))
        writeEtagIfPresent(citiesEtagFile(), etag)
        return cities
    }

    fun readTimetable(cityId: String): SwptTimetable? {
        if (!SwedishCityMapper.isValidSlug(cityId)) return null
        val file = timetableFile(cityId)
        if (!file.exists()) return null
        return runCatching {
            SwptTimetable.parse(file.readBytes())
        }.getOrNull()
    }

    fun readTimetableEtag(cityId: String): String? {
        if (!SwedishCityMapper.isValidSlug(cityId)) return null
        return readEtag(timetableEtagFile(cityId))
    }

    /**
     * Parses and validates [bytes] as an SWPT v2 timetable (including CRC-32) before atomically
     * committing `{cityId}.bin` and its optional [etag].
     */
    fun writeTimetableAtomically(cityId: String, bytes: ByteArray, etag: String?): SwptTimetable {
        require(SwedishCityMapper.isValidSlug(cityId)) { "Invalid Swedish city slug: $cityId" }
        val timetable = SwptTimetable.parse(bytes)
        writeBytesAtomically(timetableFile(cityId), bytes)
        writeEtagIfPresent(timetableEtagFile(cityId), etag)
        return timetable
    }

    private fun citiesFile(): File = File(cacheDir, CITIES_FILE_NAME)

    private fun citiesEtagFile(): File = File(cacheDir, CITIES_ETAG_FILE_NAME)

    private fun timetableFile(cityId: String): File = File(cacheDir, "$cityId.bin")

    private fun timetableEtagFile(cityId: String): File = File(cacheDir, "$cityId.bin.etag")

    private fun readEtag(file: File): String? {
        if (!file.exists()) return null
        return runCatching { file.readText(Charsets.UTF_8).trim().ifEmpty { null } }.getOrNull()
    }

    private fun writeEtagIfPresent(file: File, etag: String?) {
        val cleaned = etag?.trim()?.takeIf { it.isNotEmpty() } ?: return
        writeBytesAtomically(file, cleaned.toByteArray(Charsets.UTF_8))
    }

    private fun writeBytesAtomically(target: File, bytes: ByteArray) {
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }
        val tmpFile = File(cacheDir, "${target.name}.${System.nanoTime()}.tmp")
        try {
            tmpFile.writeBytes(bytes)
            try {
                Files.move(
                    tmpFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } finally {
            if (tmpFile.exists()) {
                tmpFile.delete()
            }
        }
    }

    companion object {
        const val CACHE_DIR_NAME = "bonetider_v1"
        private const val CITIES_FILE_NAME = "cities.json"
        private const val CITIES_ETAG_FILE_NAME = "cities.json.etag"
    }
}
