package com.meridian.watch.data.weather

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class DailyForecast(
    val date: LocalDate,
    val minC: Double,
    val maxC: Double,
    val weatherCode: Int,
    val conditionText: String,
)

/** Current conditions, today's [minC] and [maxC], and a [daily] forecast that starts today. */
data class WeatherForecast(
    val tempC: Double,
    val minC: Double,
    val maxC: Double,
    val weatherCode: Int,
    val conditionText: String,
    val daily: List<DailyForecast>,
)

/**
 * Open-Meteo client that needs no account or API key. Only coordinates rounded to two decimals
 * (about 1 km) are sent. Callers must check that the user has turned weather on.
 */
class OpenMeteoClient {

    /** Network, HTTP and parsing problems are returned as a failed [Result] holding an [IOException]. */
    suspend fun fetchForecast(latitude: Double, longitude: Double): Result<WeatherForecast> {
        require(latitude in -90.0..90.0 && longitude in -180.0..180.0) { "Coordinates out of range" }
        return withContext(Dispatchers.IO) {
            try {
                Result.success(parseForecast(download(buildUrl(latitude, longitude))))
            } catch (e: IOException) {
                Result.failure(e)
            }
        }
    }

    internal fun buildUrl(latitude: Double, longitude: Double): String =
        "$BASE_URL?latitude=${coarse(latitude)}&longitude=${coarse(longitude)}" +
            "&current=temperature_2m,weather_code" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min" +
            "&timezone=auto&forecast_days=$FORECAST_DAYS"

    @Throws(IOException::class)
    internal fun parseForecast(body: String): WeatherForecast {
        try {
            val root = JSONObject(body)
            val current = root.getJSONObject("current")
            val code = current.getInt("weather_code")
            val daily = parseDaily(root.getJSONObject("daily"))
            val today = daily.firstOrNull() ?: throw IOException("Forecast contains no days")
            return WeatherForecast(
                tempC = current.getDouble("temperature_2m"),
                minC = today.minC,
                maxC = today.maxC,
                weatherCode = code,
                conditionText = conditionText(code),
                daily = daily,
            )
        } catch (e: JSONException) {
            throw IOException("Unexpected forecast format", e)
        } catch (e: DateTimeParseException) {
            throw IOException("Unexpected forecast format", e)
        }
    }

    private fun parseDaily(daily: JSONObject): List<DailyForecast> {
        val dates: JSONArray = daily.getJSONArray("time")
        val codes = daily.getJSONArray("weather_code")
        val maxima = daily.getJSONArray("temperature_2m_max")
        val minima = daily.getJSONArray("temperature_2m_min")
        return List(dates.length()) { i ->
            val code = codes.getInt(i)
            DailyForecast(
                date = LocalDate.parse(dates.getString(i)),
                minC = minima.getDouble(i),
                maxC = maxima.getDouble(i),
                weatherCode = code,
                conditionText = conditionText(code),
            )
        }
    }

    private fun download(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            // Android's default user agent reveals the phone model and OS build.
            connection.setRequestProperty("User-Agent", "WeatherClient/1.0")
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) throw IOException("Weather request failed: HTTP $status")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    // Locale.ROOT keeps the decimal point; many locales would format 52.52 as "52,52".
    private fun coarse(coordinate: Double): String = String.format(Locale.ROOT, "%.2f", coordinate)

    companion object {
        private const val BASE_URL = "https://api.open-meteo.com/v1/forecast"
        private const val FORECAST_DAYS = 7
        private const val TIMEOUT_MS = 10_000

        /** Describes a WMO weather interpretation code. */
        fun conditionText(code: Int): String = when (code) {
            0 -> "Clear"
            1 -> "Mostly clear"
            2 -> "Partly cloudy"
            3 -> "Overcast"
            45, 48 -> "Fog"
            51, 53, 55 -> "Drizzle"
            56, 57 -> "Freezing drizzle"
            61 -> "Light rain"
            63 -> "Rain"
            65 -> "Heavy rain"
            66, 67 -> "Freezing rain"
            71 -> "Light snow"
            73 -> "Snow"
            75 -> "Heavy snow"
            77 -> "Snow grains"
            80, 81 -> "Rain showers"
            82 -> "Violent rain showers"
            85, 86 -> "Snow showers"
            95 -> "Thunderstorm"
            96, 99 -> "Thunderstorm with hail"
            else -> "Unknown"
        }
    }
}
