package com.meridian.watch.ui.watchface

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material.icons.filled.WatchOff
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.meridian.watch.ble.Crc32Mpeg2
import com.meridian.watch.ble.DecodedPreviews
import com.meridian.watch.ble.MeridianBleController
import com.meridian.watch.ble.PreflightValidator
import com.meridian.watch.ble.PushFile
import com.meridian.watch.ble.SifliImageDecoder
import com.meridian.watch.ble.TransferProgress
import com.meridian.watch.ble.TransferStage
import com.meridian.watch.ble.ValidationResult
import com.meridian.watch.ble.WatchConnectionState
import com.meridian.watch.ble.u32
import com.meridian.watch.ui.common.ConfirmDialog
import com.meridian.watch.ui.common.MessageEffect
import com.meridian.watch.ui.common.Pill
import com.meridian.watch.ui.common.SectionCard
import com.meridian.watch.ui.common.SectionHeader
import com.meridian.watch.ui.common.SupportingText
import com.meridian.watch.ui.theme.meridianColors
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Which screen of a watchface the previews show. */
private enum class PreviewMode(val label: String) { ACTIVE("Active"), AOD("AOD") }

private fun FacePreviews.forMode(mode: PreviewMode): ImageBitmap? = when (mode) {
    PreviewMode.ACTIVE -> active
    PreviewMode.AOD -> aod
}

/** A package the user picked from storage. */
class WatchfacePackage(
    val name: String,
    val bytes: ByteArray,
    val validation: ValidationResult,
    val decoded: DecodedPreviews,
) {
    val previews = FacePreviews(decoded.active?.asImageBitmap(), decoded.aod?.asImageBitmap())

    /** Every file ends with the checksum of the bytes before it. */
    val hasValidChecksums: Boolean =
        validation.files.isNotEmpty() && validation.files.all(::hasValidChecksum)

    /** Whether the package also brings a dim version for the always-on display. */
    val hasAodCompanion: Boolean = validation.files.any { it.name.contains("/qjs_aod/") }

    private fun hasValidChecksum(file: PushFile): Boolean {
        val length = file.data.size - 4
        return length > 0 && file.data.u32(length) == Crc32Mpeg2.compute(file.data, length)
    }
}

class WatchfaceStudioViewModel(application: Application) : AndroidViewModel(application) {
    val connection: StateFlow<WatchConnectionState> = MeridianBleController.connectionState

    private val _selected = MutableStateFlow<WatchfacePackage?>(null)
    val selected: StateFlow<WatchfacePackage?> = _selected.asStateFlow()

    /**
     * The face the user last switched to here. The watch does not report its active face, so this is
     * null until the first switch and misses changes made on the watch itself.
     */
    private val _activeFace = MutableStateFlow<String?>(null)
    val activeFace: StateFlow<String?> = _activeFace.asStateFlow()

    /** While true, [selected] is still the previous package and must not be sent. */
    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    /** Not null while an upload runs. */
    private val _progress = MutableStateFlow<TransferProgress?>(null)
    val progress: StateFlow<TransferProgress?> = _progress.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val previewCache = WatchfacePreviewCache(File(application.filesDir, "wf_previews"))
    private val previewMutex = Mutex()

    /** Previews of the installed faces by the name the watch lists. Faces without one are missing. */
    private val _previews = MutableStateFlow<Map<String, FacePreviews>>(emptyMap())
    val previews: StateFlow<Map<String, FacePreviews>> = _previews.asStateFlow()

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = messageChannel.receiveAsFlow()

    private var loadJob: Job? = null
    private var pushJob: Job? = null

    init {
        viewModelScope.launch {
            connection.map { it.watchfaceNames }.distinctUntilChanged().collect { loadPreviews() }
        }
    }

    fun selectCustom(uri: Uri) {
        loadJob?.cancel()
        _isLoading.value = true
        loadJob = viewModelScope.launch {
            try {
                val (name, bytes) = withContext(Dispatchers.IO) {
                    val input = getApplication<Application>().contentResolver.openInputStream(uri)
                        ?: throw IOException("The file could not be opened")
                    (displayName(uri) ?: "Custom package") to input.use(::readLimited)
                }
                val watchface = withContext(Dispatchers.Default) {
                    val validation = PreflightValidator.validateZip(bytes)
                    WatchfacePackage(name, bytes, validation, SifliImageDecoder.decodeWatchfacePreviews(validation.files))
                }
                _selected.value = watchface
                savePreviews(watchface)
            } catch (e: CancellationException) {
                // A newer load has taken over and owns the loading state.
                throw e
            } catch (e: Exception) {
                // Storage providers are other apps and may throw anything.
                showMessage("Package could not be read: ${e.message}")
            }
            _isLoading.value = false
        }
    }

    /** Runs in its own job, so that picking another file does not interrupt it. */
    private fun savePreviews(watchface: WatchfacePackage) {
        if (!watchface.validation.isValid) return
        viewModelScope.launch {
            try {
                previewMutex.withLock {
                    withContext(Dispatchers.IO) { previewCache.save(watchface.decoded) }
                }
            } catch (e: IOException) {
                showMessage("Preview could not be saved: ${e.message}")
            }
            loadPreviews()
        }
    }

    private suspend fun loadPreviews() = previewMutex.withLock {
        val names = connection.value.watchfaceNames
        _previews.value = withContext(Dispatchers.IO) { previewCache.load(names) }
    }

    private fun displayName(uri: Uri): String? =
        getApplication<Application>().contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }

    private fun readLimited(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return output.toByteArray()
            output.write(buffer, 0, count)
            if (output.size() > MAX_ARCHIVE_BYTES) throw IOException("the file is too large")
        }
    }

    fun refresh() = command { MeridianBleController.refreshWatchfaces().map { "Found ${it.size} watchfaces" } }

    fun switchTo(name: String) = command {
        MeridianBleController.switchWatchface(name).map {
            _activeFace.value = name
            "Switched to ${faceTitle(name)}"
        }
    }

    fun delete(name: String) = command {
        MeridianBleController.deleteWatchface(name).map {
            if (name in connection.value.watchfaceNames) {
                "The watch kept ${faceTitle(name)}. It may be built in."
            } else {
                _activeFace.compareAndSet(name, null)
                "Deleted ${faceTitle(name)}"
            }
        }
    }

    private fun command(block: suspend () -> Result<String>) {
        if (!_isBusy.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                showMessage(block().getOrElse { it.message ?: "The watch did not respond" })
            } finally {
                _isBusy.value = false
            }
        }
    }

    /** Call only after the user has confirmed [watchface] in a dialog. */
    fun push(watchface: WatchfacePackage) {
        if (!_isBusy.compareAndSet(expect = false, update = true)) return
        _progress.value = TransferProgress(TransferStage.VALIDATING, null, 0, 0, 0)
        pushJob = viewModelScope.launch {
            try {
                val result = MeridianBleController.pushWatchfaceZip(watchface.bytes) { _progress.value = it }
                if (result.isSuccess) savePreviews(watchface)
                showMessage(result.fold({ "Watchface installed" }, { "Upload failed: ${it.message}" }))
            } finally {
                _progress.value = null
                _isBusy.value = false
            }
        }
    }

    fun cancelPush() {
        pushJob?.cancel()
    }

    private fun showMessage(text: String) {
        messageChannel.trySend(text)
    }

    private companion object {
        const val MAX_ARCHIVE_BYTES = 32 * 1024 * 1024
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WatchfaceStudioScreen(onBack: () -> Unit, viewModel: WatchfaceStudioViewModel = viewModel()) {
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val activeFace by viewModel.activeFace.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val previews by viewModel.previews.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var mode by rememberSaveable { mutableStateOf(PreviewMode.ACTIVE) }
    var toDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var toPush by remember { mutableStateOf<WatchfacePackage?>(null) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    val isPushing = progress != null
    val canEdit = connection.isConnected && !isBusy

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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Watchface Studio") },
                navigationIcon = {
                    IconButton(onClick = { if (isPushing) confirmLeave = true else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("mode") { PreviewModeToggle(mode, onChange = { mode = it }) }
            item("installed") {
                InstalledFaces(
                    connection,
                    activeFace,
                    previews,
                    mode,
                    enabled = canEdit,
                    onRefresh = viewModel::refresh,
                    onSwitch = viewModel::switchTo,
                    onDelete = { toDelete = it },
                )
            }
            item("package") {
                PackageCard(
                    selected, mode, connection, progress, isBusy, isLoading,
                    onPick = viewModel::selectCustom,
                    onPush = { toPush = it },
                    onCancel = viewModel::cancelPush,
                )
            }
        }
    }

    toDelete?.let { name ->
        ConfirmDialog(
            title = "Delete ${faceTitle(name)}?",
            text = "The watchface is removed from the watch. Meridian keeps no copy.",
            confirm = "Delete",
            onConfirm = { viewModel.delete(name) },
            onDismiss = { toDelete = null },
        )
    }
    toPush?.let { watchface ->
        ConfirmDialog(
            title = "Send to watch?",
            text = "${watchface.name}\n${describeSize(watchface.validation)}\n\nKeep the watch close until the " +
                "upload ends. Only install watchfaces you trust, because they run code on the watch.",
            confirm = "Send",
            onConfirm = { viewModel.push(watchface) },
            onDismiss = { toPush = null },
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PreviewModeToggle(mode: PreviewMode, onChange: (PreviewMode) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        PreviewMode.entries.forEachIndexed { index, entry ->
            SegmentedButton(
                selected = entry == mode,
                onClick = { onChange(entry) },
                shape = SegmentedButtonDefaults.itemShape(index, PreviewMode.entries.size),
            ) { Text(entry.label) }
        }
    }
}

@Composable
private fun InstalledFaces(
    connection: WatchConnectionState,
    activeFace: String?,
    previews: Map<String, FacePreviews>,
    mode: PreviewMode,
    enabled: Boolean,
    onRefresh: () -> Unit,
    onSwitch: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val names = connection.watchfaceNames
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionHeader("Installed on watch", Modifier.weight(1f))
            IconButton(onClick = onRefresh, enabled = enabled) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh watchfaces")
            }
        }
        if (!connection.isConnected || names.isEmpty()) {
            NoFacesCard(connection.isConnected, enabled, onRefresh)
            return@Column
        }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            names.chunked(GRID_COLUMNS).forEach { row ->
                // The intrinsic height gives both cards the height of the taller one.
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { name ->
                        WatchfaceTile(
                            name,
                            previews = previews[name],
                            mode = mode,
                            selected = name == activeFace,
                            enabled = enabled,
                            onClick = { onSwitch(name) },
                            onDelete = { onDelete(name) },
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                    // Keeps a lone tile in the last row at the width of one column.
                    repeat(GRID_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun NoFacesCard(isConnected: Boolean, canRefresh: Boolean, onRefresh: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow) {
        Column(
            Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                if (isConnected) Icons.Default.Watch else Icons.Default.WatchOff,
                contentDescription = null,
                Modifier.size(32.dp),
                tint = colors.onSurfaceVariant,
            )
            Text(
                if (isConnected) "No watchfaces found" else "Watch not connected",
                style = MaterialTheme.typography.titleSmall,
            )
            SupportingText(
                if (isConnected) "The watch reported no watchfaces." else "Connect the watch to see its watchfaces.",
            )
            FilledTonalButton(onClick = onRefresh, enabled = canRefresh) { Text("Refresh") }
        }
    }
}

@Composable
private fun WatchfaceTile(
    name: String,
    previews: FacePreviews?,
    mode: PreviewMode,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val title = faceTitle(name)
    val borderColor by animateColorAsState(if (selected) colors.primary else colors.outlineVariant, label = "border")
    Surface(
        selected = selected,
        onClick = onClick,
        modifier = modifier.semantics { role = Role.RadioButton },
        enabled = enabled,
        shape = MaterialTheme.shapes.large,
        color = if (selected) colors.surfaceContainerHigh else colors.surfaceContainerLow,
        border = BorderStroke(if (selected) 2.dp else 1.dp, borderColor),
    ) {
        Box {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // The title below already names the watchface.
                WatchBezel(previews, mode, contentDescription = null, Modifier.fillMaxWidth(0.76f))
                Text(
                    title,
                    Modifier.padding(top = 12.dp),
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    name,
                    Modifier.padding(top = 2.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onDelete, Modifier.align(Alignment.TopEnd).size(40.dp), enabled = enabled) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "Delete $title",
                    Modifier.size(16.dp),
                    tint = colors.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f),
                )
            }
        }
    }
}

/** A steel case around the real picture of a watchface, or around a dark screen if there is none. */
@Composable
private fun WatchBezel(
    previews: FacePreviews?,
    mode: PreviewMode,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    val image = previews?.forMode(mode)
    Box(
        modifier
            .aspectRatio(DIAL_ASPECT_RATIO)
            .background(Brush.linearGradient(BezelColors), RoundedCornerShape(percent = 27))
            .padding(4.dp)
            .clip(RoundedCornerShape(percent = 25))
            .background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(image, contentDescription, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        } else {
            // Without any picture it is unknown whether the watchface has an always-on version.
            MissingPreview(mode, if (mode == PreviewMode.AOD && previews?.active != null) "No AOD" else "No preview")
        }
    }
}

@Composable
private fun MissingPreview(mode: PreviewMode, caption: String) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            if (mode == PreviewMode.AOD) Icons.Default.Bedtime else Icons.Default.Watch,
            contentDescription = null,
            Modifier.size(24.dp),
            tint = MissingPreviewColor,
        )
        Text(
            caption,
            style = MaterialTheme.typography.labelSmall,
            color = MissingPreviewColor,
            textAlign = TextAlign.Center,
        )
    }
}

/** "JW_Tank" becomes "Tank". */
private fun faceTitle(name: String): String =
    name.removePrefix("JW_").replace('_', ' ').trim().ifEmpty { name }

@Composable
private fun PackageCard(
    selected: WatchfacePackage?,
    mode: PreviewMode,
    connection: WatchConnectionState,
    progress: TransferProgress?,
    isBusy: Boolean,
    isLoading: Boolean,
    onPick: (Uri) -> Unit,
    onPush: (WatchfacePackage) -> Unit,
    onCancel: () -> Unit,
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) onPick(it)
    }
    SectionCard("Install custom watchface (.zip)", Icons.Default.FolderZip) {
        OutlinedButton(
            // Some file managers report ZIP files as plain binary data.
            onClick = { picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
            Modifier.fillMaxWidth(),
            enabled = !isBusy && !isLoading,
        ) { Text(if (isLoading) "Reading file…" else "Pick .zip file") }

        if (selected == null) return@SectionCard
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            WatchBezel(
                selected.previews,
                mode,
                contentDescription = "${mode.label} preview of ${selected.name}",
                Modifier.width(104.dp),
            )
            ValidationReport(selected, Modifier.weight(1f))
        }

        if (progress != null) {
            LinearProgressIndicator(progress = { progress.percent / 100f }, Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${stageLabel(progress.stage)}, ${progress.percent}%")
                    progress.currentFile?.let { SupportingText(it) }
                }
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        } else {
            val blocker = when {
                !selected.validation.isValid -> "This package cannot be sent until its problems are fixed."
                !connection.isConnected -> "Connect the watch to send this package."
                !connection.capabilities.supportsSifliQuickJsPush -> "This watch does not accept QuickJS watchfaces."
                else -> null
            }
            Button(
                onClick = { onPush(selected) },
                Modifier.fillMaxWidth(),
                enabled = blocker == null && !isBusy && !isLoading,
            ) { Text("Push to Watch") }
            blocker?.let { SupportingText(it) }
        }
    }
}

@Composable
private fun ValidationReport(selected: WatchfacePackage, modifier: Modifier = Modifier) {
    val validation = selected.validation
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(selected.name, style = MaterialTheme.typography.titleSmall)
        SupportingText(describeSize(validation))
        PackageFact(
            "AOD companion",
            if (selected.hasAodCompanion) "Included" else "Not included",
            if (selected.hasAodCompanion) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        )
        PackageFact(
            "CRC-32/MPEG-2",
            if (selected.hasValidChecksums) "OK" else "FAIL",
            if (selected.hasValidChecksums) MaterialTheme.meridianColors.good else MaterialTheme.colorScheme.error,
        )
        validation.errors.take(MAX_SHOWN_ERRORS).forEach {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        val hidden = validation.errors.size - MAX_SHOWN_ERRORS
        if (hidden > 0) SupportingText("and $hidden more")
    }
}

@Composable
private fun PackageFact(label: String, value: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Pill(value, color)
    }
}

private fun describeSize(validation: ValidationResult): String {
    val files = if (validation.files.size == 1) "1 file" else "${validation.files.size} files"
    return "$files, ${(validation.totalBytes + 1023) / 1024} KB"
}

private fun stageLabel(stage: TransferStage): String = when (stage) {
    TransferStage.VALIDATING -> "Checking"
    TransferStage.STARTING -> "Starting"
    TransferStage.SENDING -> "Sending"
    TransferStage.FINISHING -> "Finishing"
    TransferStage.DONE -> "Done"
}

private const val MAX_SHOWN_ERRORS = 5
private const val GRID_COLUMNS = 2

private const val DIAL_ASPECT_RATIO = 244f / 300f

/** Brushed steel, the same in light and dark themes. */
private val BezelColors = listOf(Color(0xFFD5DAE0), Color(0xFF6B737D), Color(0xFFB4BBC4), Color(0xFF4A515A))

/** Readable on the black screen in light and dark themes. */
private val MissingPreviewColor = Color(0xFF9AA1AB)
