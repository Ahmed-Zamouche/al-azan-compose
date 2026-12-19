package com.github.meypod.al_azan.core.data.network

import android.content.Context
import android.util.Log
import com.github.meypod.al_azan.core.data.model.swedish.SwedishCity
import com.github.meypod.al_azan.core.data.model.swedish.SwedishCityMapper
import com.github.meypod.al_azan.core.data.model.swedish.SwptTimetable
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fetches and caches Swedish prayer timetables from `https://bonetider-api.pages.dev/v1`.
 *
 * Downloads the perennial 366-day SWPT v2 binary (`{cityId}.bin`, 4,408 bytes) once per city,
 * stores it atomically on disk alongside its ETag for `If-None-Match` revalidation, and never
 * overwrites valid cached files when a network call fails or returns non-2xx/corrupt data.
 */
@Singleton
class SwedishDownloader @Inject constructor(
    private val client: HttpClient,
    @param:ApplicationContext private val context: Context,
) {
    private val baseUrl = BASE_URL
    private val jsonConfig = Json { ignoreUnknownKeys = true }
    private val storage = SwedishCacheStorage(
        cacheDir = File(context.filesDir, SwedishCacheStorage.CACHE_DIR_NAME),
        json = jsonConfig,
    )

    private val citiesMutex = Mutex()
    private val timetableMutexes = ConcurrentHashMap<String, Mutex>()
    private val revalidatedCities = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var citiesRevalidatedThisSession = false

    @Volatile
    private var cachedCitiesMemory: List<SwedishCity>? = null

    private val _downloadSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val downloadSignal = _downloadSignal.asSharedFlow()

    init {
        appContext = context
        sharedStorage = storage
    }

    /**
     * Returns the list of Swedish cities from `cities.json`.
     *
     * Uses `If-None-Match` when a cached list + ETag exist and never overwrites a valid cached
     * list if the network request fails or returns non-2xx.
     */
    suspend fun getCities(forceRevalidate: Boolean = false): List<SwedishCity> = withContext(Dispatchers.IO) {
        citiesMutex.withLock {
            val cached = cachedCitiesMemory ?: storage.readCities()?.also { cachedCitiesMemory = it }
            if (cached != null && citiesRevalidatedThisSession && !forceRevalidate) {
                Log.d(TAG, "CACHE HIT cities.json (${cached.size} cities, already revalidated this session)")
                return@withLock cached
            }

            try {
                val url = "$baseUrl/cities.json"
                val cachedEtag = if (cached != null) storage.readCitiesEtag() else null
                Log.d(TAG, "GET $url (If-None-Match=${cachedEtag ?: "none"})")
                val response: HttpResponse = client.get(url) {
                    if (cachedEtag != null) {
                        header(HttpHeaders.IfNoneMatch, cachedEtag)
                    }
                }

                when {
                    response.status == HttpStatusCode.NotModified && cached != null -> {
                        Log.d(TAG, "304 Not Modified $url (keeping ${cached.size} cached cities)")
                        citiesRevalidatedThisSession = true
                        return@withLock cached
                    }

                    response.status.isSuccess() -> {
                        val rawJson = response.bodyAsText()
                        val etag = response.headers[HttpHeaders.ETag]
                        val parsed = storage.writeCitiesAtomically(rawJson, etag)
                        cachedCitiesMemory = parsed
                        citiesRevalidatedThisSession = true
                        Log.d(TAG, "200 OK $url (cached ${parsed.size} cities, ETag=${etag ?: "none"})")
                        return@withLock parsed
                    }

                    else -> {
                        Log.w(TAG, "Failed to fetch $url: HTTP ${response.status.value}")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to fetch $baseUrl/cities.json; using cached copy if available", e)
            }

            if (cached != null) return@withLock cached

            return@withLock readBundledCitiesAsset() ?: emptyList()
        }
    }

    /**
     * Ensures the full perennial 366-day SWPT v2 timetable for [cityId] is cached locally.
     *
     * If a valid timetable is already cached and has been revalidated this session, returns
     * immediately without network I/O. Otherwise revalidates with `If-None-Match` and atomically
     * commits verified SWPT v2 bytes only on a valid 2xx response.
     */
    suspend fun ensureTimetable(
        cityId: String,
        forceRevalidate: Boolean = false,
    ): SwptTimetable? = withContext(Dispatchers.IO) {
        if (!SwedishCityMapper.isValidSlug(cityId)) {
            Log.w(TAG, "Skipping invalid Swedish city slug: $cityId")
            return@withContext null
        }

        val lock = timetableMutexes.computeIfAbsent(cityId) { Mutex() }
        lock.withLock {
            val cached = memoryCache[cityId] ?: storage.readTimetable(cityId)?.also {
                memoryCache[cityId] = it
            }
            if (cached != null && cityId in revalidatedCities && !forceRevalidate) {
                Log.d(TAG, "CACHE HIT $cityId.bin (already revalidated this session)")
                return@withLock cached
            }

            try {
                val url = "$baseUrl/$cityId.bin"
                val cachedEtag = if (cached != null) storage.readTimetableEtag(cityId) else null
                Log.d(TAG, "GET $url (If-None-Match=${cachedEtag ?: "none"})")
                val response: HttpResponse = client.get(url) {
                    if (cachedEtag != null) {
                        header(HttpHeaders.IfNoneMatch, cachedEtag)
                    }
                }

                when {
                    response.status == HttpStatusCode.NotModified && cached != null -> {
                        Log.d(TAG, "304 Not Modified $url (keeping cached timetable)")
                        revalidatedCities.add(cityId)
                        return@withLock cached
                    }

                    response.status.isSuccess() -> {
                        val bytes = response.readRawBytes()
                        val etag = response.headers[HttpHeaders.ETag]
                        val timetable = storage.writeTimetableAtomically(cityId, bytes, etag)
                        memoryCache[cityId] = timetable
                        revalidatedCities.add(cityId)
                        _downloadSignal.tryEmit(Unit)
                        Log.d(TAG, "200 OK $url (verified & cached ${bytes.size} bytes, ETag=${etag ?: "none"})")
                        return@withLock timetable
                    }

                    else -> {
                        Log.w(TAG, "Failed to fetch $url: HTTP ${response.status.value}")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to fetch $baseUrl/$cityId.bin; keeping cached copy if available", e)
            }

            return@withLock cached
        }
    }

    /**
     * Resolves a previously saved Swedish city preference to a canonical slug ID from `cities.json`
     * (falling back to `"stockholm"` if unmatched). Returns `null` if `cities.json` is unavailable
     * offline so callers can defer migration rather than clobbering a valid preference.
     */
    suspend fun resolveSavedCityId(savedCityId: String): String? {
        val cities = getCities()
        if (cities.isEmpty()) return null
        return SwedishCityMapper.resolveCityId(savedCityId, cities)
    }

    fun getCitiesSync(): List<SwedishCity> {
        cachedCitiesMemory?.let { return it }
        storage.readCities()?.let {
            cachedCitiesMemory = it
            return it
        }
        return readBundledCitiesAsset() ?: emptyList()
    }

    private fun readBundledCitiesAsset(): List<SwedishCity>? = runCatching {
        context.assets.open("cities.json").bufferedReader().use { it.readText() }
            .let { jsonConfig.decodeFromString<List<SwedishCity>>(it) }
            .takeIf { it.isNotEmpty() }
    }.getOrNull()

    companion object {
        private const val TAG = "SwedishDownloader"
        const val BASE_URL = "https://bonetider-api.pages.dev/v1"

        @Volatile
        var appContext: Context? = null

        @Volatile
        private var sharedStorage: SwedishCacheStorage? = null

        private val memoryCache = ConcurrentHashMap<String, SwptTimetable>()

        /**
         * Reads the cached perennial SWPT v2 timetable synchronously for [cityId] (O(1) from
         * memory after first load). Returns `null` if not yet downloaded or if invalid.
         */
        fun getTimetableSync(cityId: String): SwptTimetable? {
            if (!SwedishCityMapper.isValidSlug(cityId)) return null
            memoryCache[cityId]?.let { return it }

            val storage = sharedStorage ?: appContext?.let { ctx ->
                SwedishCacheStorage(File(ctx.filesDir, SwedishCacheStorage.CACHE_DIR_NAME)).also {
                    sharedStorage = it
                }
            } ?: return null

            return storage.readTimetable(cityId)?.also {
                memoryCache[cityId] = it
            }
        }

        internal fun clearMemoryCacheForTests() {
            memoryCache.clear()
        }
    }
}
