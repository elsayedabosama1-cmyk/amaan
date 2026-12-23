package com.amaan.parent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amaan.parent.data.ChildView
import com.amaan.parent.data.GeoPoint
import com.amaan.parent.data.RepoState
import java.util.Locale

/**
 * The map tab: the selected child's last position and the safe zone. It lives on its own tab now,
 * so the home screen can stay a summary instead of half a map.
 */
@Composable
fun MapScreen(
    state: RepoState,
    child: ChildView?,
    onSetZone: (Double, Double, Int) -> Unit,
    onClearZone: () -> Unit
) {
    var recenter by remember { mutableStateOf(0) }
    var zoneDialog by remember { mutableStateOf(false) }
    var pendingCenter by remember { mutableStateOf<GeoPoint?>(null) }
    var radius by remember(state.zoneRadiusM) { mutableStateOf(state.zoneRadiusM.toFloat()) }

    val zone = if (state.zoneLat != null && state.zoneLon != null) {
        ZoneOverlay(state.zoneLat, state.zoneLon, state.zoneRadiusM)
    } else null

    Column(modifier = Modifier.fillMaxSize().background(DesignColors.PageBackground)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("الخريطة", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = DesignColors.Navy, modifier = Modifier.weight(1f))
            Text(
                child?.name ?: "مفيش جهاز مختار",
                fontSize = 12.sp,
                color = DesignColors.MutedText
            )
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AmaanMap(
                modifier = Modifier.fillMaxSize(),
                styleUrl = state.styleUrl,
                location = child?.location,
                zone = zone,
                recenterSignal = recenter,
                onLongPress = { point ->
                    pendingCenter = point
                    zoneDialog = true
                }
            )
            if (child?.location == null) {
                Surface(
                    modifier = Modifier.align(Alignment.Center).padding(20.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White,
                    shadowElevation = 2.dp
                ) {
                    Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("مفيش موقع لسه", fontWeight = FontWeight.Bold, color = DesignColors.Navy)
                        Text(
                            "اطلب «موقع» من تفاصيل الجهاز، وأول ما يوصل هيظهر هنا.",
                            fontSize = 11.sp,
                            color = DesignColors.MutedText
                        )
                    }
                }
            }
            FloatingActionButton(
                onClick = { recenter += 1 },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)
            ) {
                Icon(Icons.Filled.LocationOn, contentDescription = "توسيط")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TextButton(onClick = {
                pendingCenter = child?.location
                zoneDialog = true
            }) { Text("تحديد نطاق") }
            if (zone != null) {
                TextButton(onClick = onClearZone) { Text("إلغاء النطاق") }
            }
        }
    }

    if (zoneDialog) {
        val center = pendingCenter ?: child?.location
        AlertDialog(
            onDismissRequest = { zoneDialog = false },
            title = { Text("نطاق الأمان") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("اضغط مطولاً على الخريطة لتحديد المركز.", fontSize = 12.sp)
                    Text("نصف القطر: ${radius.toInt()} متر", fontWeight = FontWeight.SemiBold)
                    Slider(value = radius, onValueChange = { radius = it }, valueRange = 100f..2000f, steps = 18)
                    Text(
                        if (center == null) "مفيش مركز محدد."
                        else String.format(Locale.US, "المركز: %.5f، %.5f", center.lat, center.lon),
                        fontSize = 11.sp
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
                ) { Text("تفعيل") }
            },
            dismissButton = { TextButton(onClick = { zoneDialog = false }) { Text("إغلاق") } }
        )
    }
}

