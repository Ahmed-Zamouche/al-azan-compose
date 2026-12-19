package com.github.meypod.al_azan.core.data.model.swedish

import java.text.Normalizer
import java.util.Locale

/**
 * Maps legacy or display-name Swedish city preferences onto the canonical lowercase slug IDs
 * served by `cities.json` (falling back to [DEFAULT_CITY_ID] when unmatched).
 */
object SwedishCityMapper {
    const val DEFAULT_CITY_ID = "stockholm"

    private val SLUG_REGEX = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")
    private val COMBINING_MARKS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")

    fun isValidSlug(cityId: String): Boolean = SLUG_REGEX.matches(cityId)

    /** Normalizes a raw city ID or display name into a lowercase ASCII hyphenated slug. */
    fun normalizeSlug(raw: String): String {
        val lowered = raw.trim().lowercase(Locale.ROOT)
            .replace('å', 'a')
            .replace('ä', 'a')
            .replace('ö', 'o')
        val decomposed = Normalizer.normalize(lowered, Normalizer.Form.NFD)
        val ascii = COMBINING_MARKS_REGEX.replace(decomposed, "")
        return NON_ALNUM_REGEX.replace(ascii, "-").trim('-')
    }

    /**
     * Resolves [savedCityId] against [cities] from `cities.json`.
     *
     * Matching priority:
     * 1. Exact ID match
     * 2. Case-insensitive ID match
     * 3. Case-insensitive display name match
     * 4. Normalized ASCII slug match against city ID or display name (hyphenated or compact)
     * 5. Fallback to [DEFAULT_CITY_ID] ("stockholm")
     */
    fun resolveCityId(savedCityId: String, cities: List<SwedishCity>): String {
        val trimmed = savedCityId.trim()
        if (trimmed.isNotEmpty() && cities.isNotEmpty()) {
            cities.firstOrNull { it.id == trimmed }?.let { return it.id }
            cities.firstOrNull { it.id.equals(trimmed, ignoreCase = true) }?.let { return it.id }
            cities.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }?.let { return it.id }

            val slug = normalizeSlug(trimmed)
            if (slug.isNotEmpty()) {
                cities.firstOrNull { normalizeSlug(it.id) == slug }?.let { return it.id }
                cities.firstOrNull { normalizeSlug(it.name) == slug }?.let { return it.id }

                val compact = slug.replace("-", "")
                cities.firstOrNull { normalizeSlug(it.id).replace("-", "") == compact }?.let { return it.id }
                cities.firstOrNull { normalizeSlug(it.name).replace("-", "") == compact }?.let { return it.id }
            }
        }
        return cities.firstOrNull { it.id == DEFAULT_CITY_ID }?.id ?: DEFAULT_CITY_ID
    }
}
