package com.meridian.watch.ui.notifications

import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.meridian.watch.data.db.AppNotificationRule
import com.meridian.watch.data.db.NotificationLogEntry
import com.meridian.watch.data.prefs.DndSyncMode
import com.meridian.watch.notifications.MeridianNotificationListener
import com.meridian.watch.notifications.NotificationRuleEngine
import com.meridian.watch.ui.common.GroupRow
import com.meridian.watch.ui.common.InitialAvatar
import com.meridian.watch.ui.common.MessageEffect
import com.meridian.watch.ui.common.Pill
import com.meridian.watch.ui.common.SectionCard
import com.meridian.watch.ui.common.SectionHeader
import com.meridian.watch.ui.common.SupportingText
import com.meridian.watch.ui.common.SwitchRow
import com.meridian.watch.ui.common.TimeDialog
import com.meridian.watch.ui.common.formatMinuteOfDay
import com.meridian.watch.ui.common.hasNotificationAccess
import com.meridian.watch.ui.common.openNotificationAccessSettings
import com.meridian.watch.ui.common.relativeTime
import com.meridian.watch.ui.common.rememberNowMs
import com.meridian.watch.ui.theme.meridianColors
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class NotificationTab(val label: String) { APPS("Apps"), REPLIES("Replies"), LOG("Log") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(viewModel: NotificationsViewModel = viewModel()) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val log by viewModel.log.collectAsStateWithLifecycle()
    val nowMs by rememberNowMs()
    val snackbar = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableStateOf(NotificationTab.APPS) }
    var editedPackage by rememberSaveable { mutableStateOf<String?>(null) }
    var hasAccess by remember { mutableStateOf(context.hasNotificationAccess()) }

    MessageEffect(viewModel.messages, snackbar)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { hasAccess = context.hasNotificationAccess() }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Notifications") }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            if (!hasAccess) {
                item("access") {
                    SectionCard(
                        "Notification access is off",
                        Icons.Default.NotificationsOff,
                        Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        SupportingText("Phone notifications cannot reach the watch until you allow access.")
                        Button(onClick = context::openNotificationAccessSettings) { Text("Allow access") }
                    }
                }
            }
            item("test") {
                Button(
                    onClick = viewModel::sendTestNotification,
                    Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 52.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, Modifier.size(18.dp))
                    Text("Send Test Notification", Modifier.padding(start = 8.dp))
                }
            }
            item("tabs") { TabSelector(tab, onSelect = { tab = it }) }
            when (tab) {
                NotificationTab.APPS -> {
                    item("forwarding") {
                        ForwardingTogglesCard(
                            appNotifications = settings?.appNotificationsEnabled ?: true,
                            callNotifications = settings?.callNotificationsEnabled ?: true,
                            onAppNotificationsChange = viewModel::setAppNotificationsEnabled,
                            onCallNotificationsChange = viewModel::setCallNotificationsEnabled,
                        )
                    }
                    item("dnd") { DndCard(settings?.dndSyncMode, viewModel::setDndSyncMode) }
                    appRules(
                        rules, query, viewModel::setQuery,
                        onToggle = { rule, enabled -> viewModel.updateRule(rule) { it.copy(enabled = enabled) } },
                        onOpen = { editedPackage = it.packageName },
                    )
                }
                NotificationTab.REPLIES -> settings?.let {
                    quickReplies(it.quickReplies, viewModel::updateQuickReplies, viewModel::syncQuickReplies)
                }
                NotificationTab.LOG -> deliveryLog(log, nowMs, viewModel::clearLog)
            }
        }
    }

    // The search may hide the edited app, but only while its sheet is closed.
    val edited = rules?.firstOrNull { it.packageName == editedPackage }
    if (edited != null) {
        RuleSheet(edited, onChange = { viewModel.updateRule(edited, it) }, onDismiss = { editedPackage = null })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TabSelector(selected: NotificationTab, onSelect: (NotificationTab) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        NotificationTab.entries.forEachIndexed { index, tab ->
            SegmentedButton(
                selected = tab == selected,
                onClick = { onSelect(tab) },
                shape = SegmentedButtonDefaults.itemShape(index, NotificationTab.entries.size),
                icon = {},
            ) { Text(tab.label, maxLines = 1) }
        }
    }
}

@Composable
private fun ForwardingTogglesCard(
    appNotifications: Boolean,
    callNotifications: Boolean,
    onAppNotificationsChange: (Boolean) -> Unit,
    onCallNotificationsChange: (Boolean) -> Unit,
) {
    SectionCard(
        "Watch alerts",
        Icons.Default.Notifications,
        Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Default.Notifications, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text("Notifications", style = MaterialTheme.typography.bodyLarge)
                SupportingText("Forward app alerts to the watch independently of calls")
            }
            Switch(checked = appNotifications, onCheckedChange = onAppNotificationsChange)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Default.Call, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text("Calls", style = MaterialTheme.typography.bodyLarge)
                SupportingText("Alert on the watch for incoming and missed calls")
            }
            Switch(checked = callNotifications, onCheckedChange = onCallNotificationsChange)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DndCard(mode: DndSyncMode?, onModeChange: (DndSyncMode) -> Unit) {
    var showDetails by rememberSaveable { mutableStateOf(false) }
    SectionCard(
        "Do Not Disturb sync",
        Icons.Default.DoNotDisturbOn,
        Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
        trailing = {
            IconButton(onClick = { showDetails = !showDetails }) {
                Icon(Icons.Outlined.Info, contentDescription = "How Do Not Disturb sync works")
            }
        },
    ) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            DndSyncMode.entries.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = option == mode,
                    onClick = { onModeChange(option) },
                    shape = SegmentedButtonDefaults.itemShape(index, DndSyncMode.entries.size),
                    icon = {},
                ) {
                    Text(
                        when (option) {
                            DndSyncMode.OFF -> "Off"
                            DndSyncMode.PHONE_TO_WATCH -> "Phone → Watch"
                            DndSyncMode.TWO_WAY -> "Two-way"
                        },
                        maxLines = 1,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
        SupportingText("Holds notifications back while the phone is in Do Not Disturb.")
        if (showDetails) {
            SupportingText(
                "This watch has no Do Not Disturb command, so its own setting stays as it is. It does not report " +
                    "that setting either, so Two-way currently works like Phone → Watch.",
            )
        }
    }
}

// region Apps

private fun LazyListScope.appRules(
    rules: List<AppNotificationRule>?,
    query: String,
    onQueryChange: (String) -> Unit,
    onToggle: (AppNotificationRule, Boolean) -> Unit,
    onOpen: (AppNotificationRule) -> Unit,
) {
    item("search") {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            placeholder = { Text("Search apps") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Default.Clear, contentDescription = "Clear search")
                    }
                }
            },
            singleLine = true,
        )
    }
    if (rules == null) {
        item("loading") {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        return
    }
    if (rules.isEmpty()) {
        item("empty") { SupportingText("No app matches your search.", Modifier.padding(horizontal = 16.dp)) }
    }
    itemsIndexed(rules, key = { _, rule -> "app:${rule.packageName}" }) { index, rule ->
        GroupRow(
            rule.appLabel, index, rules.size,
            Modifier.padding(horizontal = 16.dp, vertical = 1.dp),
            supporting = summarize(rule),
            leading = { AppIcon(rule.packageName, rule.appLabel) },
            trailing = {
                Switch(
                    checked = rule.enabled,
                    onCheckedChange = { onToggle(rule, it) },
                    modifier = Modifier.semantics { contentDescription = "Forward ${rule.appLabel}" },
                )
            },
            onClickLabel = "Edit rules",
            onClick = { onOpen(rule) },
        )
    }
}

private fun summarize(rule: AppNotificationRule): String {
    val parts = buildList {
        if (rule.allowKeywordsCsv.isNotBlank()) add("allow keywords")
        if (rule.muteKeywordsCsv.isNotBlank()) add("mute keywords")
        if (rule.onlyWhenScreenOff) add("screen off only")
        if (rule.quietStartMinute != rule.quietEndMinute) add("quiet hours")
        if (rule.minCooldownSeconds > 0) add("${rule.minCooldownSeconds} s cooldown")
    }
    return if (parts.isEmpty()) "No extra rules" else parts.joinToString().replaceFirstChar(Char::uppercase)
}

/** Shows the first letter of [label] until the icon is loaded, or for good if the app has none. */
@Composable
private fun AppIcon(packageName: String, label: String) {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(null, packageName) {
        value = withContext(Dispatchers.IO) {
            try {
                context.packageManager.getApplicationIcon(packageName).toBitmap(96, 96).asImageBitmap()
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
        }
    }
    val loaded = icon
    if (loaded == null) {
        InitialAvatar(label)
    } else {
        Image(loaded, contentDescription = null, Modifier.size(40.dp).clip(CircleShape))
    }
}

private const val DEFAULT_QUIET_START = 22 * 60
private const val DEFAULT_QUIET_END = 7 * 60
private val COOLDOWN_SECONDS = listOf(0, 10, 30, 60, 300)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun RuleSheet(
    rule: AppNotificationRule,
    onChange: ((AppNotificationRule) -> AppNotificationRule) -> Unit,
    onDismiss: () -> Unit,
) {
    val hasQuietHours = rule.quietStartMinute != rule.quietEndMinute
    var editingStart by remember { mutableStateOf(false) }
    var editingEnd by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(true)) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding()
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(rule.appLabel, style = MaterialTheme.typography.titleLarge)
            KeywordEditor(
                title = "Only forward if it contains",
                supporting = "Leave empty to forward everything.",
                csv = rule.allowKeywordsCsv,
                onChange = { edit -> onChange { it.copy(allowKeywordsCsv = edit(it.allowKeywordsCsv)) } },
            )
            KeywordEditor(
                title = "Never forward if it contains",
                supporting = "Takes priority over the list above.",
                csv = rule.muteKeywordsCsv,
                onChange = { edit -> onChange { it.copy(muteKeywordsCsv = edit(it.muteKeywordsCsv)) } },
            )
            HorizontalDivider()
            SwitchRow(
                "Only when phone screen is off",
                rule.onlyWhenScreenOff,
                { on -> onChange { it.copy(onlyWhenScreenOff = on) } },
            )
            SwitchRow(
                "Quiet hours",
                hasQuietHours,
                { on ->
                    onChange {
                        // Equal times mean that quiet hours are off.
                        it.copy(
                            quietStartMinute = if (on) DEFAULT_QUIET_START else 0,
                            quietEndMinute = if (on) DEFAULT_QUIET_END else 0,
                        )
                    }
                },
            )
            if (hasQuietHours) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { editingStart = true }, Modifier.weight(1f)) {
                        Text("From ${formatMinuteOfDay(rule.quietStartMinute)}")
                    }
                    OutlinedButton(onClick = { editingEnd = true }, Modifier.weight(1f)) {
                        Text("To ${formatMinuteOfDay(rule.quietEndMinute)}")
                    }
                }
            }
            Text("Minimum time between notifications", style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                COOLDOWN_SECONDS.forEach { seconds ->
                    FilterChip(
                        selected = rule.minCooldownSeconds == seconds,
                        onClick = { onChange { it.copy(minCooldownSeconds = seconds) } },
                        label = { Text("${seconds}s") },
                    )
                }
            }
        }
    }

    if (editingStart) {
        TimeDialog(
            title = "Quiet hours start",
            initialMinuteOfDay = rule.quietStartMinute,
            isAllowed = { it != rule.quietEndMinute },
            onConfirm = { minute ->
                editingStart = false
                onChange { it.copy(quietStartMinute = minute) }
            },
            onDismiss = { editingStart = false },
        )
    }
    if (editingEnd) {
        TimeDialog(
            title = "Quiet hours end",
            initialMinuteOfDay = rule.quietEndMinute,
            isAllowed = { it != rule.quietStartMinute },
            onConfirm = { minute ->
                editingEnd = false
                onChange { it.copy(quietEndMinute = minute) }
            },
            onDismiss = { editingEnd = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeywordEditor(
    title: String,
    supporting: String,
    csv: String,
    onChange: (edit: (String) -> String) -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    val add = {
        // Keywords are stored comma-separated, so a typed comma starts another keyword.
        val added = NotificationRuleEngine.parseKeywords(draft)
        if (added.isNotEmpty()) {
            onChange { current ->
                (NotificationRuleEngine.parseKeywords(current) + added).distinctBy { it.lowercase() }.joinToString(",")
            }
        }
        draft = ""
    }
    Column {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        SupportingText(supporting)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NotificationRuleEngine.parseKeywords(csv).forEach { keyword ->
                InputChip(
                    selected = false,
                    onClick = {
                        onChange { current -> (NotificationRuleEngine.parseKeywords(current) - keyword).joinToString(",") }
                    },
                    label = { Text(keyword) },
                    trailingIcon = {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Remove $keyword",
                            Modifier.size(InputChipDefaults.IconSize),
                        )
                    },
                )
            }
        }
        AddField(draft, { draft = it }, "Add keyword", add)
    }
}

@Composable
private fun AddField(value: String, onValueChange: (String) -> Unit, label: String, onAdd: () -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        trailingIcon = {
            IconButton(onClick = onAdd, enabled = value.isNotBlank()) {
                Icon(Icons.Default.Add, contentDescription = label)
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onAdd() }),
    )
}

// endregion
// region Quick replies

private fun LazyListScope.quickReplies(
    replies: List<String>,
    onChange: ((List<String>) -> List<String>) -> Unit,
    onSync: () -> Unit,
) {
    itemsIndexed(replies, key = { index, _ -> "reply:$index" }) { index, reply ->
        fun move(offset: Int) = onChange { current ->
            val target = index + offset
            if (index !in current.indices || target !in current.indices) return@onChange current
            current.toMutableList().apply { add(target, removeAt(index)) }
        }
        GroupRow(
            reply, index, replies.size,
            Modifier
                .padding(horizontal = 16.dp, vertical = 1.dp)
                .padding(top = if (index == 0) 16.dp else 0.dp),
            trailing = {
                Row {
                    IconButton(onClick = { move(-1) }, enabled = index > 0) {
                        Icon(Icons.Default.ArrowUpward, contentDescription = "Move \"$reply\" up")
                    }
                    IconButton(onClick = { move(1) }, enabled = index < replies.lastIndex) {
                        Icon(Icons.Default.ArrowDownward, contentDescription = "Move \"$reply\" down")
                    }
                    IconButton(onClick = { onChange { it - reply } }) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete \"$reply\"")
                    }
                }
            },
        )
    }
    item("add-reply") {
        var draft by rememberSaveable { mutableStateOf("") }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AddField(draft, { draft = it }, "Add reply") {
                val added = draft.trim()
                if (added.isNotEmpty()) onChange { if (added in it) it else it + added }
                draft = ""
            }
            Button(onClick = onSync, Modifier.fillMaxWidth()) { Text("Sync to Watch") }
            SupportingText("Replies longer than 100 bytes are shortened on the watch.")
        }
    }
}

// endregion
// region Log

private fun LazyListScope.deliveryLog(entries: List<NotificationLogEntry>, nowMs: Long, onClear: () -> Unit) {
    item("log-header") {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Why didn't it buzz?", style = MaterialTheme.typography.titleMedium)
                SupportingText("Stored only on this phone.")
            }
            TextButton(onClick = onClear, enabled = entries.isNotEmpty()) { Text("Clear Log") }
        }
    }
    if (entries.isEmpty()) {
        item("log-empty") { SupportingText("Nothing has been logged yet.", Modifier.padding(16.dp)) }
    }
    val zone = ZoneId.systemDefault()
    val startOfToday = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant()
    val (today, earlier) = entries.partition { it.timestampMs >= startOfToday.toEpochMilli() }
    logGroup("Today", today, nowMs)
    logGroup("Earlier", earlier, nowMs)
}

private fun LazyListScope.logGroup(title: String, entries: List<NotificationLogEntry>, nowMs: Long) {
    if (entries.isEmpty()) return
    item("log-group:$title") { SectionHeader(title, Modifier.padding(start = 16.dp, bottom = 8.dp)) }
    itemsIndexed(entries, key = { _, entry -> "log:${entry.id}" }) { index, entry ->
        GroupRow(
            entry.title.ifBlank { entry.preview }, index, entries.size,
            Modifier.padding(horizontal = 16.dp, vertical = 1.dp),
            supporting = "${entry.appLabel} · ${relativeTime(entry.timestampMs, nowMs)}\n${entry.reason}",
            leading = { AppIcon(entry.packageName, entry.appLabel) },
            trailing = { StatusPill(entry.status) },
        )
    }
}

@Composable
private fun StatusPill(status: String) {
    val (color, icon) = when (status) {
        MeridianNotificationListener.STATUS_SENT -> MaterialTheme.meridianColors.good to Icons.Default.Check
        MeridianNotificationListener.STATUS_BLOCKED -> MaterialTheme.meridianColors.warning to Icons.Default.Block
        else -> MaterialTheme.colorScheme.error to Icons.Default.ErrorOutline
    }
    Pill(status, color) { Icon(icon, contentDescription = null, Modifier.size(14.dp), tint = color) }
}

// endregion
