package com.amaan.parent.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amaan.parent.data.RepoState
import kotlinx.coroutines.delay

@Composable
fun SetupScreen(
    state: RepoState,
    onSaveUrl: (String) -> Unit,
    onSaveName: (String) -> Unit,
    onRegister: () -> Unit,
    onPair: () -> Unit,
    onHealth: () -> Unit,
    onSkip: () -> Unit
) {
    val context = LocalContext.current
    var url by remember(state.baseUrl) { mutableStateOf(state.baseUrl) }
    var name by remember(state.deviceName) { mutableStateOf(state.deviceName) }
    var nowSec by remember { mutableStateOf(System.currentTimeMillis() / 1000L) }

    LaunchedEffect(state.pairExpiresAt) {
        while (true) {
            nowSec = System.currentTimeMillis() / 1000L
            delay(1000L)
        }
    }
    val remaining = (state.pairExpiresAt - nowSec).coerceAtLeast(0L)
    val minutes = remaining / 60
    val seconds = remaining % 60

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            "أمان",
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            "تطبيق الأب. بيتكلم مع موبايل الابنة عن طريق خادم أمان، وكل طلب موقّع بمفتاح الموبايل.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (!state.registered) {
            SectionCard(title = "١. خادم أمان") {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("رابط الخادم") },
                    placeholder = { Text("https://amaan-backend.elsayedabosama1.workers.dev") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("اسم الجهاز") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            onSaveUrl(url)
                            onHealth()
                        },
                        enabled = url.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) { Text("اختبار الاتصال") }
                    Button(
                        onClick = {
                            onSaveUrl(url)
                            onSaveName(name)
                            onRegister()
                        },
                        enabled = url.isNotBlank() && !state.busy,
                        modifier = Modifier.weight(1f)
                    ) { Text(if (state.busy) "جاري التسجيل…" else "تسجيل الجهاز") }
                }
                Text(
                    "المفتاح الخاص بيتولد جوه Keystore الموبايل ومش بيطلع منه أبداً. الخادم عنده المفتاح العام بس، ومفيش أي سر أو توكن في التطبيق.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            SectionCard(title = "٢. ربط موبايل الابنة") {
                if (state.paired) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = AmaanTeal
                        )
                        Text(
                            "  تم الربط",
                            style = MaterialTheme.typography.titleMedium,
                            color = AmaanTeal
                        )
                    }
                    Text(
                        "جهاز الابنة: ${state.childDeviceId?.take(8)}…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(onClick = onSkip, modifier = Modifier.fillMaxWidth()) {
                        Text("افتح الشاشة الرئيسية")
                    }
                } else if (state.pairCode == null) {
                    Text(
                        "ولّد كود ٨ خانات، وادخله على تطبيق الابنة في شاشة الربط. الكود صالح ١٠ دقايق وبيتستخدم مرة واحدة.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Button(onClick = onPair, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                        Text(if (state.busy) "جاري التوليد…" else "توليد كود ربط")
                    }
                } else {
                    Text(
                        "الكود",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            state.pairCode!!.chunked(4).joinToString("  "),
                            style = MaterialTheme.typography.headlineMedium,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 4.sp,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(ClipData.newPlainText("amaan", state.pairCode))
                        }) { Text("نسخ") }
                    }
                    Text(
                        if (remaining > 0) "فاضل ${minutes}:${seconds.toString().padStart(2, '0')} — وبعد كده الكود بيبطل."
                        else "الكود انتهى. ولّد كود جديد.",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (remaining > 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                    )
                    Text(
                        "على موبايل الابنة: شاشة الربط ← اكتب الكود. أول حدث (حالة أو موقع) هو اللي بيثبت الربط هنا.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = onPair, enabled = !state.busy, modifier = Modifier.weight(1f)) {
                            Text("كود جديد")
                        }
                        TextButton(onClick = onSkip, modifier = Modifier.weight(1f)) {
                            Text("الشاشة الرئيسية")
                        }
                    }
                }
            }

            SectionCard(title = "الجهاز") {
                Text(
                    "ID: ${state.deviceId}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "المفتاح: EC P-256 داخل Keystore (${com.amaan.parent.crypto.DeviceKeys.fingerprint()}…)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
