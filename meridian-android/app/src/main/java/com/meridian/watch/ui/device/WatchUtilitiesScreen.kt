package com.meridian.watch.ui.device

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sos
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.meridian.watch.ble.Kw333Protocol
import com.meridian.watch.ble.ReminderSchedule
import com.meridian.watch.ble.WatchHardwareSettings
import com.meridian.watch.data.db.FavoriteContact
import com.meridian.watch.data.db.WatchAlarm
import com.meridian.watch.ui.common.ConfirmDialog
import com.meridian.watch.ui.common.InitialAvatar
import com.meridian.watch.ui.common.MessageEffect
import com.meridian.watch.ui.common.SectionCard
import com.meridian.watch.ui.common.SupportingText
import com.meridian.watch.ui.common.TimeDialog
import com.meridian.watch.ui.common.formatMinuteOfDay
import com.meridian.watch.ui.common.isGranted
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

private const val WEEKDAYS_MASK = 0b0011111
private const val EVERY_DAY_MASK = 0b1111111

/** Content that the app sends to the watch: alarms, contacts and weather. */
@Composable
fun WatchUtilitiesScreen(onBack: () -> Unit, viewModel: DeviceViewModel = viewModel()) {
    val loadedSettings by viewModel.settings.collectAsStateWithLifecycle()
    val alarms by viewModel.alarms.collectAsStateWithLifecycle()
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val forecast by viewModel.forecast.collectAsStateWithLifecycle()
    val running by viewModel.running.collectAsStateWithLifecycle()
    val hardware by viewModel.hardware.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val settings = loadedSettings

    MessageEffect(viewModel.messages, snackbar)

    DeviceSubScreen("Alarms, Contacts & Weather", snackbar, onBack) {
        if (settings == null) return@DeviceSubScreen
        item("alarms") {
            AlarmsCard(
                alarms,
                isSyncing = DeviceAction.SYNC_ALARMS in running,
                isLoading = DeviceAction.LOAD_ALARMS in running,
                onSave = viewModel::saveAlarm,
                onDelete = viewModel::deleteAlarm,
                onSync = viewModel::syncAlarms,
                onLoad = viewModel::loadAlarms,
                onImport = viewModel::importNextPhoneAlarm,
            )
        }
        item("contacts") { ContactsCard(contacts, hardware, running, viewModel) }
        item("weather") {
            WeatherCard(
                settings, forecast,
                isLoading = DeviceAction.WEATHER in running,
                onEnabledChange = viewModel::setWeatherEnabled,
                onLocationChange = viewModel::setWeatherLocation,
            )
        }
    }
}

// region Alarms

@Composable
private fun AlarmsCard(
    alarms: List<WatchAlarm>,
    isSyncing: Boolean,
    isLoading: Boolean,
    onSave: (WatchAlarm) -> Unit,
    onDelete: (WatchAlarm) -> Unit,
    onSync: () -> Unit,
    onLoad: () -> Unit,
    onImport: () -> Unit,
) {
    var edited by remember { mutableStateOf<WatchAlarm?>(null) }
    var confirmingLoad by rememberSaveable { mutableStateOf(false) }
    val isBusy = isSyncing || isLoading
    SectionCard("Watch alarms", Icons.Default.Alarm, trailing = { SupportingText("${alarms.size} of ${Kw333Protocol.MAX_ALARMS}") }) {
        alarms.forEach { alarm ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClickLabel = "Edit alarm") { edited = alarm },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val time = formatMinuteOfDay(alarm.hour * 60 + alarm.minute)
                Column(Modifier.weight(1f)) {
                    Text(time, style = MaterialTheme.typography.titleLarge)
                    SupportingText(listOf(alarm.label, describeDays(alarm.daysMask)).filter(String::isNotEmpty).joinToString())
                }
                Switch(
                    checked = alarm.enabled,
                    onCheckedChange = { onSave(alarm.copy(enabled = it)) },
                    modifier = Modifier.semantics { contentDescription = "Alarm $time" },
                )
                IconButton(onClick = { onDelete(alarm) }) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete alarm $time")
                }
            }
        }
        val freeSlot = (0 until Kw333Protocol.MAX_ALARMS).firstOrNull { slot -> alarms.none { it.slotIndex == slot } }
        OutlinedButton(
            onClick = {
                if (freeSlot != null) {
                    edited = WatchAlarm(slotIndex = freeSlot, hour = 7, minute = 0, daysMask = WEEKDAYS_MASK)
                }
            },
            Modifier.fillMaxWidth(),
            enabled = freeSlot != null,
        ) { Text("Add alarm") }
        OutlinedButton(onClick = onImport, Modifier.fillMaxWidth(), enabled = !isLoading) {
            Text("Import next phone alarm")
        }
        OutlinedButton(
            // Alarms that exist only in the app would be lost without a warning.
            onClick = { if (alarms.isEmpty()) onLoad() else confirmingLoad = true },
            Modifier.fillMaxWidth(),
            enabled = !isBusy,
        ) { Text(if (isLoading) "Loading…" else "Load from Watch") }
        Button(onClick = onSync, Modifier.fillMaxWidth(), enabled = !isBusy) {
            Text(if (isSyncing) "Sending…" else "Sync Alarms to Watch")
        }
        SupportingText(
            "The watch holds up to ${Kw333Protocol.MAX_ALARMS} alarms. While it is connected, every change here " +
                "replaces all of them with this list. Load alarms set on the watch first to keep them.",
        )
    }
    if (confirmingLoad) {
        ConfirmDialog(
            title = "Load alarms from the watch?",
            text = "This replaces the alarms in this list with those on the watch.",
            confirm = "Load",
            onConfirm = onLoad,
            onDismiss = { confirmingLoad = false },
        )
    }
    edited?.let { alarm ->
        AlarmDialog(
            alarm,
            onSave = {
                edited = null
                onSave(it)
            },
            onDismiss = { edited = null },
        )
    }
}

internal fun describeDays(mask: Int): String = when (mask and EVERY_DAY_MASK) {
    0 -> "Once"
    EVERY_DAY_MASK -> "Every day"
    WEEKDAYS_MASK -> "Weekdays"
    else -> DayOfWeek.entries.filter { mask and it.bit != 0 }.joinToString { it.shortName }
}

/** Bit 0 is Monday, as [WatchAlarm.daysMask] and [ReminderSchedule.daysMask] define. */
internal val DayOfWeek.bit: Int get() = 1 shl (value - 1)
internal val DayOfWeek.shortName: String get() = getDisplayName(TextStyle.SHORT, Locale.getDefault())

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmDialog(alarm: WatchAlarm, onSave: (WatchAlarm) -> Unit, onDismiss: () -> Unit) {
    var minuteOfDay by remember { mutableIntStateOf(alarm.hour * 60 + alarm.minute) }
    var daysMask by remember { mutableIntStateOf(alarm.daysMask) }
    var label by remember { mutableStateOf(alarm.label) }
    var pickingTime by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Alarm") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { pickingTime = true }, Modifier.fillMaxWidth()) {
                    Text(formatMinuteOfDay(minuteOfDay), style = MaterialTheme.typography.headlineMedium)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DayOfWeek.entries.forEach { day ->
                        FilterChip(
                            selected = daysMask and day.bit != 0,
                            onClick = { daysMask = daysMask xor day.bit },
                            label = { Text(day.shortName) },
                        )
                    }
                }
                if (daysMask == 0) SupportingText("Without a day, the alarm rings once.")
                OutlinedTextField(label, { label = it }, label = { Text("Label") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        alarm.copy(
                            hour = minuteOfDay / 60,
                            minute = minuteOfDay % 60,
                            daysMask = daysMask,
                            enabled = true,
                            label = label.trim(),
                        ),
                    )
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
    if (pickingTime) {
        TimeDialog(
            title = "Alarm time",
            initialMinuteOfDay = minuteOfDay,
            onConfirm = {
                minuteOfDay = it
                pickingTime = false
            },
            onDismiss = { pickingTime = false },
        )
    }
}

// endregion
// region Contacts

@Composable
private fun ContactsCard(
    contacts: List<FavoriteContact>,
    hardware: WatchHardwareSettings,
    running: Set<DeviceAction>,
    viewModel: DeviceViewModel,
) {
    val isSyncing = DeviceAction.SYNC_CONTACTS in running
    var editingEmergency by rememberSaveable { mutableStateOf(false) }
    // Kept after sending, so that a failed attempt does not have to be typed again.
    var emergencyName by rememberSaveable { mutableStateOf(hardware.emergencyContactName.orEmpty()) }
    var emergencyPhone by rememberSaveable { mutableStateOf(hardware.emergencyContactPhone.orEmpty()) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) result.data?.data?.let(viewModel::addContact)
    }
    val emergencyPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            viewModel.readPickedContact(uri) {
                emergencyName = it.name
                emergencyPhone = it.phoneNumber
            }
        }
    }
    val phoneContacts by viewModel.phoneContacts.collectAsStateWithLifecycle()
    val isLoadingContacts = DeviceAction.LOAD_CONTACTS in running
    val context = LocalContext.current
    val requestContacts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            viewModel.openContactImport()
        } else {
            // Android stops showing its dialog after repeated refusals, so name the ways that still work.
            viewModel.showMessage("Allow contacts in the app's settings to import, or use Add contact")
        }
    }
    fun pickWith(launcher: ActivityResultLauncher<Intent>) = try {
        launcher.launch(DeviceViewModel.pickContactIntent())
    } catch (_: ActivityNotFoundException) {
        viewModel.showMessage("No contacts app is installed")
    }

    SectionCard(
        "Favorite contacts",
        Icons.Default.Contacts,
        trailing = { SupportingText("${contacts.size} of ${Kw333Protocol.MAX_CONTACTS}") },
    ) {
        contacts.forEach { contact ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                InitialAvatar(contact.name)
                Column(Modifier.weight(1f)) {
                    Text(contact.name)
                    SupportingText(contact.phoneNumber)
                }
                IconButton(onClick = { viewModel.deleteContact(contact) }) {
                    Icon(Icons.Default.Delete, contentDescription = "Remove ${contact.name}")
                }
            }
        }
        val hasRoom = contacts.size < Kw333Protocol.MAX_CONTACTS
        OutlinedButton(onClick = { pickWith(picker) }, Modifier.fillMaxWidth(), enabled = hasRoom) {
            Text("Add contact")
        }
        OutlinedButton(
            onClick = {
                if (context.isGranted(Manifest.permission.READ_CONTACTS)) {
                    viewModel.openContactImport()
                } else {
                    requestContacts.launch(Manifest.permission.READ_CONTACTS)
                }
            },
            Modifier.fillMaxWidth(),
            enabled = hasRoom && !isLoadingContacts,
        ) { Text(if (isLoadingContacts) "Loading…" else "Import from phone") }
        Button(onClick = viewModel::syncContacts, Modifier.fillMaxWidth(), enabled = !isSyncing) {
            Text(if (isSyncing) "Sending…" else "Sync Contacts to Watch")
        }
        SupportingText("Changes are sent by themselves while the watch is connected. Sync after editing without it.")
        HorizontalDivider()
        val isSending = DeviceAction.EMERGENCY_CONTACT in running
        ActionRow(
            "Emergency (SOS) contact",
            // The watch cannot report this contact, so the app only knows what it sent itself.
            hardware.emergencyContactPhone
                ?.let { listOfNotNull(hardware.emergencyContactName?.ifEmpty { null }, it).joinToString(" · ") }
                ?: "Not sent since the app started",
            Icons.Default.Sos,
            action = if (isSending) "Sending…" else "Edit",
            enabled = !isSending,
            onAction = { editingEmergency = true },
        )
    }
    phoneContacts?.let { choices ->
        ContactImportSheet(
            choices,
            favorites = contacts,
            onImport = viewModel::importContacts,
            onDismiss = viewModel::closeContactImport,
        )
    }
    if (editingEmergency) {
        EmergencyContactDialog(
            name = emergencyName,
            phone = emergencyPhone,
            onNameChange = { emergencyName = it },
            onPhoneChange = { emergencyPhone = it },
            onPick = { pickWith(emergencyPicker) },
            onSend = {
                editingEmergency = false
                viewModel.setEmergencyContact(emergencyName, emergencyPhone)
            },
            onRemove = {
                editingEmergency = false
                emergencyName = ""
                emergencyPhone = ""
                viewModel.setEmergencyContact("", "")
            },
            onDismiss = { editingEmergency = false },
        )
    }
}

/** [choices] have normalized numbers. Those already among the [favorites] are shown as checked and count too. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContactImportSheet(
    choices: List<FavoriteContact>,
    favorites: List<FavoriteContact>,
    onImport: (List<FavoriteContact>) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf(emptySet<String>()) }
    val known = remember(favorites) { favorites.map { Kw333Protocol.normalizePhone(it.phoneNumber) }.toSet() }
    val shown = remember(choices, query) { choices.filter { it.matches(query.trim()) } }
    val total = favorites.size + selected.size
    val isFull = total >= Kw333Protocol.MAX_CONTACTS

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(
            // A fixed height keeps the sheet from jumping while the search narrows the list.
            Modifier
                .fillMaxHeight(0.9f)
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding()
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Import from phone", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                Text(
                    "$total / ${Kw333Protocol.MAX_CONTACTS} selected",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.run { if (isFull) primary else onSurfaceVariant },
                )
            }
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth(),
                placeholder = { Text("Search name or number") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
            )
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                if (shown.isEmpty()) item { SupportingText("No contact matches this search.") }
                items(shown, key = { it.phoneNumber }) { contact ->
                    val phone = contact.phoneNumber
                    val isKnown = phone in known
                    val isChecked = isKnown || phone in selected
                    val isEnabled = !isKnown && (isChecked || !isFull)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .toggleable(value = isChecked, enabled = isEnabled, role = Role.Checkbox) { checked ->
                                selected = if (checked) selected + phone else selected - phone
                            }
                            .heightIn(min = 56.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        InitialAvatar(contact.name)
                        Column(Modifier.weight(1f)) {
                            Text(contact.name)
                            SupportingText(if (isKnown) "$phone · Already a favorite" else phone)
                        }
                        Checkbox(checked = isChecked, onCheckedChange = null, enabled = isEnabled)
                    }
                }
            }
            Button(
                onClick = { onImport(choices.filter { it.phoneNumber in selected }) },
                Modifier.fillMaxWidth(),
                enabled = selected.isNotEmpty(),
            ) { Text(if (selected.isEmpty()) "Import" else "Import ${selected.size}") }
        }
    }
}

/** Finds numbers however they are typed, but only if [query] cannot be a name. */
private fun FavoriteContact.matches(query: String): Boolean {
    if (name.contains(query, ignoreCase = true)) return true
    val digits = Kw333Protocol.normalizePhone(query)
    return digits.isNotEmpty() && query.none(Char::isLetter) && phoneNumber.contains(digits)
}

@Composable
private fun EmergencyContactDialog(
    name: String,
    phone: String,
    onNameChange: (String) -> Unit,
    onPhoneChange: (String) -> Unit,
    onPick: () -> Unit,
    onSend: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isValid = Kw333Protocol.normalizePhone(phone).length in 1..Kw333Protocol.MAX_EMERGENCY_PHONE_BYTES
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Emergency (SOS) contact") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onPick, Modifier.fillMaxWidth()) { Text("Pick from contacts") }
                OutlinedTextField(
                    name, onNameChange, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true,
                )
                OutlinedTextField(
                    phone, onPhoneChange, Modifier.fillMaxWidth(),
                    label = { Text("Phone number") },
                    isError = phone.isNotEmpty() && !isValid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    singleLine = true,
                )
                TextButton(onClick = onRemove) { Text("Remove from watch") }
            }
        },
        confirmButton = { TextButton(onClick = onSend, enabled = isValid) { Text("Send to watch") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// endregion
