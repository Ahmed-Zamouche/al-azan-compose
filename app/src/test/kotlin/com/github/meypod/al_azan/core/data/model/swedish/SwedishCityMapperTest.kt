package com.github.meypod.al_azan.core.data.model.swedish

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwedishCityMapperTest {

    private val cities = listOf(
        SwedishCity("stockholm", "Stockholm"),
        SwedishCity("goteborg", "Göteborg"),
        SwedishCity("malmo", "Malmö"),
        SwedishCity("vasteras", "Västerås"),
        SwedishCity("upplands-vasby", "Upplands Väsby"),
        SwedishCity("orebro", "Örebro"),
    )

    @Test
    fun resolvesExactCaseInsensitiveAndDiacriticLegacyValues() {
        assertEquals("stockholm", SwedishCityMapper.resolveCityId("stockholm", cities))
        assertEquals("stockholm", SwedishCityMapper.resolveCityId("Stockholm", cities))
        assertEquals("goteborg", SwedishCityMapper.resolveCityId("Göteborg", cities))
        assertEquals("goteborg", SwedishCityMapper.resolveCityId("GOTEBORG", cities))
        assertEquals("malmo", SwedishCityMapper.resolveCityId("Malmö", cities))
        assertEquals("vasteras", SwedishCityMapper.resolveCityId("Västerås", cities))
        assertEquals("upplands-vasby", SwedishCityMapper.resolveCityId("Upplands Väsby", cities))
        assertEquals("upplands-vasby", SwedishCityMapper.resolveCityId("Upplands_Väsby", cities))
        assertEquals("orebro", SwedishCityMapper.resolveCityId("Örebro", cities))
    }

    @Test
    fun fallsBackToStockholmWhenUnmatched() {
        assertEquals("stockholm", SwedishCityMapper.resolveCityId("42", cities))
        assertEquals("stockholm", SwedishCityMapper.resolveCityId("unknown-legacy-city", cities))
        assertEquals("stockholm", SwedishCityMapper.resolveCityId("   ", cities))
    }

    @Test
    fun validatesCanonicalSlugFormat() {
        assertTrue(SwedishCityMapper.isValidSlug("stockholm"))
        assertTrue(SwedishCityMapper.isValidSlug("upplands-vasby"))
        assertFalse(SwedishCityMapper.isValidSlug("../stockholm"))
        assertFalse(SwedishCityMapper.isValidSlug("Stockholm"))
        assertFalse(SwedishCityMapper.isValidSlug("malmö"))
        assertFalse(SwedishCityMapper.isValidSlug(""))
    }
}
