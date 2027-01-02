package com.amaan.parent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import com.amaan.parent.data.RepoState
import java.util.Locale

/**
 * One child in full: where the phone is, how it is doing, and the commands that act on it — and on
 * it alone, because every command is addressed to the selected child's device id.
 */
@Composable
fun ChildDetailScreen(
    state: RepoState,
    child: ChildView?,
    onCommand: (String) -> Unit,
    onSetZone: (Double, Double, Int) -> Unit,
    onClearZone: () -> Unit,
    onUnpair: () -> Unit,
    onOpenPhoto: (String?) -> Unit,
    onOpenBlock: () -> Unit,
    onBack: () -> Unit
) {
    var confirmUnpair by remember { mutableStateOf(false) }

    if (child == null) {
        Surface(modifier = Modifier.fillMaxSize(), color = DesignColors.PageBackground) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text("الجهاز ده مش موجود في البيت", fontWeight = FontWeight.Bold, color = DesignColors.Navy)
                TextButton(onClick = onBack) { Text("رجوع") }
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DesignColors.PageBackground)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The same picture the card shows, or the initials while there is none.
            AvatarImage(
                path = state.avatars[child.id],
                initials = initials(child.name),
                size = 44.dp,
                background = DesignColors.Navy
            )
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(child.name, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = DesignColors.Navy)
                Text("جهاز الطفل المرتبط", fontSize = 11.sp, color = DesignColors.MutedText)
            }
            TextButton(onClick = onBack) { Text("رجوع") }
        }

        Surface(
            modifier = Modifier.fillMaxWidth().clickable { onOpenBlock() },
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFFE8F0F8)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "حجب التطبيقات",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = DesignColors.Navy,
                    modifier = Modifier.weight(1f)
                )
                Text("اختيار تطبيق ومدة", fontSize = 11.sp, color = DesignColors.MutedText)
            }
        }

        Surface(shape = RoundedCornerShape(18.dp), color = androidx.compose.ui.graphics.Color.White) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("الحالة", fontWeight = FontWeight.Bold, color = DesignColors.Navy)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatPill("البطارية", child.battery?.let { "$it٪" } ?: "—", Modifier.weight(1f))
                    StatPill("القفل", when (child.locked) { true -> "مقفول"; false -> "مفتوح"; null -> "—" }, Modifier.weight(1f))
                    StatPill("آخر ظهور", child.lastSeenAt.takeIf { it > 0 }?.let { relativeTime(it) } ?: "—", Modifier.weight(1f))
                }
                Text(
                    child.location?.let { String.format(Locale.US, "الموقع: %.5f، %.5f", it.lat, it.lon) } ?: "مفيش موقع لسه",
                    fontSize = 12.sp,
                    color = DesignColors.MutedText
                )
                Text(
                    if (state.sync.ok == true) "آخر مزامنة نجحت" else "آخر مزامنة فشلت: ${state.sync.lastError ?: "—"}",
                    fontSize = 11.sp,
                    color = DesignColors.MutedText
                )
                // The other half of pairing: the child's own phone shows this fingerprint next to
                // the parent's name, and the parent can compare the same eleven characters here.
                Text(
                    child.fingerprint?.let { "بصمة مفتاح الجهاز: $it — قارنها باللي ظاهرة على فونها" }
                        ?: "بصمة مفتاح الجهاز: لسه ما وصلتش (بتوصل مع أول تحديث حالة)",
                    fontSize = 11.sp,
                    color = DesignColors.MutedText
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("حالة", Icons.Filled.Info, Modifier.weight(1f)) { onCommand("status") }
                ActionButton("موقع", Icons.Filled.Place, Modifier.weight(1f)) { onCommand("location") }
                ActionButton("صورة", AmaanIcons.Camera, Modifier.weight(1f)) { onCommand("photo_back") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("سيلفي", Icons.Filled.Face, Modifier.weight(1f)) { onCommand("photo_front") }
                ActionButton("نطاق", AmaanIcons.Zone, Modifier.weight(1f)) {
                    val point = child.location
                    if (point != null) onSetZone(point.lat, point.lon, state.zoneRadiusM) else onClearZone()
                }
                ActionButton("إلغاء ربط", Icons.Filled.Close, Modifier.weight(1f), danger = true) { confirmUnpair = true }
            }
        }

        if (child.lastPhotoPath != null) {
            Surface(shape = RoundedCornerShape(16.dp), color = androidx.compose.ui.graphics.Color.White) {
                Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    PhotoThumb(child.lastPhotoPath, size = 64) { onOpenPhoto(child.lastPhotoPath) }
                    Column(Modifier.padding(start = 12.dp)) {
                        Text("آخر صورة", fontWeight = FontWeight.SemiBold, color = DesignColors.Navy)
                        Text(relativeTime(child.lastPhotoAt), fontSize = 11.sp, color = DesignColors.MutedText)
                    }
                }
            }
        }

        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "إلغاء الربط بيمسح صور الجهاز ده من الموبايل. الأبناء التانيين ما هيتلمسوش.",
                    fontSize = 11.sp,
                    color = DesignColors.MutedText,
                    modifier = Modifier.weight(1f)
                )
                androidx.compose.material3.Icon(
                    Icons.Filled.LocationOn,
                    contentDescription = null,
                    tint = DesignColors.HeaderBottom
                )
            }
        }
    }

    if (confirmUnpair) {
        AlertDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text("إلغاء ربط ${child.name}") },
            text = { Text("هيتم إلغاء الجهاز على الخادم ومسح صوره المحفوظة هنا. باقي الأبناء وبياناتهم ما هيتلمسوش.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnpair = false
                    onUnpair()
                }) { Text("ألغِ الربط") }
            },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("رجوع") } }
        )
    }
}
