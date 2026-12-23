package com.amaan.parent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.amaan.parent.data.ChildView
import com.amaan.parent.data.ChildViews
import com.amaan.parent.data.GeoPoint
import com.amaan.parent.data.RepoState
import java.util.Locale

/**
 * The home screen: one household, several children, one selected child at a time.
 *
 * Everything on it comes from the repository's real state — the relay's children list, the events
 * it returned, and the last sync result. Nothing here invents a value: a child with no data says
 * "لسه مفيش بيانات", and a failed sync says so instead of showing a green dot.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: RepoState,
    onCommand: (String) -> Unit,
    onSetZone: (Double, Double, Int) -> Unit,
    onClearZone: () -> Unit,
    onUnpair: () -> Unit,
    onSelectChild: (String) -> Unit,
    onOpenLog: () -> Unit,
    onOpenSettings: () -> Unit,
    onPairNow: () -> Unit,
    onRefresh: () -> Unit,
    onOpenPhoto: (String?) -> Unit
) {
    val kids = remember(state.children, state.events, state.deviceId) {
        ChildViews.all(state.children, state.events, state.deviceId)
    }
    val selected: ChildView? = kids.firstOrNull { it.id == state.selectedChildId } ?: kids.firstOrNull()

    var recenter by remember { mutableStateOf(0) }
    var zoneDialog by remember { mutableStateOf(false) }
    var pendingCenter by remember { mutableStateOf<GeoPoint?>(null) }
    var radius by remember(state.zoneRadiusM) { mutableStateOf(state.zoneRadiusM.toFloat()) }
    var confirmUnpair by remember { mutableStateOf(false) }

    val zone = if (state.zoneLat != null && state.zoneLon != null) {
        ZoneOverlay(state.zoneLat, state.zoneLon, state.zoneRadiusM)
    } else null

    val alerts = remember(state.events, kids) {
        state.events
            .filter { it.type == "alert" }
            .sortedByDescending { it.createdAt }
            .take(3)
            .map { event -> event to (kids.firstOrNull { it.id == event.deviceId }?.name ?: ChildViews.shortName(event.deviceId)) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ConnectionDot(state.sync.ok == true)
                        Text("  أمان", fontWeight = FontWeight.Bold)
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Filled.Refresh, contentDescription = "تحديث")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "الإعدادات")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = true,
                    onClick = { },
                    icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                    label = { Text("الرئيسية") }
                )
                NavigationBarItem(
                    selected = false,
                    onClick = onOpenLog,
                    icon = { Icon(Icons.Filled.Notifications, contentDescription = null) },
                    label = { Text("السجل") }
                )
                NavigationBarItem(
                    selected = false,
                    onClick = onOpenLog,
                    icon = { Icon(Icons.Filled.List, contentDescription = null) },
                    label = { Text("التنبيهات") }
                )
                NavigationBarItem(
                    selected = false,
                    onClick = onOpenSettings,
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    label = { Text("الإعدادات") }
                )
            }
        }
    ) { inner ->
        Column(
            modifier = Modifier
                .padding(inner)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 1. The one honest status line: the last real sync, not a socket that does not exist.
            if (state.sync.ok != true) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(
                            if (state.sync.ok == false) "مفيش اتصال بالسيرفر" else "لسه ما اتزامنتش",
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            state.sync.lastError ?: "جرّب تحديث، ولو استمرت المشكلة اتأكد من رابط الخادم.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            // 2. Summary: how many children, when the last update was, how many alerts.
            SectionCard(title = "ملخص الحالة") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatPill("الأبناء", kids.size.toString(), Modifier.weight(1f))
                    StatPill(
                        "آخر تحديث",
                        selected?.lastSeenAt?.takeIf { it > 0 }?.let { relativeTime(it) } ?: "—",
                        Modifier.weight(1f)
                    )
                    StatPill(
                        "تنبيهات",
                        kids.sumOf { it.alertCount }.toString(),
                        Modifier.weight(1f)
                    )
                }
            }

            // 3. One card per child, tap to switch.
            if (kids.isEmpty()) {
                SectionCard(title = "الأبناء") {
                    Text(
                        if (state.paired) "لسه ما وصلش أي طفل في البيت ده."
                        else "مفيش جهاز ابنة مربوط لسه.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onPairNow) { Text("ربط جهاز") }
                    }
                }
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(kids, key = { it.id }) { child ->
                        ChildCard(child = child, selected = child.id == selected?.id) {
                            onSelectChild(child.id)
                        }
                    }
                }
            }

            // 4. The selected child in detail.
            if (selected != null) {
                SectionCard(title = "تفاصيل ${selected.name}") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatPill("البطارية", selected.battery?.let { "$it٪" } ?: "—", Modifier.weight(1f))
                        StatPill(
                            "القفل",
                            when (selected.locked) {
                                true -> "مقفول"
                                false -> "مفتوح"
                                null -> "—"
                            },
                            Modifier.weight(1f)
                        )
                        StatPill("آخر ظهور", selected.lastSeenAt.takeIf { it > 0 }?.let { relativeTime(it) } ?: "—", Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatPill(
                            "الموقع",
                            selected.location?.let { point ->
                                String.format(Locale.US, "%.4f، %.4f", point.lat, point.lon)
                            } ?: "مفيش موقع",
                            Modifier.weight(1f)
                        )
                        StatPill(
                            "آخر موقع",
                            selected.locationAt.takeIf { it > 0 }?.let { relativeTime(it) } ?: "—",
                            Modifier.weight(1f)
                        )
                    }
                    if (!selected.hasData) {
                        Text(
                            "لسه مفيش أي بيانات من الجهاز ده — اضغط «حالة» أو «موقع» وهاتوصل أول ما يرد.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 5. Alerts, each one named after its child so nothing is attributed to the wrong phone.
            SectionCard(title = "التنبيهات") {
                if (alerts.isEmpty()) {
                    Text("مفيش تنبيهات لسه.", style = MaterialTheme.typography.bodySmall)
                } else {
                    alerts.forEach { (event, childName) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(eventDetail(event), style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                                Text(
                                    childName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                relativeTime(eventTime(event)),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    TextButton(onClick = onOpenLog) { Text("كل التنبيهات") }
                }
            }

            // 6. The map for the selected child.
            Box(modifier = Modifier.fillMaxWidth().height(240.dp)) {
                AmaanMap(
                    modifier = Modifier.fillMaxSize(),
                    styleUrl = state.styleUrl,
                    location = selected?.location,
                    zone = zone,
                    recenterSignal = recenter,
                    onLongPress = { point ->
                        pendingCenter = point
                        zoneDialog = true
                    }
                )
                if (selected?.location == null) {
                    Surface(
                        modifier = Modifier.align(Alignment.Center).padding(16.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 2.dp
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("مفيش موقع لسه", fontWeight = FontWeight.SemiBold)
                            Text(
                                "اضغط «موقع» عشان تطلب آخر موقع من الجهاز المختار.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                FloatingActionButton(
                    onClick = { recenter += 1 },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp)
                ) {
                    Icon(Icons.Filled.LocationOn, contentDescription = "توسيط على آخر موقع")
                }
            }

            // 7. Commands: always aimed at the selected child.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("حالة", Icons.Filled.Info, Modifier.weight(1f)) { onCommand("status") }
                    ActionButton("موقع", Icons.Filled.Place, Modifier.weight(1f)) { onCommand("location") }
                    ActionButton("صورة", AmaanIcons.Camera, Modifier.weight(1f)) { onCommand("photo_back") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("سيلفي", Icons.Filled.Face, Modifier.weight(1f)) { onCommand("photo_front") }
                    ActionButton("نطاق", AmaanIcons.Zone, Modifier.weight(1f)) {
                        pendingCenter = selected?.location
                        radius = state.zoneRadiusM.toFloat()
                        zoneDialog = true
                    }
                    ActionButton("إلغاء ربط", Icons.Filled.Close, Modifier.weight(1f), danger = true) {
                        confirmUnpair = true
                    }
                }
            }

            if (selected?.lastPhotoPath != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        PhotoThumb(selected.lastPhotoPath, size = 64) { onOpenPhoto(selected.lastPhotoPath) }
                        Column(modifier = Modifier.padding(start = 12.dp)) {
                            Text("آخر صورة لـ${selected.name}", fontWeight = FontWeight.SemiBold)
                            Text(
                                relativeTime(selected.lastPhotoAt),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    if (zoneDialog) {
        val center = pendingCenter ?: selected?.location
        AlertDialog(
            onDismissRequest = { zoneDialog = false },
            title = { Text("نطاق الأمان") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "اضغط مطولاً على الخريطة لتحديد المركز، وبعدها اختار نصف القطر. النطاق بيتطبق على الجهاز المختار بس.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text("نصف القطر: ${radius.toInt()} متر", fontWeight = FontWeight.SemiBold)
                    Slider(value = radius, onValueChange = { radius = it }, valueRange = 100f..2000f, steps = 18)
                    Text(
                        if (center == null) "مفيش مركز محدد."
                        else String.format(Locale.US, "المركز: %.5f، %.5f", center.lat, center.lon),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (center != null) onSetZone(center.lat, center.lon, radius.toInt())
                        zoneDialog = false
                    },
                    enabled = center != null
                ) { Text("تفعيل النطاق") }
            },
            dismissButton = {
                Row {
                    if (zone != null) {
                        TextButton(onClick = {
                            onClearZone()
                            zoneDialog = false
                        }) { Text("إلغاء النطاق") }
                    }
                    TextButton(onClick = { zoneDialog = false }) { Text("إغلاق") }
                }
            }
        )
    }

    if (confirmUnpair && selected != null) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text("إلغاء ربط ${selected.name}") },
            text = {
                Text(
                    "هيتم إلغاء الجهاز ده على الخادم، وأوامره المعلقة هتتلغي، وصوره المحفوظة على الموبايل ده هتتمسح. الأبناء التانيين وبياناتهم ما هيتلمسوش."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnpair = false
                    onUnpair()
                }) { Text("ألغِ ربط الجهاز") }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnpair = false }) { Text("رجوع") }
            }
        )
    }
}

/** One child, as a card you can tap to make active. No invented values: missing means "—". */
@Composable
private fun ChildCard(child: ChildView, selected: Boolean, onClick: () -> Unit) {
    val container = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
    Card(
        modifier = Modifier.size(width = 150.dp, height = 96.dp),
        colors = CardDefaults.cardColors(containerColor = container),
        elevation = CardDefaults.cardElevation(defaultElevation = if (selected) 3.dp else 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp)
                .then(Modifier),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ConnectionDot(child.online == true || child.lastSeenAt > 0)
                Text(
                    "  ${child.name}",
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1
                )
            }
            Text(
                "بطارية: ${child.battery?.let { "$it٪" } ?: "—"}",
                style = MaterialTheme.typography.labelSmall
            )
            Text(
                child.lastSeenAt.takeIf { it > 0 }?.let { "آخر ظهور ${relativeTime(it)}" } ?: "لسه مفيش بيانات",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            TextButton(onClick = onClick) {
                Text(if (selected) "مختار" else "اختار", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
