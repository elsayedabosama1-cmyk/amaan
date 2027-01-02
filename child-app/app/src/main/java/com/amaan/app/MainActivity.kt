package com.amaan.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val Navy = Color(0xFF0B1B33)
private val Teal = Color(0xFF34C8A6)
private val Panel = Color(0xFF15294A)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { AmaanApp(this) } }
    }
}

@Composable
fun AmaanApp(act: ComponentActivity) {
    val consent = remember { ConsentStore(act) }
    var consented by remember { mutableStateOf(consent.isActive) }
    var refused by remember { mutableStateOf(false) }

    MaterialTheme(colorScheme = darkColorScheme(primary = Teal, background = Navy, surface = Panel)) {
        var showLog by remember { mutableStateOf(false) }
        Box(Modifier.fillMaxSize().background(Navy).statusBarsPadding().navigationBarsPadding()) {
            if (!consented) {
                ConsentScreen(
                    refused = refused,
                    onAccept = {
                        consent.record(ConsentText.VERSION, System.currentTimeMillis())
                        consented = true; refused = false
                    },
                    onRefuse = {
                        Settings(act).guardOn = false
                        consent.clear()
                        refused = true
                    },
                )
            } else if (showLog) {
                CommandLogScreen(act) { showLog = false }
            } else {
                ChildScreen(act, onOpenLog = { showLog = true }, onConsentRevoked = { consented = false; refused = false })
            }
        }
    }
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(16.dp)).padding(16.dp), content = content)
}

private fun consentDate(ms: Long): String =
    if (ms <= 0L) "—" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))

/**
 * Shown before anything is switched on. Nothing is preselected: the box starts empty and the
 * activate button stays disabled until it is ticked. Declining leaves the app doing nothing.
 */
@Composable
private fun ConsentScreen(refused: Boolean, onAccept: () -> Unit, onRefuse: () -> Unit) {
    var checked by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("قبل ما أمان يشتغل", color = Teal, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(
            "التطبيق ده هيتحط على الجهاز ده، فلازم اللي الجهاز بتاعه يقرا اللي جاي ويوافق عليه قبل ما أي حاجة تشتغل. " +
                "من غير موافقة، التطبيق مش هيتفعّل خالص.",
            color = Color.White, fontSize = 12.sp
        )
        Card {
            Text("اللي التطبيق بيعمله", color = Teal, fontSize = 15.sp)
            Spacer(Modifier.height(8.dp))
            ConsentText.POINTS.forEach { point ->
                Text("• $point", color = Color.White, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
            }
        }
        Card {
            Text("السياسة الكاملة", color = Teal, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            Text(
                "قبل ما توافق، تقدر تقرا النص الكامل للسياسة وصفحة حماية الطفل. الموافقة دي على النص اللي فوق، والصفحات دي بتشرحه بالتفصيل.",
                color = Color.White, fontSize = 12.sp
            )
            val linkCtx = androidx.compose.ui.platform.LocalContext.current
            TextButton(onClick = { openUrl(linkCtx, SupportLinks.PRIVACY) }) {
                Text("سياسة الخصوصية", color = Teal, fontSize = 13.sp)
            }
            TextButton(onClick = { openUrl(linkCtx, SupportLinks.CHILD_SAFETY) }) {
                Text("حماية الطفل", color = Teal, fontSize = 13.sp)
            }
        }
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = checked, onCheckedChange = { checked = it })
                Text(
                    "قريت البنود اللي فوق كلها وفهمتها، وموافقة إن التطبيق يشتغل بالشكل ده.",
                    color = Color.White, fontSize = 13.sp
                )
            }
        }
        Button(onClick = onAccept, enabled = checked, modifier = Modifier.fillMaxWidth()) { Text("أوافق وأفعّل أمان") }
        TextButton(onClick = onRefuse, modifier = Modifier.fillMaxWidth()) { Text("مش موافقة", color = Color.White) }
        if (refused) {
            Card {
                Text("مفيش تفعيل", color = Teal, fontSize = 15.sp)
                Spacer(Modifier.height(6.dp))
                Text(
                    "من غير موافقة، التطبيق مش هيتفعّل: مش هيقرا الموقع، ولا هيصوّر، ولا هيبعت أي حاجة.",
                    color = Color.White, fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun ChildScreen(act: ComponentActivity, onOpenLog: () -> Unit, onConsentRevoked: () -> Unit) {
    val s = remember { Settings(act) }
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(s.childName) }
    var relayUrl by remember { mutableStateOf(s.relayUrl) }
    var code by remember { mutableStateOf("") }
    var guardOn by remember { mutableStateOf(s.guardOn) }
    var beacon by remember { mutableStateOf(s.beaconMinutes) }
    var status by remember { mutableStateOf<Status?>(null) }
    var paired by remember { mutableStateOf(s.paired) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var photoAllowed by remember { mutableStateOf(s.photoRequestsAllowed) }
    var streamAllowed by remember { mutableStateOf(s.streamAllowed) }
    var appListSharing by remember { mutableStateOf(s.appListSharing) }
    // A pairing claim produces a proposal to confirm, never a pairing: the person holding this phone
    // has to read who is on the other side before the app starts obeying them.
    var pairStep by remember { mutableStateOf<PairStep?>(null) }
    var tick by remember { mutableIntStateOf(0) }

    val fgPerms = remember {
        mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.CAMERA).apply {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()
    }
    val fgLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val bgLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }

    fun granted(p: String) = act.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun startStop(on: Boolean) {
        s.guardOn = on; guardOn = on
        val svc = Intent(act, GuardService::class.java)
        if (on) {
            // The foreground type is chosen inside GuardService.onStartCommand: location always,
            // camera only while a capture or a stream runs. Nothing here asks for dataSync.
            if (Build.VERSION.SDK_INT >= 26) act.startForegroundService(svc) else act.startService(svc)
            GuardWatchdog.schedule(act)
        } else {
            // The parent must hear about this, and so must every part of protection: the geofence
            // registration, the block monitor and the watchdog alarm are not this service, and a
            // stop that only stopped the service left them running. Protection.stopAll is the one
            // place that turns all of it off.
            Protection.stopAll(act, "الحماية اتوقفت من فون ${s.childName}")
            tick++
        }
    }

    // Coming back to the app after a reboot, an update or a system kill: bring protection up again.
    LaunchedEffect(Unit) {
        if (status == null) status = DeviceStatus.read(act)
        if (s.paired && s.guardOn) startStop(true)
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            fgLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("أمان - فون $name", color = Teal, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("الجهاز ده عارف إنه متابَع. فيه إشعار ثابت طول ما الحماية شغالة.", color = Color.White, fontSize = 12.sp)
        if (s.notice.isNotBlank()) {
            Text(s.notice, color = Teal, fontSize = 12.sp)
        }

        Card {
            OutlinedTextField(value = name, onValueChange = { name = it; s.childName = it }, label = { Text("اسمك") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }

        Card {
            Text("الربط", color = Teal, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            if (paired) {
                Text("متربط بتطبيق والدك ✅", color = Teal, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                // Unlinking is the parent's decision only: there is no button here on purpose.
                Text("الربط بيتلغى من تطبيق والدك. لو محتاجة أي تغيير، كلميه.", color = Color.White, fontSize = 12.sp)
            } else {
                Text("خُد كود الربط من تطبيق والدك واكتبه هنا مع عنوان السيرفر.", color = Color.White, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                if (s.relayUrlEditable) {
                    // Debug builds only. A release build answers to the address compiled into it: a
                    // field anyone holding the phone can edit is a field that turns this app into
                    // someone else's the moment it is changed.
                    OutlinedTextField(
                        value = relayUrl,
                        onValueChange = { relayUrl = it; s.relayUrl = it },
                        label = { Text("عنوان السيرفر (نسخة تجريبية)") },
                        placeholder = { Text("https://amaan-relay.xxxx.workers.dev") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                } else {
                    Text("السيرفر: ${s.relayUrl}", color = Color.White, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.uppercase().take(8) },
                    label = { Text("كود الربط") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    enabled = !busy && relayUrl.isNotBlank() && code.length == 8,
                    onClick = {
                        busy = true
                        message = ""
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                RelayClient(act, s).claimPairing(code)
                            }
                            busy = false
                            if (result.error != null) {
                                message = result.error
                            } else {
                                when (val step = result.step) {
                                    is PairStep.Refused -> message = Pairing.text(step.reason)
                                    is PairStep.Confirm -> pairStep = step
                                    null -> message = "رد غير مفهوم من السيرفر"
                                }
                            }
                        }
                    },
                ) { Text(if (busy) "بيتم الربط..." else "اربط الجهاز") }
            }
            if (message.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(message, color = Color.White, fontSize = 12.sp)
            }
        }

        val proposed = pairStep
        if (proposed is PairStep.Confirm) {
            Card {
                Text("قبل الربط: مين هيراقب الجهاز ده؟", color = Teal, fontSize = 15.sp)
                Spacer(Modifier.height(8.dp))
                Text("الاسم: ${proposed.parentName}", color = Color.White, fontSize = 13.sp)
                Text("بصمة المفتاح: ${proposed.fingerprint}", color = Color.White, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                Text(
                    "قارني البصمة دي باللي ظاهرة على تطبيق والدك. لو مش هي، متوافقيش: أي حد عنده الكود " +
                        "بيبقى هو «الوالد» بعد الربط، ويقدر يطلب صور وموقع.",
                    color = Color(0xFFFFD54F), fontSize = 12.sp,
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        s.parentPubkey = proposed.parentJwk
                        s.parentName = proposed.parentName
                        s.parentConfirmedAt = System.currentTimeMillis()
                        s.householdId = proposed.householdId
                        s.paired = true
                        paired = true
                        pairStep = null
                        code = ""
                        message = "تم الربط بعد ما أكدتي مين هيراقب. الحماية اشتغلت."
                        // Protection must not wait for someone to flip a switch.
                        startStop(true)
                    },
                ) { Text("أيوه، ده والدي — اربط") }
                TextButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        pairStep = null
                        message = "الربط اتلغى. مفيش مفتاح اتخزن ومفيش حاجة اتشغلت."
                    },
                ) { Text("لأ، مش هو", color = Color.White) }
            }
        }

        Card {
            Text("الحماية", color = Teal, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            // "محمي" only when every part is really live: consent, pairing, the service, the
            // permissions, the zone if one was set, the block monitor if anything is blocked, and
            // the watchdog. Anything missing is named instead of hidden behind a green switch.
            val report = remember(tick, guardOn, paired) { Protection.report(act) }
            Text(
                report.headline,
                color = if (report.protected) Teal else Color(0xFFFFD54F),
                fontSize = 13.sp,
            )
            Spacer(Modifier.height(6.dp))
            // Not part of "محمي": uninstall protection is a different promise, and the phone says
            // which of the three states it is really in instead of calling an administrator a wall.
            Text(DeviceOwner.statusText(act), color = Color.White, fontSize = 11.sp)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (guardOn) "الحماية مطلوبة" else "الحماية مطفية", color = Color.White, modifier = Modifier.weight(1f))
                Switch(checked = guardOn, onCheckedChange = { startStop(it) })
            }
            val missing = remember(tick) { fgPerms.filter { !granted(it) } }
            val bgGranted = remember(tick) { granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }
            if (missing.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("لسه ناقص إذن الموقع و/أو الكاميرا - من غيرهم أوامر \"فين\" و\"صورة\" مش هتشتغل.", color = Color.White, fontSize = 12.sp)
                Button(onClick = { fgLauncher.launch(fgPerms) }) { Text("اسمح بالموقع والكاميرا") }
            } else if (Build.VERSION.SDK_INT >= 29 && !bgGranted) {
                Spacer(Modifier.height(8.dp))
                Text("عشان الموقع يشتغل والتطبيق مقفول، محتاج إذن \"طول الوقت\" كمان.", color = Color.White, fontSize = 12.sp)
                Button(onClick = { bgLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }) { Text("اسمح بالموقع طول الوقت") }
            }
            if (guardOn && Build.VERSION.SDK_INT >= 23) {
                val pm = act.getSystemService(android.os.PowerManager::class.java)
                val ignoring = pm?.isIgnoringBatteryOptimizations(act.packageName) == true
                if (!ignoring) {
                    Spacer(Modifier.height(8.dp))
                    Text("عشان أندرويد ما يقفلش أمان وهو في الخلفية، استثنيه من توفير الطاقة.", color = Color.White, fontSize = 12.sp)
                    Button(onClick = {
                        runCatching {
                            act.startActivity(
                                Intent(
                                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                    android.net.Uri.parse("package:" + act.packageName)
                                )
                            )
                        }
                    }) { Text("استثناء من توفير الطاقة") }
                }
            }
            if (guardOn && Build.VERSION.SDK_INT >= 31 && !GuardWatchdog.canWakeExactly(act)) {
                Spacer(Modifier.height(8.dp))
                Text("عشان أمان يرجع لوحده لو أندرويد قفله، اسمح له بـ«التنبيهات والتذكيرات».", color = Color(0xFFFFD54F), fontSize = 12.sp)
                Button(onClick = {
                    runCatching {
                        act.startActivity(
                            Intent(
                                android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                android.net.Uri.parse("package:" + act.packageName)
                            )
                        )
                    }
                }) { Text("اسمح بالتنبيهات والتذكيرات") }
            }
            if (missing.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("كل قد إيه يتبعت تحديث تلقائي؟", color = Color.White, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "مفيش", 15 to "15 د", 30 to "30 د", 60 to "ساعة").forEach { (m, label) ->
                        FilterChip(selected = beacon == m, onClick = { beacon = m; s.beaconMinutes = m }, label = { Text(label) })
                    }
                }
            }
        }

        Card {
            Text("الكاميرا", color = Teal, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("طلبات الصور من والدي", color = Color.White, modifier = Modifier.weight(1f), fontSize = 13.sp)
                Switch(
                    checked = photoAllowed,
                    onCheckedChange = {
                        photoAllowed = it
                        s.photoRequestsAllowed = it
                    }
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (photoAllowed) "مفتوحة: لو والدك طلب صورة، التطبيق بياخدها ويبعتها."
                else "مقفولة (الافتراضي): مفيش صورة بتتاخد، ووالدك بيوصله إن الطلب اترفض.",
                color = if (photoAllowed) Color(0xFFFFD54F) else Color.White,
                fontSize = 12.sp,
            )
        }

        Card {
            Text("بث الكاميرا", color = Teal, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("بث الكاميرا من والدي", color = Color.White, modifier = Modifier.weight(1f), fontSize = 13.sp)
                Switch(
                    checked = streamAllowed,
                    onCheckedChange = {
                        streamAllowed = it
                        s.streamAllowed = it
                    }
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (streamAllowed) "مفتوح: لو والدك طلب بث، التطبيق بياخد صور متتابعة ٣٠ ثانية ويبعتهم."
                else "مقفول (الافتراضي): مفيش بث، ووالدك بيوصله إن الطلب اترفض.",
                color = if (streamAllowed) Color(0xFFFFD54F) else Color.White,
                fontSize = 12.sp,
            )
        }

        Card {
            Text("قائمة التطبيقات (اختياري)", color = Teal, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("إرسال أسماء التطبيقات المثبتة لوالدي", color = Color.White, modifier = Modifier.weight(1f), fontSize = 13.sp)
                Switch(
                    checked = appListSharing,
                    onCheckedChange = {
                        appListSharing = it
                        s.appListSharing = it
                    }
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (appListSharing) "مفعّلة: أسماء التطبيقات المثبتة بتتبعت لوالدك عشان يختار منها اللي يحجبه."
                else "مقفولة (الافتراضي): مفيش أسماء تطبيقات بتتبعت. الحجب بيشتغل من قائمة والدك برضه.",
                color = if (appListSharing) Color(0xFFFFD54F) else Color.White,
                fontSize = 12.sp,
            )
        }

        Card {
            Text("النطاق الجغرافي", color = Teal, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            if (s.geofenceArmed && s.geofenceRadius > 0f) {
                Text("شغال: نطاق ${s.geofenceRadius.toInt()} متر. هيوصل تنبيه لو خرجتي منه أو رجعتي له.", color = Color.White, fontSize = 12.sp)
            } else {
                Text("لسه مفيش نطاق محدد. النطاق بيتحدد من تطبيق ولي الأمر.", color = Color.White, fontSize = 12.sp)
            }
        }

        Card {
            Text("حالة دلوقتي", color = Teal, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            val shown = status
            if (shown != null) {
                Text(DeviceStatus.format(name, shown), color = Color.White, fontSize = 13.sp)
            } else {
                Text("مقدرتش أقرا حالة الجهاز.", color = Color(0xFFFFD54F), fontSize = 13.sp)
            }
            Spacer(Modifier.height(6.dp))
            if (s.lastError.isNotBlank()) {
                Text("آخر خطأ إرسال: ${s.lastError}", color = Color(0xFFFF8A80), fontSize = 12.sp)
            } else if (s.lastSendAt > 0L) {
                val ago = ((System.currentTimeMillis() - s.lastSendAt) / 1000L).coerceAtLeast(0L)
                Text("آخر إرسال للسيرفر: قبل $ago ثانية", color = Teal, fontSize = 12.sp)
            } else {
                Text("لسه مفيش أي إرسال للسيرفر — جرّب الزرار ده.", color = Color(0xFFFFD54F), fontSize = 12.sp)
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    val st = DeviceStatus.read(act)
                    status = st
                    message = ""
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            RelayClient(act, s).postEvent(
                                JSONObject()
                                    .put("type", "status")
                                    .put("battery", st.batteryPct)
                                    .put("locked", st.locked)
                                    .put("ts", System.currentTimeMillis())
                            )
                        }
                        message = if (ok) "الحالة اتبعتت للسيرفر ✅" else "فشل الإرسال: ${s.lastError}"
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Teal, contentColor = Navy)
            ) { Text("إرسال الحالة دلوقتي", color = Navy, fontSize = 13.sp) }
        }

        Card {
            Text("الموافقة", color = Teal, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            val consent = remember { ConsentStore(act) }
            Text(
                "موافقة مسجّلة بتاريخ ${consentDate(consent.acceptedAt)} — نسخة النص ${consent.version}.",
                color = Color.White, fontSize = 12.sp
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = {
                // Consent withdrawn means everything stops, not just the service: the geofence, the
                // blocks and the watchdog go with it, and the parent is told.
                Protection.stopAll(act, "الموافقة اتسحبت على فون ${s.childName}. الحماية وقفت")
                consent.clear()
                guardOn = false
                onConsentRevoked()
            }) { Text("سحب الموافقة وإيقاف أمان", color = Color.White) }
        }

        Card {
            Text("المساعدة والدعم", color = Teal, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            Text(
                "الجهاز ده متابَع من ولي أمرك. لو محتاجة مساعدة أو عندك سؤال عن البيانات، استخدمي البنود دي.",
                color = Color.White, fontSize = 12.sp
            )
            TextButton(onClick = { openUrl(act, SupportLinks.PRIVACY) }) {
                Text("سياسة الخصوصية", color = Teal, fontSize = 13.sp)
            }
            TextButton(onClick = { openUrl(act, SupportLinks.CHILD_SAFETY) }) {
                Text("حماية الطفل", color = Teal, fontSize = 13.sp)
            }
            TextButton(onClick = { openUrl(act, SupportLinks.TERMS) }) {
                Text("الشروط والأحكام", color = Teal, fontSize = 13.sp)
            }
            TextButton(onClick = {
                openUrl(
                    act,
                    "mailto:${SupportLinks.SUPPORT_EMAIL}?subject=" +
                        android.net.Uri.encode("أمان — سؤال عن جهازي")
                )
            }) { Text("اتصل بنا", color = Teal, fontSize = 13.sp) }

            var checking by remember { mutableStateOf(false) }
            var updateText by remember { mutableStateOf<String?>(null) }
            TextButton(
                enabled = !checking,
                onClick = {
                    checking = true
                    updateText = null
                    kotlin.concurrent.thread {
                        val r = UpdateCheck.check(act)
                        updateText = when (r) {
                            is UpdateResult.Current -> "أنت على آخر إصدار (${r.version})."
                            is UpdateResult.Newer ->
                                "فيه إصدار أحدث: ${r.version} (${r.versionCode}). اطلبي من ولي أمرك يحدّث التطبيق."
                            is UpdateResult.Failed -> "مش قادر أتأكد من التحديث دلوقتي (${r.reason})."
                        }
                        checking = false
                    }
                }
            ) { Text(if (checking) "بيبحث…" else "البحث عن تحديثات", color = Teal, fontSize = 13.sp) }
            updateText?.let { Text(it, color = Color.White, fontSize = 12.sp) }
        }

        CommandLogCard(act, onOpenLog)
    }
}

/** The last few command lines on the main screen, with the way into the full log. */
@Composable
private fun CommandLogCard(act: ComponentActivity, onOpenLog: () -> Unit) {
    var entries by remember { mutableStateOf(CommandLog.read(act).take(3)) }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("سجل الأوامر", color = Teal, fontSize = 15.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                entries = CommandLog.read(act).take(3)
            }) { Text("تحديث", color = Teal, fontSize = 12.sp) }
        }
        if (entries.isEmpty()) {
            Text("لسه مفيش أي أمر وصل الفون.", color = Color.White, fontSize = 12.sp)
        } else {
            entries.forEach { entry ->
                Text(entry.line(), color = Color.White, fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = onOpenLog, colors = ButtonDefaults.buttonColors(containerColor = Teal, contentColor = Navy)) {
            Text("عرض آخر ٥٠ سطر", color = Navy, fontSize = 13.sp)
        }
    }
}

/** Full log screen: newest first, 50 lines, with copy and clear. */
@Composable
private fun CommandLogScreen(act: ComponentActivity, onBack: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var tick by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf(CommandLog.read(act).take(50)) }
    LaunchedEffect(tick) { entries = CommandLog.read(act).take(50) }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("سجل الأوامر", color = Teal, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = onBack) { Text("رجوع", color = Teal) }
        }
        Text("كل أمر وصل الفون، جه من سوكيت ولا بول، وإيه اللي حصل فيه. الأحدث فوق.", color = Color.White, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { tick++ }, colors = ButtonDefaults.buttonColors(containerColor = Teal, contentColor = Navy)) {
                Text("تحديث", color = Navy, fontSize = 12.sp)
            }
            Button(
                onClick = { clipboard.setText(AnnotatedString(entries.joinToString("\n") { it.line() })) },
                colors = ButtonDefaults.buttonColors(containerColor = Teal, contentColor = Navy)
            ) { Text("نسخ الكل", color = Navy, fontSize = 12.sp) }
            Button(
                onClick = { CommandLog.clear(act); tick++ },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7A1F1F), contentColor = Color.White)
            ) { Text("مسح", color = Color.White, fontSize = 12.sp) }
        }
        if (entries.isEmpty()) {
            Text("مفيش أي أمر وصل لحد الآن.", color = Color(0xFFFFD54F), fontSize = 13.sp)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                items(entries) { entry ->
                    Text(entry.line(), color = Color.White, fontSize = 11.sp)
                }
            }
        }
    }
}

/** بيفتح صفحة منشورة في المتصفح. أي فشل بيتساب من غير ما يوقّع التطبيق. */
private fun openUrl(ctx: android.content.Context, url: String) {
    runCatching {
        ctx.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
