package com.amaan.parent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.amaan.parent.crypto.DeviceKeys
import com.amaan.parent.data.RepoState
import com.amaan.parent.data.Store

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: RepoState,
    onBack: () -> Unit,
    onSaveUrl: (String) -> Unit,
    onSaveName: (String) -> Unit,
    onSaveStyle: (String) -> Unit,
    onServiceToggle: (Boolean) -> Unit,
    onRegister: () -> Unit,
    onUnpair: () -> Unit,
    onReset: () -> Unit,
    onDeleteAccount: () -> Unit,
    onAddChild: () -> Unit,
    onOpenProtection: () -> Unit,
    lockEnabled: Boolean,
    onLockToggle: (Boolean) -> Unit,
    onOpenHelp: () -> Unit
) {
    var url by remember(state.baseUrl) { mutableStateOf(state.baseUrl) }
    var name by remember(state.deviceName) { mutableStateOf(state.deviceName) }
    var style by remember(state.styleUrl) { mutableStateOf(state.styleUrl) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("الإعدادات") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { inner ->
        Column(
            modifier = Modifier
                .padding(inner)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // The protection screen is reachable from the home section, but the specification asks
            // for it here too: a parent who is already in the settings should not have to go back
            // and hunt for the shield.
            SectionCard(title = "الحماية") {
                Text(
                    "حالة كل جهاز، آخر اتصال، آخر موقع، وتنبيهات الحماية — وإعادة ربط جهاز.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(onClick = onOpenProtection, modifier = Modifier.fillMaxWidth()) {
                    Text("حالة الحماية")
                }
            }

            // The parent app shows a child's location, opens her camera and reads her alerts. An
            // unlocked phone lying on a table is the whole session, so the app asks for the phone's
            // own lock before it shows anything.
            SectionCard(title = "قفل التطبيق") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("اقفل أمان بقفل الموبايل", fontWeight = FontWeight.SemiBold)
                        Text(
                            "لما تفتح التطبيق بعد فترة، هيطلب قفل الشاشة أو البصمة الأول. " +
                                "لو الموبايل نفسه مفيهوش قفل، مفيش حاجة تتأكد بيها.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = lockEnabled, onCheckedChange = onLockToggle)
                }
            }

            SectionCard(title = "الخادم") {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("رابط خادم أمان") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "لو غيّرت الرابط، الجهاز هيتسجل من جديد على الخادم الجديد.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { onSaveUrl(url) },
                        enabled = url.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) { Text("حفظ") }
                    Button(
                        onClick = {
                            onSaveUrl(url)
                            onRegister()
                        },
                        enabled = url.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) { Text("تسجيل الجهاز") }
                }
            }

            SectionCard(title = "الجهاز") {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        onSaveName(it)
                    },
                    label = { Text("اسم الجهاز") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "ID: ${state.deviceId}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "المفتاح العام: EC P-256 (${DeviceKeys.fingerprint()}…) جوه Keystore",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("الاتصال في الخلفية", fontWeight = FontWeight.SemiBold)
                        Text(
                            "خدمة مستمرة بتخلي التنبيهات توصل والتطبيق مقفول.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = state.serviceEnabled, onCheckedChange = onServiceToggle)
                }
            }

            SectionCard(title = "الصور والتخزين") {
                val storage = state.storage
                Text(
                    "الصور على السيرفر: ٦٠ صورة و١٦ ميجا لكل بيت — الحصة دي مشتركة بين كل الأبناء، مش لكل طفل.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    if (storage == null) "مفيش أرقام استهلاك لسه."
                    else "مستخدم: ${storage.photos ?: 0} صورة" +
                        (storage.bytes?.let { " — ${it / 1024} كيلوبايت" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            SectionCard(title = "الخريطة") {
                OutlinedTextField(
                    value = style,
                    onValueChange = { style = it },
                    label = { Text("رابط ستايل الخريطة") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "الافتراضي ستايل مجاني من غير أي API key.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            style = Store.DEFAULT_STYLE
                            onSaveStyle(Store.DEFAULT_STYLE)
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("الافتراضي") }
                    Button(
                        onClick = { onSaveStyle(style) },
                        enabled = style.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) { Text("حفظ") }
                }
            }

            SectionCard(title = "الأبناء") {
                if (state.children.isEmpty()) {
                    Text("مفيش أبناء مربوطين لسه.", style = MaterialTheme.typography.bodySmall)
                } else {
                    state.children.forEach { child ->
                        Text(
                            "• ${child.name ?: child.id.take(6)}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = DesignColors.Navy
                ) {
                    TextButton(onClick = onAddChild) {
                        Text("+  إضافة طفل", color = androidx.compose.ui.graphics.Color.White)
                    }
                }
            }

            SectionCard(title = "الربط") {
                if (state.paired) {
                    Text(
                        "جهاز الابنة مربوط: ${state.childDeviceId?.take(8)}…",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = onUnpair, modifier = Modifier.fillMaxWidth()) {
                        Text("إلغاء ربط موبايل الابنة")
                    }
                } else {
                    Text(
                        "مفيش جهاز ابنة مربوط.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(onClick = { confirmReset = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("إعادة ضبط الجهاز (تسجيل من جديد)")
                }
            }

            SectionCard(title = "حذف البيانات") {
                Text(
                    "حذف بيانات الأسرة بيمسح كل حاجة على الخادم — الأجهزة والأحداث والصور — وكمان كل حاجة على الجهاز ده. مفيش رجوع بعد الخطوة دي.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = { confirmDelete = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("حذف بيانات الأسرة من الخادم والجهاز") }
            }

            SectionCard(title = "المساعدة والدعم") {
                Text(
                    "اتصل بنا، مركز خدمة العملاء، حماية الطفل، الشروط والأحكام، سياسة الخصوصية، والبحث عن تحديثات.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(onClick = onOpenHelp, modifier = Modifier.fillMaxWidth()) {
                    Text("المساعدة والدعم")
                }
            }

            Text(
                "أمان — تطبيق الأب. مفيش أي سر أو توكن في التطبيق، وكل طلب موقّع بمفتاح Keystore. الصور بتتخزن على الخادم لحد ما تجيبها (٧ أيام بالكتير) وبعدها بتتمسح.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("حذف بيانات الأسرة") },
            text = {
                Text(
                    "هيتم مسح كل بيانات الأسرة من الخادم نهائيًا (الأجهزة والأحداث والصور)، وكل حاجة محفوظة على الجهاز ده، والتطبيق هيرجع لشاشة الإعداد. مفيش رجوع."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDeleteAccount()
                }) { Text("امسح نهائيًا") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("رجوع") }
            }
        )
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("إعادة ضبط") },
            text = {
                Text(
                    "هيتم إلغاء الجهاز على الخادم وتسجيله من جديد بـID جديد، ونفس مفتاح Keystore. الربط هيتلغى كمان."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    onReset()
                }) { Text("اضبط") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text("رجوع") }
            }
        )
    }
}

