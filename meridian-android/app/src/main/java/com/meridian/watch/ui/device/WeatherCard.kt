package com.meridian.watch.ui.device

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Thunderstorm
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.meridian.watch.data.prefs.UserSettings
import com.meridian.watch.data.weather.CITIES
import com.meridian.watch.data.weather.City
import com.meridian.watch.data.weather.DailyForecast
import com.meridian.watch.data.weather.WeatherForecast
import com.meridian.watch.ui.common.SectionCard
import com.meridian.watch.ui.common.SupportingText
import com.meridian.watch.ui.common.SwitchRow
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

private const val SHOWN_DAYS = 5

@Composable
internal fun WeatherCard(
    settings: UserSettings,
    forecast: WeatherForecast?,
    isLoading: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onLocationChange: (city: String, latitude: Double, longitude: Double) -> Unit,
) {
    var showCustom by rememberSaveable { mutableStateOf(false) }
    SectionCard("Weather", Icons.Default.Cloud) {
        SwitchRow(
            "Use Open-Meteo weather", settings.weatherEnabled, onEnabledChange,
            supporting = "Sends only the city's coordinates, rounded to about 1 km. No account needed.",
        )
        if (!settings.weatherEnabled) return@SectionCard
        if (forecast != null) ForecastSummary(settings.weatherCity, forecast)
        if (isLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
        CityDropdown(settings.weatherCity, onSelect = { onLocationChange(it.name, it.lat, it.lon) })
        if (settings.weatherCity.isNotEmpty()) {
            FilledTonalButton(
                onClick = { onLocationChange(settings.weatherCity, settings.weatherLat, settings.weatherLon) },
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                enabled = !isLoading,
            ) { Text(if (isLoading) "Loading…" else "Update now") }
        }
        TextButton(onClick = { showCustom = !showCustom }) {
            Text("Custom coordinates")
            Icon(
                if (showCustom) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (showCustom) "Hide" else "Show",
            )
        }
        AnimatedVisibility(showCustom) { CustomLocation(settings, onLocationChange) }
    }
}

/** Shows the saved city, or the search text while the menu is open. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CityDropdown(selected: String, onSelect: (City) -> Unit) {
    val focus = LocalFocusManager.current
    var isOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val matches = remember(query) { CITIES.filter { it.matches(query) } }
    fun close() {
        isOpen = false
        query = ""
        focus.clearFocus()
    }
    ExposedDropdownMenuBox(
        expanded = isOpen,
        onExpandedChange = { if (it) isOpen = true else close() },
    ) {
        OutlinedTextField(
            value = if (isOpen) query else selected,
            onValueChange = {
                // Typing can start before the menu opens, with the saved city still in the field.
                query = if (isOpen) it else it.removePrefix(selected)
                isOpen = true
            },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryEditable).fillMaxWidth(),
            label = { Text("City") },
            placeholder = { Text("Search city or country") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = isOpen) },
            singleLine = true,
        )
        ExposedDropdownMenu(expanded = isOpen, onDismissRequest = ::close) {
            if (matches.isEmpty()) {
                DropdownMenuItem(
                    text = { Text("No match. Try Custom coordinates.") },
                    onClick = ::close,
                    enabled = false,
                )
            }
            matches.forEach { city ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(city.name)
                            SupportingText(city.country)
                        }
                    },
                    onClick = {
                        close()
                        onSelect(city)
                    },
                    contentPadding = ExposedDropdownMenuDefaults.ItemContentPadding,
                )
            }
        }
    }
}

@Composable
private fun CustomLocation(settings: UserSettings, onLocationChange: (String, Double, Double) -> Unit) {
    val hasLocation = settings.weatherCity.isNotEmpty() || settings.weatherLat != 0.0 || settings.weatherLon != 0.0
    // The keys refill the fields after a city was chosen from the list.
    val keys = arrayOf<Any?>(settings.weatherCity, settings.weatherLat, settings.weatherLon)
    var name by rememberSaveable(*keys) { mutableStateOf(settings.weatherCity) }
    var latitude by rememberSaveable(*keys) { mutableStateOf(if (hasLocation) settings.weatherLat.toString() else "") }
    var longitude by rememberSaveable(*keys) { mutableStateOf(if (hasLocation) settings.weatherLon.toString() else "") }
    val lat = parseCoordinate(latitude, limit = 90.0)
    val lon = parseCoordinate(longitude, limit = 180.0)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            name, { name = it }, Modifier.fillMaxWidth(),
            label = { Text("Name shown on the watch") }, singleLine = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // The decimal keyboard often has no minus sign, which half the world needs.
            val keyboard = KeyboardOptions(keyboardType = KeyboardType.Text)
            OutlinedTextField(
                latitude, { latitude = it }, Modifier.weight(1f),
                label = { Text("Latitude") }, singleLine = true, keyboardOptions = keyboard,
                isError = latitude.isNotBlank() && lat == null,
            )
            OutlinedTextField(
                longitude, { longitude = it }, Modifier.weight(1f),
                label = { Text("Longitude") }, singleLine = true, keyboardOptions = keyboard,
                isError = longitude.isNotBlank() && lon == null,
            )
        }
        FilledTonalButton(
            onClick = { if (lat != null && lon != null) onLocationChange(name.trim(), lat, lon) },
            Modifier.fillMaxWidth().heightIn(min = 48.dp),
            enabled = name.isNotBlank() && lat != null && lon != null,
        ) { Text("Use these coordinates") }
    }
}

private fun parseCoordinate(text: String, limit: Double): Double? =
    text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in -limit..limit }

@Composable
private fun ForecastSummary(city: String, forecast: WeatherForecast) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(
            weatherIcon(forecast.weatherCode),
            contentDescription = null,
            Modifier.size(32.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Column {
            Text(
                "${forecast.tempC.roundToInt()}° ${forecast.conditionText}",
                style = MaterialTheme.typography.titleLarge,
            )
            SupportingText(city)
        }
    }
    Row(Modifier.fillMaxWidth()) {
        forecast.daily.take(SHOWN_DAYS).forEach { DayColumn(it, Modifier.weight(1f)) }
    }
}

@Composable
private fun DayColumn(day: DailyForecast, modifier: Modifier = Modifier) {
    val weekday = day.date.dayOfWeek
    val low = day.minC.roundToInt()
    val high = day.maxC.roundToInt()
    val description = weekday.getDisplayName(TextStyle.FULL, Locale.getDefault()) +
        ": ${day.conditionText}, $low to $high degrees"
    Column(
        modifier.semantics(mergeDescendants = true) { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SupportingText(weekday.getDisplayName(TextStyle.SHORT, Locale.getDefault()))
        Icon(weatherIcon(day.weatherCode), contentDescription = null, Modifier.size(20.dp))
        Text("$high°", style = MaterialTheme.typography.labelLarge)
        SupportingText("$low°")
    }
}

/** Icon for a WMO weather interpretation code. */
private fun weatherIcon(code: Int): ImageVector = when (code) {
    0, 1 -> Icons.Default.WbSunny
    in 51..67, in 80..82 -> Icons.Default.WaterDrop
    in 71..77, 85, 86 -> Icons.Default.AcUnit
    in 95..99 -> Icons.Default.Thunderstorm
    else -> Icons.Default.Cloud
}
