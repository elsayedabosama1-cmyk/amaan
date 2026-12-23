package com.amaan.parent.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.amaan.parent.data.ParentRepository
import com.amaan.parent.sync.ParentSyncService
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repo = ParentRepository.get(this)
        setContent {
            AmaanTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    RootScreen(repo)
                }
            }
        }
    }
}

@Composable
fun RootScreen(repo: ParentRepository) {
    val state by repo.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var route by rememberSaveable { mutableStateOf("main") }
    var photoPath by rememberSaveable { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> repo.acquire()
                Lifecycle.Event.ON_STOP -> repo.release()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.registered, state.serviceEnabled, state.baseUrl) {
        if (state.registered && state.serviceEnabled && state.baseUrl.isNotBlank()) {
            ParentSyncService.start(context)
        } else {
            ParentSyncService.stop(context)
        }
    }

    val snackbarHost = remember { SnackbarHostState() }
    LaunchedEffect(state.error, state.message) {
        val text = state.error ?: state.message
        if (text != null) {
            snackbarHost.showSnackbar(text, withDismissAction = true)
            repo.clearMessages()
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbarHost) }) { inner ->
        Box(Modifier.fillMaxSize().padding(inner)) {
            when {
                !state.registered -> SetupScreen(
                    state = state,
                    onSaveUrl = { repo.setBaseUrl(it) },
                    onSaveName = { repo.setDeviceName(it) },
                    onRegister = { scope.launch { repo.register() } },
                    onPair = { scope.launch { repo.startPairing() } },
                    onHealth = { scope.launch { repo.checkHealth() } },
                    onSkip = { route = "home" }
                )

                route == "photo" -> PhotoViewerScreen(
                    path = photoPath,
                    onBack = { route = "main" }
                )

                route == "log" -> LogScreen(
                    state = state,
                    onBack = { route = "main" },
                    onOpenPhoto = { path ->
                        photoPath = path
                        route = "photo"
                    }
                )

                route == "settings" -> SettingsScreen(
                    state = state,
                    onBack = { route = "main" },
                    onSaveUrl = { repo.setBaseUrl(it) },
                    onSaveName = { repo.setDeviceName(it) },
                    onSaveStyle = { repo.setStyleUrl(it) },
                    onServiceToggle = { repo.setServiceEnabled(it) },
                    onRegister = { scope.launch { repo.register() } },
                    onUnpair = { scope.launch { repo.unpair() } },
                    onReset = { scope.launch { repo.resetDevice() } },
                    onDeleteAccount = { scope.launch { repo.deleteAccount() } }
                )

                !state.paired && route != "home" -> SetupScreen(
                    state = state,
                    onSaveUrl = { repo.setBaseUrl(it) },
                    onSaveName = { repo.setDeviceName(it) },
                    onRegister = { scope.launch { repo.register() } },
                    onPair = { scope.launch { repo.startPairing() } },
                    onHealth = { scope.launch { repo.checkHealth() } },
                    onSkip = { route = "home" }
                )

                else -> HomeScreen(
                    state = state,
                    onCommand = { type -> scope.launch { repo.sendCommand(type) } },
                    onSetZone = { lat, lon, radius -> scope.launch { repo.setZone(lat, lon, radius) } },
                    onClearZone = { scope.launch { repo.clearZone() } },
                    onUnpair = { scope.launch { repo.unpair() } },
                    onSelectChild = { id -> repo.selectChild(id) },
                    onOpenLog = { route = "log" },
                    onOpenSettings = { route = "settings" },
                    onPairNow = { route = "main" },
                    onRefresh = { scope.launch { repo.refresh() } },
                    onOpenPhoto = { path ->
                        photoPath = path
                        route = "photo"
                    }
                )
            }
        }
    }
}
