package com.meridian.watch.ui.device

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.meridian.watch.MeridianApp
import com.meridian.watch.ble.MeridianBleController
import com.meridian.watch.ble.WatchEvent
import com.meridian.watch.ui.common.isGranted
import com.meridian.watch.ui.common.openAppDetails
import kotlinx.coroutines.launch

/** Viewfinder whose shutter works from this screen and from the watch. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraShutterScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var permitted by remember { mutableStateOf(context.isGranted(Manifest.permission.CAMERA)) }
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permitted = it
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permitted = context.isGranted(Manifest.permission.CAMERA) }

    val snackbar = remember { SnackbarHostState() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Camera shutter") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (permitted) {
            Viewfinder(snackbar, Modifier.padding(padding))
        } else {
            Column(
                Modifier.fillMaxSize().padding(padding).padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Allow camera access to take photos from your watch.", textAlign = TextAlign.Center)
                Button(onClick = { requestPermission.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
                TextButton(onClick = context::openAppDetails) { Text("Open app settings") }
            }
        }
    }
}

@Composable
private fun Viewfinder(snackbar: SnackbarHostState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val connection by MeridianBleController.connectionState.collectAsStateWithLifecycle()
    var useFrontCamera by rememberSaveable { mutableStateOf(false) }
    var capturing by remember { mutableStateOf(false) }
    val controller = remember {
        LifecycleCameraController(context).apply { setEnabledUseCases(CameraController.IMAGE_CAPTURE) }
    }

    fun show(message: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message)
        }
    }

    fun capture() {
        if (capturing) return
        capturing = true
        controller.savePhoto(context) { error ->
            capturing = false
            show(if (error == null) "Photo saved to Pictures/Meridian" else "Photo was not taken: $error")
        }
    }
    val currentCapture by rememberUpdatedState(::capture)

    DisposableEffect(lifecycleOwner) {
        controller.bindToLifecycle(lifecycleOwner)
        // Touching the watch does not keep the phone awake.
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            controller.unbind()
        }
    }
    LaunchedEffect(useFrontCamera) {
        // Applied once the camera is ready if that has not happened yet.
        try {
            controller.cameraSelector =
                if (useFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        } catch (_: RuntimeException) {
            // The controller goes back to the previous camera by itself.
            show("This phone has no such camera")
        }
    }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            MeridianBleController.watchEvents.collect { if (it == WatchEvent.CameraShutterTrigger) currentCapture() }
        }
    }
    if (connection.isConnected) {
        DisposableEffect(Unit) {
            // Not tied to this screen, so that the watch also leaves its shutter screen.
            val appScope = (context.applicationContext as MeridianApp).applicationScope
            appScope.launch { MeridianBleController.setCameraMode(true) }
            onDispose { appScope.launch { MeridianBleController.setCameraMode(false) } }
        }
    }

    Box(modifier.fillMaxSize()) {
        AndroidView(
            factory = { PreviewView(it).apply { this.controller = controller } },
            modifier = Modifier.fillMaxSize(),
        )
        Surface(
            Modifier.align(Alignment.TopCenter).padding(16.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
        ) {
            Text(
                if (connection.isConnected) "Use the shutter on your watch" else "Watch not connected",
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge,
            )
        }
        Button(
            onClick = ::capture,
            Modifier.align(Alignment.BottomCenter).padding(32.dp).size(80.dp),
            enabled = !capturing,
            shape = CircleShape,
        ) { Icon(Icons.Default.PhotoCamera, contentDescription = "Take photo", Modifier.size(32.dp)) }
        Surface(
            Modifier.align(Alignment.BottomEnd).padding(horizontal = 24.dp, vertical = 48.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
        ) {
            IconButton(onClick = { useFrontCamera = !useFrontCamera }) {
                Icon(Icons.Default.Cameraswitch, contentDescription = "Switch camera")
            }
        }
    }
}

/** Saves a photo to the shared Pictures folder, which needs no storage permission on Android 10+. */
private fun LifecycleCameraController.savePhoto(context: Context, onResult: (error: String?) -> Unit) {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "Meridian_${System.currentTimeMillis()}.jpg")
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Meridian")
    }
    val options = ImageCapture.OutputFileOptions.Builder(
        context.contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values,
    ).build()
    val callback = object : ImageCapture.OnImageSavedCallback {
        override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) = onResult(null)
        override fun onError(exception: ImageCaptureException) = onResult(exception.message ?: "camera error")
    }
    try {
        takePicture(options, ContextCompat.getMainExecutor(context), callback)
    } catch (_: IllegalStateException) {
        onResult("the camera is not ready")
    }
}
