package com.meridian.watch

import com.meridian.watch.data.weather.CITIES
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CitiesTest {
    @Test
    fun coordinatesAreValidAndCoarse() = CITIES.forEach {
        assertTrue(it.name, it.lat in -90.0..90.0 && it.lon in -180.0..180.0)
        for (value in listOf(it.lat, it.lon)) {
            assertTrue("${it.name}: $value", abs(value * 100 - (value * 100).roundToInt()) < 1e-6)
        }
    }

    @Test
    fun namesAreUniqueAndSorted() {
        val names = CITIES.map { it.name }
        assertEquals(names.distinct().sorted(), names)
    }

    @Test
    fun searchFindsCityAndCountry() {
        assertEquals(listOf("Dubai"), CITIES.filter { it.matches(" duba") }.map { it.name })
        assertEquals(listOf("Abu Dhabi", "Dubai", "Sharjah"), CITIES.filter { it.matches("emirates") }.map { it.name })
        assertEquals(CITIES, CITIES.filter { it.matches("") })
    }
}
