package com.meridian.watch.ui.device

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.meridian.watch.ble.AlbumPhotos
import com.meridian.watch.ble.MeridianBleController
import com.meridian.watch.ble.TransferProgress
import com.meridian.watch.ble.TransferStage
import com.meridian.watch.ble.WatchConnectionState
import com.meridian.watch.ui.common.ConfirmDialog
import com.meridian.watch.ui.common.GroupRow
import com.meridian.watch.ui.common.MessageEffect
import com.meridian.watch.ui.common.SectionCard
import com.meridian.watch.ui.common.SectionHeader
import com.meridian.watch.ui.common.SupportingText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class WatchAlbumViewModel(application: Application) : AndroidViewModel(application) {
    val connection: StateFlow<WatchConnectionState> = MeridianBleController.connectionState

    /** Not null while a photo is prepared or sent. */
    private val _progress = MutableStateFlow<TransferProgress?>(null)
    val progress: StateFlow<TransferProgress?> = _progress.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    private var pushJob: Job? = null

    fun refresh() {
        command { MeridianBleController.refreshAlbum().map { "Photos on the watch: ${it.size}" } }
    }

    fun delete(id: String) {
        command { MeridianBleController.deleteAlbumPhoto(id).map { "Photo $id deleted" } }
    }

    fun push(uri: Uri) {
        pushJob = command {
            _progress.value = TransferProgress(TransferStage.VALIDATING, null, 0, 0, 0)
            try {
                val bitmap = withContext(Dispatchers.IO) { decode(uri) }
                try {
                    MeridianBleController.pushAlbumPhoto(bitmap) { progress -> _progress.value = progress }
                        .map { "Photo added to the watch" }
                } finally {
                    bitmap.recycle()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Storage providers are other apps and may throw anything.
                Result.failure(e)
            } finally {
                _progress.value = null
            }
        }
    }

    /** Turned upright, and not much larger than the watch's screen, which keeps camera pictures out of memory. */
    private fun decode(uri: Uri): Bitmap {
        val source = ImageDecoder.createSource(getApplication<Application>().contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val sample = minOf(info.size.width / AlbumPhotos.WIDTH, info.size.height / AlbumPhotos.HEIGHT)
            if (sample > 1) decoder.setTargetSampleSize(sample)
        }
    }

    fun cancelPush() {
        pushJob?.cancel()
    }

    /** Null if another command is still running. */
    private fun command(block: suspend () -> Result<String>): Job? {
        if (!_isBusy.compareAndSet(expect = false, update = true)) return null
        return viewModelScope.launch {
            try {
                messageChannel.trySend(block().getOrElse { it.message ?: "The watch did not respond" })
            } finally {
                _isBusy.value = false
            }
        }
    }
}

/** Photos for the watch's own album. The watch reports only their IDs, so there are no thumbnails. */
@Composable
fun WatchAlbumScreen(onBack: () -> Unit, viewModel: WatchAlbumViewModel = viewModel()) {
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var toDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    val isPushing = progress != null
    val canEdit = connection.isConnected && !isBusy
    val ids = connection.hardwareSettings.albumIds

    MessageEffect(viewModel.messages, snackbar)
    // Leaving the screen ends the upload, so ask first.
    BackHandler(enabled = isPushing) { confirmLeave = true }
    if (isPushing) {
        val view = LocalView.current
        DisposableEffect(view) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
    }

    DeviceSubScreen("Watch Photo Album", snackbar, onBack = { if (isPushing) confirmLeave = true else onBack() }) {
        item("storage") {
            StorageCard(
                connection, progress, canEdit,
                onRefresh = viewModel::refresh, onPick = viewModel::push, onCancel = viewModel::cancelPush,
            )
        }
        if (ids.isNotEmpty()) {
            item("photos-header") { SectionHeader("On the watch") }
            item("photos") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    ids.forEachIndexed { index, id ->
                        GroupRow(
                            "Photo $id", index, ids.size,
                            leading = { RowIcon(Icons.Default.Photo) },
                            trailing = {
                                IconButton(onClick = { toDelete = id }, enabled = canEdit) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete photo $id")
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    toDelete?.let { id ->
        ConfirmDialog(
            title = "Delete photo $id?",
            text = "The photo is removed from the watch. The original on your phone stays.",
            confirm = "Delete",
            onConfirm = { viewModel.delete(id) },
            onDismiss = { toDelete = null },
        )
    }
    if (confirmLeave) {
        ConfirmDialog(
            title = "Cancel the upload?",
            text = "Leaving this screen stops the transfer.",
            confirm = "Stop and leave",
            onConfirm = {
                viewModel.cancelPush()
                onBack()
            },
            onDismiss = { confirmLeave = false },
        )
    }
}

@Composable
private fun StorageCard(
    connection: WatchConnectionState,
    progress: TransferProgress?,
    canEdit: Boolean,
    onRefresh: () -> Unit,
    onPick: (Uri) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { if (it != null) onPick(it) }
    val count = connection.hardwareSettings.albumIds.size
    val freeBytes = connection.hardwareSettings.albumFreeBytes
    val isFull = count >= AlbumPhotos.MAX_PHOTOS
    SectionCard(
        "Album storage",
        Icons.Default.PhotoLibrary,
        trailing = {
            IconButton(onClick = onRefresh, enabled = canEdit) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh album")
            }
        },
    ) {
        Text(
            listOfNotNull(
                "$count / ${AlbumPhotos.MAX_PHOTOS} photos",
                freeBytes?.let { "${Formatter.formatShortFileSize(context, it)} free" },
            ).joinToString(" · "),
        )
        if (progress != null) {
            SupportingText(
                when (progress.stage) {
                    TransferStage.VALIDATING, TransferStage.STARTING -> "Preparing photo…"
                    TransferStage.SENDING -> "Sending… ${progress.percent}%"
                    TransferStage.FINISHING, TransferStage.DONE -> "Finishing…"
                },
            )
            LinearProgressIndicator(progress = { progress.percent / 100f }, Modifier.fillMaxWidth())
            OutlinedButton(onClick = onCancel, Modifier.fillMaxWidth()) { Text("Cancel") }
        } else {
            Button(onClick = { picker.launch("image/*") }, Modifier.fillMaxWidth(), enabled = canEdit && !isFull) {
                Text("Add photo to watch")
            }
            SupportingText(
                when {
                    !connection.isConnected -> "Connect the watch to manage its photos."
                    isFull -> "The album is full. Delete a photo first."
                    else -> "Photos are cropped to fill the watch's screen. Keep the watch close until the upload ends."
                },
            )
        }
    }
}
