package com.amaan.parent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.amaan.parent.data.SupportLinks
import com.amaan.parent.data.UpdateCheck
import com.amaan.parent.data.UpdateResult
import kotlinx.coroutines.launch

/**
 * المساعدة والدعم: نفس بنود باقي تطبيقات المطوّر، وبنفس البريد.
 * كل بند بيفتح صفحة منشورة أو بيفتح البريد — مفيش نص جوه التطبيق بيتغيّر لوحده.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var update by remember { mutableStateOf<UpdateResult?>(null) }

    fun open(url: String) {
        runCatching {
            ctx.startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun mail(subject: String) {
        open("mailto:${SupportLinks.SUPPORT_EMAIL}?subject=" + android.net.Uri.encode(subject))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("المساعدة والدعم") },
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
            SectionCard(title = "تواصل معانا") {
                Text(
                    "البريد: ${SupportLinks.SUPPORT_EMAIL} — بنرد خلال ٢٤ ساعة في أيام العمل.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = { mail("استفسار عن أمان (الوالد)") },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("اتصل بنا") }
                OutlinedButton(
                    onClick = { mail("مركز خدمة العملاء — أمان (الوالد)") },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("مركز خدمة العملاء") }
            }

            SectionCard(title = "السياسات والحقوق") {
                OutlinedButton(
                    onClick = { open(SupportLinks.PRIVACY) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("سياسة الخصوصية") }
                OutlinedButton(
                    onClick = { open(SupportLinks.TERMS) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("الشروط والأحكام") }
                OutlinedButton(
                    onClick = { open(SupportLinks.CHILD_SAFETY) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("حماية الطفل") }
                Text(
                    "صفحة حماية الطفل بتشرح الالتزامات، وإزاي تبلّغ عن إساءة استخدام، ومدة الاحتفاظ بالبيانات.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            SectionCard(title = "الإصدار") {
                val ver = remember {
                    runCatching {
                        @Suppress("DEPRECATION")
                        val i = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
                        "${i.versionName} (${i.versionCode})"
                    }.getOrDefault("—")
                }
                Text("الإصدار المثبّت: $ver", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(
                    onClick = {
                        if (!checking) {
                            checking = true
                            update = null
                            scope.launch {
                                update = UpdateCheck.check(ctx)
                                checking = false
                            }
                        }
                    },
                    enabled = !checking,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (checking) "بيبحث…" else "البحث عن تحديثات") }

                when (val u = update) {
                    is UpdateResult.Current -> Text(
                        "أنت على آخر إصدار ($ver).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    is UpdateResult.Newer -> {
                        Text(
                            "فيه إصدار أحدث: ${u.version} (${u.versionCode}).",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        u.sha256?.let {
                            Text(
                                "بصمة الملف: ${it.take(16)}… — قارنها بالصفحة قبل التثبيت.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = { open(u.pageUrl.ifBlank { SupportLinks.POLICIES_BASE }) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("افتح صفحة التنزيل") }
                    }
                    is UpdateResult.Failed -> Text(
                        "مش قادر أتأكد من التحديث دلوقتي (${u.reason}). جرّب تاني بعد شوية.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    null -> Unit
                }
            }
        }
    }
}
