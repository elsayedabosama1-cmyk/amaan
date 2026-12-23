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
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amaan.parent.data.ChildViews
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
import androidx.compose.ui.Alignment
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
    // Pictures are fetched once the household list is known, and again whenever a hash changes:
    // the fetch itself is skipped when the phone already has that picture.
    LaunchedEffect(state.children) {
        repo.refreshAvatars()
        repo.refreshProtection()
    }

    LaunchedEffect(state.error, state.message) {
        val text = state.error ?: state.message
        if (text != null) {
            snackbarHost.showSnackbar(text, withDismissAction = true)
            repo.clearMessages()
        }
    }

    val kids = ChildViews.all(state.children, state.events, state.deviceId)
    val selected = kids.firstOrNull { it.id == state.selectedChildId } ?: kids.firstOrNull()

    Scaffold(
        // The snackbar is drawn inside the content area below, not in the Scaffold's own slot: the
        // slot sits behind the navigation bar, so a message covered the tabs. Inside the content,
        // the Scaffold's padding has already lifted everything above the bar.
        bottomBar = {
            if (state.registered) {
                NavigationBar(containerColor = androidx.compose.ui.graphics.Color.White) {
                    BottomTab("الرئيسية", Icons.Filled.Home, route, "main") { route = "main" }
                    BottomTab("الأبناء", Icons.Filled.Person, route, "children") { route = "children" }
                    BottomTab("الخريطة", Icons.Filled.LocationOn, route, "map") { route = "map" }
                    BottomTab("التنبيهات", Icons.Filled.Notifications, route, "log") { route = "log" }
                    BottomTab("الإعدادات", Icons.Filled.Settings, route, "settings") { route = "settings" }
                }
            }
        }
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner)) {
            SnackbarHost(
                hostState = snackbarHost,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            )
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

                route == "child" -> ChildDetailScreen(
                    state = state,
                    child = kids.firstOrNull { it.id == state.selectedChildId } ?: selected,
                    onCommand = { type -> scope.launch { repo.sendCommand(type) } },
                    onSetZone = { lat, lon, radius -> scope.launch { repo.setZone(lat, lon, radius) } },
                    onClearZone = { scope.launch { repo.clearZone() } },
                    onUnpair = { scope.launch { repo.unpair() } },
                    onOpenPhoto = { path ->
                        photoPath = path
                        route = "photo"
                    },
                    onOpenBlock = {
                        route = "block"
                        scope.launch {
                            repo.refreshApps()
                            repo.refreshBlockCommands()
                        }
                    },
                    onBack = { route = "main" }
                )

                route == "map" -> MapScreen(
                    state = state,
                    child = kids.firstOrNull { it.id == state.selectedChildId } ?: selected,
                    onSetZone = { lat, lon, radius -> scope.launch { repo.setZone(lat, lon, radius) } },
                    onClearZone = { scope.launch { repo.clearZone() } }
                )

                route == "children" -> ChildrenTab(
                    state = state,
                    onSelectChild = { id -> repo.selectChild(id) },
                    onOpenChild = { id ->
                        repo.selectChild(id)
                        route = "child"
                    },
                    onAddChild = { route = "addchild" },
                    onAvatarPicked = { bytes, target ->
                        scope.launch { repo.setAvatar(bytes, target) }
                    }
                )

                route == "addchild" -> AddChildScreen(
                    state = state,
                    onStartPairing = { scope.launch { repo.startPairing() } },
                    onBack = { route = "children" }
                )

                route == "log" -> LogScreen(
                    state = state,
                    onBack = { route = "main" },
                    onOpenPhoto = { path ->
                        photoPath = path
                        route = "photo"
                    }
                )

                route == "block" -> BlockAppsScreen(
                    state = state,
                    onBack = { route = "child" },
                    onRefresh = {
                        scope.launch {
                            repo.refreshApps()
                            repo.refreshBlockCommands()
                        }
                    },
                    onBlock = { pkg, minutes -> scope.launch { repo.blockApp(pkg, minutes) } },
                    onUnblock = { pkg -> scope.launch { repo.unblockApp(pkg) } }
                )

                route == "protection" -> ProtectionScreen(
                    state = state,
                    onBack = { route = "main" },
                    onRefresh = { scope.launch { repo.refreshProtection() } }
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
                    onDeleteAccount = { scope.launch { repo.deleteAccount() } },
                    onAddChild = { route = "addchild" }
                )

                else -> HomeScreen(
                    state = state,
                    onSelectChild = { id -> repo.selectChild(id) },
                    onOpenChild = { id ->
                        repo.selectChild(id)
                        route = "child"
                    },
                    onOpenLog = { route = "log" },
                    onRefresh = { scope.launch { repo.refresh() } },
                    onOpenPhoto = { path ->
                        photoPath = path
                        route = "photo"
                    },
                    onAddChild = { route = "addchild" },
                    onAvatarPicked = { bytes, target ->
                        scope.launch { repo.setAvatar(bytes, target) }
                    },
                    onOpenProtection = { route = "protection" }
                )
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.BottomTab(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    current: String,
    target: String,
    onClick: () -> Unit
) {
    val active = current == target
    NavigationBarItem(
        selected = active,
        onClick = onClick,
        icon = {
            Icon(
                icon,
                contentDescription = label,
                modifier = Modifier.size(22.dp),
                tint = if (active) DesignColors.Navy else DesignColors.MutedText
            )
        },
        label = {
            Text(
                label,
                fontSize = 11.sp,
                color = if (active) DesignColors.Navy else DesignColors.MutedText
            )
        },
        colors = NavigationBarItemDefaults.colors(
            indicatorColor = androidx.compose.ui.graphics.Color.Transparent
        )
    )
}
