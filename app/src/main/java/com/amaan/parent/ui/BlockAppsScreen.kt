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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amaan.parent.data.AppEntry
import com.amaan.parent.data.BlockLogic
import com.amaan.parent.data.RepoState

/**
 * Blocking apps on the child's phone: pick an app, pick how long, send the command.
 *
 * Two rules the screen keeps. It only offers apps the child's phone actually reported — nothing is
 * invented, and an empty list says the phone has not uploaded one yet. And it shows the state the
 * relay reports: a block that is still on its way, one the phone could not honour, and one that has
 * already expired all read differently, so the parent is never told a block is in force when it is not.
 */
@Composable
fun BlockAppsScreen(
    state: RepoState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onBlock: (String, Int?) -> Unit,
    onUnblock: (String) -> Unit
) {
    val now = System.currentTimeMillis()
    var query by remember { mutableStateOf("") }
    var openFor by remember { mutableStateOf<String?>(null) }
    val childName = state.children.firstOrNull { it.id == state.selectedChildId }?.name ?: "الطفل"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DesignColors.PageBackground)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("حجب التطبيقات", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = DesignColors.Navy)
                Text("اختر تطبيق من موبايل $childName وحدد مدة الحجب", fontSize = 11.sp, color = DesignColors.MutedText)
            }
            TextButton(onClick = onRefresh) { Text("تحديث") }
            TextButton(onClick = onBack) { Text("رجوع") }
        }

        if (state.message != null) {
            Notice(text = state.message, tint = Color(0xFF1B6B3A))
        }
        if (state.error != null) {
            Notice(text = state.error, tint = Color(0xFFC62828))
        }

        if (state.apps.isEmpty()) {
            Surface(shape = RoundedCornerShape(18.dp), color = Color.White) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("لسه مفيش قائمة تطبيقات", fontWeight = FontWeight.Bold, color = DesignColors.Navy)
                    Text(
                        "الموبايل لسه ما رفعش قائمة تطبيقاته. القائمة بتتبعت لما صلاحية «الاستخدام» تكون مفعّلة على موبايل الطفل، وبتتحدّث كل ١٢ ساعة أو لما التطبيقات تتغير.",
                        fontSize = 12.sp,
                        color = DesignColors.MutedText
                    )
                }
            }
            return@Column
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("دوّر على تطبيق") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        val shown = BlockLogic.searchable(state.apps, query)
        if (shown.isEmpty()) {
            Text("مفيش تطبيق بالاسم ده في قائمة الموبايل.", fontSize = 12.sp, color = DesignColors.MutedText)
        }

        for (app in shown) {
            AppRow(
                app = app,
                statusLine = BlockLogic.stateLabel(state.blockCommands, app.packageName, now),
                blocked = BlockLogic.activeBlock(state.blockCommands, app.packageName, now) != null,
                expanded = openFor == app.packageName,
                onToggle = { openFor = if (openFor == app.packageName) null else app.packageName },
                onBlock = { minutes ->
                    openFor = null
                    onBlock(app.packageName, minutes)
                },
                onUnblock = {
                    openFor = null
                    onUnblock(app.packageName)
                }
            )
        }

        Text(
            "الحجب بيبدأ لما الموبايل يستلم الأمر. لو الموبايل مقفول أو مش متصل، الأمر بيستنى لحد ما يرجع.",
            fontSize = 11.sp,
            color = DesignColors.MutedText
        )
        Box(Modifier.height(16.dp))
    }
}

@Composable
private fun AppRow(
    app: AppEntry,
    statusLine: String,
    blocked: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    onBlock: (Int?) -> Unit,
    onUnblock: () -> Unit
) {
    Surface(shape = RoundedCornerShape(16.dp), color = Color.White) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(app.label, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = DesignColors.Navy)
                    Text(app.packageName, fontSize = 10.sp, color = DesignColors.MutedText)
                    Text(statusLine, fontSize = 11.sp, color = if (blocked) Color(0xFFC62828) else DesignColors.MutedText)
                }
                TextButton(onClick = if (blocked) onUnblock else onToggle) {
                    Text(if (blocked) "إلغاء الحجب" else "احجب")
                }
            }
            if (expanded && !blocked) {
                Text("المدة", fontSize = 11.sp, color = DesignColors.MutedText)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((minutes, label) in BlockLogic.DURATIONS) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFFE8F0F8))
                                .clickable { onBlock(minutes) }
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(label, fontSize = 13.sp, color = DesignColors.Navy)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Notice(text: String, tint: Color) {
    Surface(shape = RoundedCornerShape(14.dp), color = tint.copy(alpha = 0.10f)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Warning, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
            Text(text, fontSize = 12.sp, color = tint, modifier = Modifier.padding(start = 8.dp))
        }
    }
}
