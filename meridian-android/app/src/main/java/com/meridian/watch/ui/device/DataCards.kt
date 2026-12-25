package com.meridian.watch.ui.device

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meridian.watch.data.health.HealthConnectAvailability
import com.meridian.watch.data.health.HealthDataType
import com.meridian.watch.ui.common.SectionCard
import com.meridian.watch.ui.common.SupportingText
import com.meridian.watch.ui.common.openFirst
import com.meridian.watch.ui.theme.meridianColors
import java.time.LocalDate

@Composable
internal fun HealthConnectCard(viewModel: DataViewModel) {
    val health by viewModel.health.collectAsStateWithLifecycle()
    val isSyncing by viewModel.isHealthSyncing.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val requestPermissions = rememberLauncherForActivityResult(remember { viewModel.healthPermissionContract() }) {
        viewModel.refreshHealthConnect()
    }
    SectionCard("Health Connect", Icons.Default.HealthAndSafety) {
        when (health.availability) {
            HealthConnectAvailability.AVAILABLE -> {
                HealthDataType.entries.forEach { type ->
                    val granted = type in health.granted
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            if (granted) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = null,
                            Modifier.size(20.dp),
                            tint = if (granted) MaterialTheme.meridianColors.good else MaterialTheme.colorScheme.outline,
                        )
                        Text(type.displayName, Modifier.weight(1f))
                        SupportingText(if (granted) "Allowed" else "Not allowed")
                    }
                }
                if (health.granted.size < HealthDataType.entries.size) {
                    OutlinedButton(
                        onClick = { requestPermissions.launch(viewModel.healthPermissions) },
                        Modifier.fillMaxWidth(),
                    ) { Text("Request permissions") }
                }
                Button(
                    onClick = viewModel::syncToHealthConnect,
                    Modifier.fillMaxWidth(),
                    enabled = !isSyncing && health.granted.isNotEmpty(),
                ) { Text(if (isSyncing) "Writing…" else "Sync to Health Connect") }
                SupportingText("Writes the last 30 days. Repeating it creates no duplicates.")
            }
            HealthConnectAvailability.NOT_INSTALLED, HealthConnectAvailability.UPDATE_REQUIRED -> {
                val needsUpdate = health.availability == HealthConnectAvailability.UPDATE_REQUIRED
                SupportingText(
                    if (needsUpdate) "Health Connect needs an update." else "Health Connect is not installed.",
                )
                OutlinedButton(
                    onClick = { context.openFirst(viewModel.healthInstallIntent()) },
                    Modifier.fillMaxWidth(),
                ) { Text(if (needsUpdate) "Update Health Connect" else "Get Health Connect") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExportCard(viewModel: DataViewModel) {
    val isExporting by viewModel.isExporting.collectAsStateWithLifecycle()
    var period by rememberSaveable { mutableStateOf(ExportPeriod.WEEK) }
    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        if (it != null) viewModel.exportCsv(it, period)
    }
    val jsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        if (it != null) viewModel.exportJson(it, period)
    }
    SectionCard("Data export", Icons.Default.Download) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ExportPeriod.entries.forEach {
                FilterChip(selected = period == it, onClick = { period = it }, label = { Text(it.label) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = { csvLauncher.launch("meridian-${LocalDate.now()}.zip") },
                Modifier.weight(1f),
                enabled = !isExporting,
            ) { Text("Export CSV") }
            OutlinedButton(
                onClick = { jsonLauncher.launch("meridian-${LocalDate.now()}.json") },
                Modifier.weight(1f),
                enabled = !isExporting,
            ) { Text("Export JSON") }
        }
        SupportingText("CSV is saved as a ZIP with one file per data type. Exports include the notification log.")
    }
}
