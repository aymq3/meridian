package com.meridian.watch.ui.device

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.meridian.watch.ui.common.MessageEffect

/** Health Connect sync and file export. */
@Composable
fun DataManagementScreen(onBack: () -> Unit, viewModel: DataViewModel = viewModel()) {
    val snackbar = remember { SnackbarHostState() }

    MessageEffect(viewModel.messages, snackbar)
    // Permissions can change in Health Connect while the app is in the background.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshHealthConnect() }

    DeviceSubScreen("Health Connect & Export", snackbar, onBack) {
        item("health-connect") { HealthConnectCard(viewModel) }
        item("export") { ExportCard(viewModel) }
    }
}
