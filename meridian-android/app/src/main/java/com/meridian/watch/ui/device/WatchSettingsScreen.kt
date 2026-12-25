package com.meridian.watch.ui.device

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.meridian.watch.ble.Gender
import com.meridian.watch.ble.Kw333Protocol
import com.meridian.watch.ble.ReminderSchedule
import com.meridian.watch.ble.WatchHardwareSettings
import com.meridian.watch.ble.WatchLanguages
import com.meridian.watch.ble.WatchUserInfo
import com.meridian.watch.data.prefs.UserPreferences
import com.meridian.watch.data.prefs.UserSettings
import com.meridian.watch.ui.common.ConfirmDialog
import com.meridian.watch.ui.common.MessageEffect
import com.meridian.watch.ui.common.SectionCard
import com.meridian.watch.ui.common.SupportingText
import com.meridian.watch.ui.common.SwitchRow
import com.meridian.watch.ui.common.TimeDialog
import com.meridian.watch.ui.common.formatMinuteOfDay
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Period
import kotlin.math.roundToInt

private val INTERVALS_MIN = listOf(0, 5, 10, 30, 60)
private val SCREEN_TIMEOUTS_SEC = listOf(5, 10, 15, 30, 60)
private val HIGH_BPM_OPTIONS = listOf(150, 160, 170, 180, 190)
private const val DEFAULT_HIGH_BPM = 160
private val REMINDER_INTERVALS_MIN = listOf(30, 45, 60, 90, 120)

/** Offered if the watch does not list its languages, as codes of [WatchLanguages]. */
private val COMMON_LANGUAGES = listOf(0, 1, 2, 3, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 34, 35, 36, 37)
private val AGE_RANGE = 5..120
private val HEIGHT_RANGE_CM = 50..250
private val WEIGHT_RANGE_KG = 10..300
private val STEP_GOAL_RANGE = 500..50_000

/** Display, preferences, language, lock, sensor polling, reminders and system actions of the watch. */
@Composable
fun WatchSettingsScreen(onBack: () -> Unit, viewModel: DeviceViewModel = viewModel()) {
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val loadedSettings by viewModel.settings.collectAsStateWithLifecycle()
    val running by viewModel.running.collectAsStateWithLifecycle()
    val hardware by viewModel.hardware.collectAsStateWithLifecycle()
    val profileEditor by viewModel.profileEditor.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val settings = loadedSettings

    MessageEffect(viewModel.messages, snackbar)

    DeviceSubScreen("Display & Preferences", snackbar, onBack) {
        if (settings == null) return@DeviceSubScreen
        item("preferences") {
            PreferencesCard(hardware, connection.isConnected, DeviceAction.PROFILE in running, viewModel)
        }
        item("language-lock") {
            LanguageAndLockCard(
                hardware, connection.isConnected,
                onLanguage = viewModel::setLanguage,
                onPasscode = viewModel::setPasscode,
            )
        }
        item("monitoring") {
            MonitoringCard(
                settings,
                isApplying = DeviceAction.APPLY_HEALTH in running,
                onEdit = viewModel::editPreferences,
                onSedentarySchedule = viewModel::saveSedentarySchedule,
                onDrinkWaterSchedule = viewModel::saveDrinkWaterSchedule,
                onApply = viewModel::applyHealthSettings,
            )
        }
        item("system") {
            SystemCard(
                isEnabled = connection.isConnected && DeviceAction.SYSTEM !in running,
                onReboot = viewModel::rebootWatch,
                onReset = viewModel::resetWatch,
            )
        }
    }

    profileEditor?.let { editor ->
        if (settings != null) {
            ProfileDialog(
                editor,
                stepGoal = settings.stepGoal,
                isSaving = DeviceAction.PROFILE in running,
                onSave = viewModel::saveProfile,
                onDismiss = viewModel::closeProfile,
            )
        }
    }
}

// region Watch display and preferences

@Composable
private fun PreferencesCard(
    hardware: WatchHardwareSettings,
    isConnected: Boolean,
    isProfileBusy: Boolean,
    viewModel: DeviceViewModel,
) {
    var showOptional by rememberSaveable { mutableStateOf(false) }
    SectionCard("Watch display & preferences", Icons.Default.Tune, Modifier.animateContentSize()) {
        if (!isConnected) SupportingText("Connect the watch to change these settings.")
        PercentSlider("Screen brightness", hardware.brightness, isConnected, viewModel::setBrightness)
        ChipPicker(
            "Screen timeout",
            SCREEN_TIMEOUTS_SEC.including(hardware.displayDurationSec)
                .map { it to if (it == Kw333Protocol.DISPLAY_ALWAYS_ON) "Always on" else "${it}s" },
            hardware.displayDurationSec, viewModel::setDisplayDuration, isConnected,
        )
        HorizontalDivider()
        SegmentedPicker(
            "Time format", listOf(false to "12h", true to "24h"),
            hardware.use24Hour, viewModel::setUse24Hour, isConnected,
        )
        SegmentedPicker(
            "Distance units", listOf(false to "km", true to "mi"),
            hardware.useImperialUnits, viewModel::setImperialUnits, isConnected,
        )
        SegmentedPicker(
            "Weather unit", listOf(false to "°C", true to "°F"),
            hardware.useFahrenheit, viewModel::setFahrenheit, isConnected,
        )
        HorizontalDivider()
        HeartRateAlertPicker(hardware, isConnected, viewModel::setHeartRateAlarm)
        HorizontalDivider()
        ActionRow(
            "User profile & step goal", "Used by the watch for calories and distance", Icons.Default.Person,
            action = if (isProfileBusy) "Reading…" else "Edit",
            enabled = isConnected && !isProfileBusy,
            onAction = viewModel::editProfile,
        )
        if (showOptional) {
            HorizontalDivider()
            SupportingText("Some watch firmware does not have these settings.")
            SegmentedPicker(
                "Worn on", listOf(false to "Left wrist", true to "Right wrist"),
                hardware.wearRightWrist, viewModel::setWearRightWrist, isConnected,
            )
            SegmentedPicker(
                "Vibration", listOf(0 to "Off", 1 to "Low", 2 to "Medium", 3 to "High"),
                hardware.vibrationLevel, viewModel::setVibrationLevel, isConnected,
            )
            PercentSlider("Watch volume", hardware.volumeLevel, isConnected, viewModel::setVolume)
        }
        TextButton(onClick = { showOptional = !showOptional }) {
            Text(if (showOptional) "Show less" else "More hardware settings")
        }
    }
}

/** The options plus the watch's own value, which may be one that the app does not offer. */
private fun List<Int>.including(current: Int?): List<Int> = (this + listOfNotNull(current)).distinct().sorted()

/** Follows the finger and calls [onSet] on release. */
@Composable
private fun PercentSlider(title: String, percent: Int?, enabled: Boolean, onSet: (Int) -> Unit) {
    var dragged by remember { mutableStateOf<Float?>(null) }
    val shown = dragged?.roundToInt() ?: percent
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f))
            Text(
                if (shown == null) "Not read" else "$shown%",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = dragged ?: (percent ?: 0).toFloat().coerceIn(0f, 100f),
            onValueChange = { dragged = it },
            modifier = Modifier.semantics { contentDescription = title },
            enabled = enabled,
            valueRange = 0f..100f,
            onValueChangeFinished = {
                dragged?.let { onSet(it.roundToInt()) }
                dragged = null
            },
        )
    }
}

@Composable
private fun HeartRateAlertPicker(
    hardware: WatchHardwareSettings,
    isConnected: Boolean,
    onChange: (enabled: Boolean, highBpm: Int) -> Unit,
) {
    val isOn = hardware.hrAlarmEnabled == true
    // A watch that never had an alert may report a limit of 0.
    val highBpm = hardware.hrAlarmHighBpm?.takeIf { it >= 100 } ?: DEFAULT_HIGH_BPM
    SwitchRow(
        "Heart rate alert", isOn, { onChange(it, highBpm) },
        supporting = if (isOn) "Alerts above $highBpm bpm" else "Alerts when your heart rate is high",
        enabled = isConnected,
    )
    if (isOn) {
        ChipPicker(
            "Alert above (bpm)", HIGH_BPM_OPTIONS.including(highBpm).map { it to "$it" },
            highBpm, { onChange(true, it) }, isConnected,
        )
    }
}

@Composable
private fun ProfileDialog(
    editor: ProfileEditor,
    stepGoal: Int,
    isSaving: Boolean,
    onSave: (info: WatchUserInfo, stepGoal: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val today = remember { LocalDate.now() }
    val info = editor.info
    // The watch reports 0 for values that were never set.
    fun initial(value: Int?) = value?.takeIf { it > 0 }?.toString().orEmpty()
    var gender by rememberSaveable { mutableStateOf(info?.gender ?: Gender.UNKNOWN) }
    var birthYear by rememberSaveable {
        mutableStateOf(initial(info?.birthDate?.year ?: info?.age?.takeIf { it > 0 }?.let { today.year - it }))
    }
    var height by rememberSaveable { mutableStateOf(initial(info?.heightCm)) }
    var weight by rememberSaveable { mutableStateOf(initial(info?.weightKg)) }
    var goal by rememberSaveable { mutableStateOf(stepGoal.toString()) }

    // Only the year is asked for, so the watch's own day and month are kept if it has them.
    val birthDate = birthYear.toIntOrNull()?.takeIf { it in 1900..today.year }
        ?.let { (info?.birthDate ?: LocalDate.of(it, 1, 1)).withYear(it) }
    val age = birthDate?.let { Period.between(it, today).years }?.takeIf { it in AGE_RANGE }
    val heightCm = height.toIntOrNull()?.takeIf { it in HEIGHT_RANGE_CM }
    val weightKg = weight.toIntOrNull()?.takeIf { it in WEIGHT_RANGE_KG }
    val steps = goal.toIntOrNull()?.takeIf { it in STEP_GOAL_RANGE }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("User profile") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SegmentedPicker(
                    "Gender",
                    listOf(Gender.MALE to "Male", Gender.FEMALE to "Female", Gender.UNKNOWN to "Not set"),
                    gender, { gender = it },
                )
                NumberField("Birth year", birthYear, isValid = age != null) { birthYear = it }
                NumberField("Height (cm)", height, isValid = heightCm != null) { height = it }
                NumberField("Weight (kg)", weight, isValid = weightKg != null) { weight = it }
                NumberField("Daily step goal", goal, isValid = steps != null) { goal = it }
                SupportingText("The goal is rounded to the nearest 100 and also used in the app.")
                if (editor.error != null) ErrorText(editor.error)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (age != null && heightCm != null && weightKg != null && steps != null) {
                        onSave(WatchUserInfo(gender, age, heightCm, weightKg, birthDate), steps)
                    }
                },
                enabled = !isSaving && age != null && heightCm != null && weightKg != null && steps != null,
            ) { Text(if (isSaving) "Sending…" else "Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Marks a filled-in value that is not valid; an empty field is only incomplete. */
@Composable
private fun NumberField(label: String, value: String, isValid: Boolean, onChange: (String) -> Unit) = OutlinedTextField(
    value,
    { text -> onChange(text.filter { it in '0'..'9' }.take(6)) },
    Modifier.fillMaxWidth(),
    label = { Text(label) },
    isError = value.isNotEmpty() && !isValid,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    singleLine = true,
)

// endregion
// region Language and lock

@Composable
private fun LanguageAndLockCard(
    hardware: WatchHardwareSettings,
    isConnected: Boolean,
    onLanguage: (code: Int) -> Unit,
    onPasscode: (enabled: Boolean, pin: String) -> Unit,
) {
    var pickingLanguage by rememberSaveable { mutableStateOf(false) }
    var enteringPin by rememberSaveable { mutableStateOf(false) }
    val isLocked = hardware.passcodeEnabled == true
    SectionCard("Language & lock", Icons.Default.Language) {
        if (!isConnected) SupportingText("Connect the watch to change these settings.")
        ActionRow(
            "Watch language",
            hardware.languageCode?.let { WatchLanguages.displayName(it) } ?: "Not read",
            Icons.Default.Translate, "Change", isConnected,
        ) { pickingLanguage = true }
        HorizontalDivider()
        SwitchRow(
            "Watch passcode lock", isLocked,
            // Turning it on needs a PIN first, so the switch only moves once that is entered.
            { if (it) enteringPin = true else onPasscode(false, "") },
            supporting = when (hardware.passcodeEnabled) {
                null -> "Not read"
                true -> "The watch asks for your PIN"
                false -> "Protect the watch with a 4-digit PIN"
            },
            enabled = isConnected,
        )
        if (isLocked) {
            TextButton(onClick = { enteringPin = true }, enabled = isConnected) { Text("Change PIN") }
        }
    }
    if (pickingLanguage) {
        LanguageDialog(
            codes = hardware.supportedLanguages.ifEmpty { COMMON_LANGUAGES },
            selected = hardware.languageCode,
            onSelect = {
                pickingLanguage = false
                if (it != hardware.languageCode) onLanguage(it)
            },
            onDismiss = { pickingLanguage = false },
        )
    }
    if (enteringPin) {
        PinDialog(
            onSave = {
                enteringPin = false
                onPasscode(true, it)
            },
            onDismiss = { enteringPin = false },
        )
    }
}

@Composable
private fun LanguageDialog(codes: List<Int>, selected: Int?, onSelect: (Int) -> Unit, onDismiss: () -> Unit) {
    val options = remember(codes) { codes.map { it to WatchLanguages.displayName(it) }.sortedBy { it.second } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Watch language") },
        text = {
            LazyColumn(Modifier.selectableGroup()) {
                items(options, key = { it.first }) { (code, name) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(code == selected, role = Role.RadioButton) { onSelect(code) }
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = code == selected, onClick = null)
                        Text(name)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Asks twice, because a typing mistake in a hidden PIN would lock the user out of the watch. */
@Composable
private fun PinDialog(onSave: (pin: String) -> Unit, onDismiss: () -> Unit) {
    // Not saveable, because the system may write saved state to disk.
    var pin by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    val isComplete = pin.length == Kw333Protocol.PASSCODE_LENGTH
    val differs = repeated.length == Kw333Protocol.PASSCODE_LENGTH && repeated != pin
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Watch PIN") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PinField("${Kw333Protocol.PASSCODE_LENGTH}-digit PIN", pin) { pin = it }
                PinField("Repeat PIN", repeated, error = if (differs) "The PINs do not match" else null) { repeated = it }
                Text("Remember this PIN — forgetting it requires a factory reset on the watch.")
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(pin) }, enabled = isComplete && repeated == pin) { Text("Set PIN") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PinField(label: String, value: String, error: String? = null, onChange: (String) -> Unit) =
    OutlinedTextField(
        value,
        { text -> onChange(text.filter { it in '0'..'9' }.take(Kw333Protocol.PASSCODE_LENGTH)) },
        Modifier.fillMaxWidth(),
        label = { Text(label) },
        supportingText = error?.let { { Text(it) } },
        isError = error != null,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        singleLine = true,
    )

// endregion
// region Sensor polling

@Composable
private fun MonitoringCard(
    settings: UserSettings,
    isApplying: Boolean,
    onEdit: (suspend UserPreferences.() -> Unit) -> Unit,
    onSedentarySchedule: (ReminderSchedule) -> Unit,
    onDrinkWaterSchedule: (ReminderSchedule) -> Unit,
    onApply: () -> Unit,
) {
    SectionCard("Sensor polling & reminders", Icons.Default.MonitorHeart) {
        SupportingText("Longer intervals and fewer features save watch battery.")
        IntervalPicker("Heart rate", settings.hrIntervalMin) { onEdit { setHrIntervalMin(it) } }
        IntervalPicker("SpO2", settings.spo2IntervalMin) { onEdit { setSpo2IntervalMin(it) } }
        IntervalPicker("Stress", settings.stressIntervalMin) { onEdit { setStressIntervalMin(it) } }
        HorizontalDivider()
        SwitchRow("Auto-detect workouts", settings.autoWorkoutDetect, { onEdit { setAutoWorkoutDetect(it) } })
        HorizontalDivider()
        ReminderRow(
            "Sedentary reminder", settings.sedentarySchedule,
            onToggle = { onEdit { setSedentaryReminder(it) } }, onSave = onSedentarySchedule,
        )
        ReminderRow(
            "Drink water reminder", settings.drinkWaterSchedule,
            onToggle = { onEdit { setDrinkWaterReminder(it) } }, onSave = onDrinkWaterSchedule,
        )
        Button(onClick = onApply, Modifier.fillMaxWidth(), enabled = !isApplying) {
            Text(if (isApplying) "Applying…" else "Apply to Watch")
        }
    }
}

@Composable
private fun ReminderRow(
    title: String,
    schedule: ReminderSchedule,
    onToggle: (Boolean) -> Unit,
    onSave: (ReminderSchedule) -> Unit,
) {
    var isEditing by rememberSaveable { mutableStateOf(false) }
    Column {
        val start = formatMinuteOfDay(schedule.startHour * 60 + schedule.startMinute)
        val end = formatMinuteOfDay(schedule.endHour * 60 + schedule.endMinute)
        SwitchRow(
            title, schedule.enabled, onToggle,
            supporting = "Every ${schedule.intervalMinutes} min, $start to $end · ${describeDays(schedule.daysMask)}",
        )
        TextButton(
            onClick = { isEditing = true },
            Modifier.semantics { contentDescription = "Edit schedule: $title" },
        ) { Text("Edit schedule") }
    }
    if (isEditing) {
        ScheduleDialog(
            title, schedule,
            onSave = {
                isEditing = false
                onSave(it)
            },
            onDismiss = { isEditing = false },
        )
    }
}

private enum class ScheduleTime(val title: String) { START("Start time"), END("End time") }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleDialog(
    title: String,
    schedule: ReminderSchedule,
    onSave: (ReminderSchedule) -> Unit,
    onDismiss: () -> Unit,
) {
    var start by rememberSaveable { mutableIntStateOf(schedule.startHour * 60 + schedule.startMinute) }
    var end by rememberSaveable { mutableIntStateOf(schedule.endHour * 60 + schedule.endMinute) }
    var interval by rememberSaveable { mutableIntStateOf(schedule.intervalMinutes) }
    var daysMask by rememberSaveable { mutableIntStateOf(schedule.daysMask) }
    var picking by rememberSaveable { mutableStateOf<ScheduleTime?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ScheduleTime.entries.forEach { time ->
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(time.title)
                            OutlinedButton(onClick = { picking = time }, Modifier.fillMaxWidth()) {
                                Text(formatMinuteOfDay(if (time == ScheduleTime.START) start else end))
                            }
                        }
                    }
                }
                ChipPicker(
                    "Remind every", REMINDER_INTERVALS_MIN.including(interval).map { it to "$it min" },
                    interval, { interval = it },
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Days")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DayOfWeek.entries.forEach { day ->
                            FilterChip(
                                selected = daysMask and day.bit != 0,
                                onClick = { daysMask = daysMask xor day.bit },
                                label = { Text(day.shortName) },
                            )
                        }
                    }
                }
                when {
                    end <= start -> ErrorText("The end must be after the start.")
                    daysMask == 0 -> ErrorText("Choose at least one day.")
                }
                if (!schedule.enabled) SupportingText("This reminder is off. Turn it on with its switch.")
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        schedule.copy(
                            daysMask = daysMask,
                            startHour = start / 60,
                            startMinute = start % 60,
                            endHour = end / 60,
                            endMinute = end % 60,
                            intervalMinutes = interval,
                        ),
                    )
                },
                enabled = end > start && daysMask != 0,
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    picking?.let { time ->
        TimeDialog(
            title = time.title,
            initialMinuteOfDay = if (time == ScheduleTime.START) start else end,
            onConfirm = {
                if (time == ScheduleTime.START) start = it else end = it
                picking = null
            },
            onDismiss = { picking = null },
        )
    }
}

@Composable
private fun ErrorText(text: String) =
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

@Composable
private fun IntervalPicker(title: String, selected: Int, onSelect: (Int) -> Unit) = SegmentedPicker(
    "$title interval",
    INTERVALS_MIN.map { it to if (it == 0) "Off" else "${it}m" },
    selected,
    onSelect,
)

/** No segment is selected while [selected] is null. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T : Any> SegmentedPicker(
    title: String,
    options: List<Pair<T, String>>,
    selected: T?,
    onSelect: (T) -> Unit,
    enabled: Boolean = true,
) {
    // Large text does not fit into equal segments, but chips can wrap.
    if (LocalDensity.current.fontScale > 1.3f) {
        ChipPicker(title, options, selected, onSelect, enabled)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, (value, label) ->
                SegmentedButton(
                    selected = selected == value,
                    onClick = { onSelect(value) },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                    enabled = enabled,
                    icon = {},
                ) { Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T : Any> ChipPicker(
    title: String,
    options: List<Pair<T, String>>,
    selected: T?,
    onSelect: (T) -> Unit,
    enabled: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { (value, label) ->
                FilterChip(
                    selected = selected == value,
                    onClick = { onSelect(value) },
                    label = { Text(label) },
                    enabled = enabled,
                )
            }
        }
    }
}

// endregion
// region Watch system

@Composable
private fun SystemCard(isEnabled: Boolean, onReboot: () -> Unit, onReset: () -> Unit) {
    var confirmingReboot by rememberSaveable { mutableStateOf(false) }
    var confirmingReset by rememberSaveable { mutableStateOf(false) }
    val errorColor = MaterialTheme.colorScheme.error
    SectionCard("Watch system", Icons.Default.RestartAlt) {
        OutlinedButton(onClick = { confirmingReboot = true }, Modifier.fillMaxWidth(), enabled = isEnabled) {
            Text("Reboot watch")
        }
        OutlinedButton(
            onClick = { confirmingReset = true },
            Modifier.fillMaxWidth(),
            enabled = isEnabled,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = errorColor),
            border = if (isEnabled) BorderStroke(1.dp, errorColor) else ButtonDefaults.outlinedButtonBorder(false),
        ) { Text("Factory reset watch") }
    }
    if (confirmingReboot) {
        ConfirmDialog(
            title = "Reboot watch?",
            text = "The watch disconnects while it restarts.",
            confirm = "Reboot",
            onConfirm = onReboot,
            onDismiss = { confirmingReboot = false },
        )
    }
    if (confirmingReset) {
        ConfirmDialog(
            title = "Factory reset watch?",
            text = "This erases all data and settings on the watch. It cannot be undone.",
            confirm = "Erase and reset",
            onConfirm = onReset,
            onDismiss = { confirmingReset = false },
        )
    }
}

// endregion
