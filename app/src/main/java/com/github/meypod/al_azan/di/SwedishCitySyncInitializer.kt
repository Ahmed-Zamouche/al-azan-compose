package com.github.meypod.al_azan.di

import com.github.meypod.al_azan.core.data.network.SwedishDownloader
import com.github.meypod.al_azan.core.domain.repository.CalculationSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Keeps the cached Swedish prayer timetable in sync with the user's selected city and migrates
 * any legacy saved city preference to the canonical slug ID from `cities.json` (falling back to
 * `"stockholm"` if unmatched).
 */
@Singleton
class SwedishCitySyncInitializer @Inject constructor(
    private val calculationSettingsRepository: CalculationSettingsRepository,
    private val swedishDownloader: SwedishDownloader,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @OptIn(ExperimentalAtomicApi::class)
    private val started = AtomicBoolean(false)

    @OptIn(ExperimentalAtomicApi::class)
    fun start() {
        if (!started.compareAndSet(expectedValue = false, newValue = true)) return

        scope.launch {
            calculationSettingsRepository.data
                .map { it.swedishCityId }
                .distinctUntilChanged()
                .collect { savedCityId ->
                    if (savedCityId == null) return@collect

                    var effectiveCityId = savedCityId
                    val resolved = swedishDownloader.resolveSavedCityId(savedCityId)
                    if (resolved != null && resolved != savedCityId) {
                        calculationSettingsRepository.update { current ->
                            if (current.swedishCityId == savedCityId) {
                                current.copy(swedishCityId = resolved)
                            } else {
                                current
                            }
                        }
                        effectiveCityId = resolved
                    }

                    swedishDownloader.ensureTimetable(effectiveCityId)
                }
        }
    }
}
