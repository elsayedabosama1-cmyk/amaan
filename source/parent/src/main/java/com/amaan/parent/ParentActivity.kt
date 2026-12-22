package com.amaan.parent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Navy = Color(0xFF073A78)
private val DeepBlue = Color(0xFF082D60)
private val Blue = Color(0xFF1266C5)
private val Gold = Color(0xFFC9A45C)
private val Ink = Color(0xFF142C50)
private val Muted = Color(0xFF667995)
private val Page = Color(0xFFF3F7FD)
private val Line = Color(0xFFE1EAF5)

class ParentActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(7, 58, 120)
        window.navigationBarColor = android.graphics.Color.rgb(255, 255, 255)
        window.decorView.systemUiVisibility = 0
        setContent { ParentHomeApp() }
    }
}

@Composable
private fun ParentHomeApp() {
    var selected by remember { mutableStateOf("الرئيسية") }
    var showChild by remember { mutableStateOf(false) }
    MaterialTheme(colorScheme = lightColorScheme(primary = Blue, background = Page, surface = Color.White)) {
        CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl) {
            if (showChild) {
                ChildDetails(onBack = { showChild = false })
            } else {
                Box(Modifier.fillMaxSize().background(Page)) {
                    Column(Modifier.fillMaxSize()) {
                        ParentHeader()
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            when (selected) {
                                "الإعدادات" -> item { LegalScreen() }
                                "الأبناء" -> item { ChildrenScreen() }
                                "الخريطة" -> item { MapScreen() }
                                "التنبيهات" -> item { AlertsScreen() }
                                else -> {
                                    item { ProtectionSummary() }
                                    item {
                                        SectionHeading("أبناؤنا", "👨‍👩‍👧")
                                        ChildCard(onClick = { showChild = true })
                                    }
                                    item { AlertsSection(onViewAll = { selected = "التنبيهات" }) }
                                }
                            }
                        }
                        BottomNavigation(selected = selected, onSelect = { selected = it })
                    }
                }
            }
        }
    }
}

@Composable
private fun ParentHeader() {
    Column(
        Modifier.fillMaxWidth()
            .background(Brush.horizontalGradient(listOf(DeepBlue, Navy, Color(0xFF0C4A91))))
            .statusBarsPadding()
            .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).clip(CircleShape).background(Color.White.copy(alpha = .12f)).border(1.dp, Gold, CircleShape), contentAlignment = Alignment.Center) {
                    Text("أ", color = Color.White, fontSize = 29.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(9.dp))
                Text("أمان", color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold)
            }
            Box(Modifier.size(42.dp).clip(CircleShape).background(Color.White.copy(alpha = .14f)), contentAlignment = Alignment.Center) {
                Text("♧", color = Color.White, fontSize = 22.sp)
            }
            Spacer(Modifier.width(10.dp))
            Box(Modifier.size(42.dp).clip(CircleShape).background(Color(0xFFDAE9F9)), contentAlignment = Alignment.Center) {
                Text("👤", fontSize = 22.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = RoundedCornerShape(30.dp), color = Color(0xFF64748B)) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("●", color = Gold, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(5.dp))
                    Text("الحماية غير متاحة", color = Color.White, fontWeight = FontWeight.Medium, fontSize = 11.sp)
                }
            }
            Spacer(Modifier.weight(1f))
            Text("لوحة متابعة الأسرة", color = Color.White.copy(alpha = .88f), fontSize = 12.sp)
        }
    }
}

@Composable
private fun ProtectionSummary() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        shadowElevation = 5.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFD9E8F5))
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 17.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(62.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xFFFFF6E8)), contentAlignment = Alignment.Center) {
                Text("…", color = Gold, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(14.dp))
            Box(Modifier.width(2.dp).height(58.dp).background(Color(0xFFE8D5B2)))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Surface(color = Color(0xFFF1F4F8), shape = RoundedCornerShape(30.dp)) {
                    Text("● بانتظار البيانات", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp))
                }
                Spacer(Modifier.height(6.dp))
                Text("حالة الحماية", color = Ink, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text("تظهر الحالة بعد وصول تحديثات الأجهزة", color = Muted, fontSize = 11.sp, textAlign = TextAlign.End)
            }
        }
    }
}

@Composable
private fun SectionHeading(title: String, symbol: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(symbol, fontSize = 23.sp)
        Spacer(Modifier.width(8.dp))
        Text(title, color = Ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f).height(2.dp).background(Color(0xFFB9D0EB)))
    }
}

@Composable
private fun ChildCard(onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(24.dp), color = Color.White, shadowElevation = 4.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFDCE7F5))
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(88.dp).clip(CircleShape).background(Color(0xFFDCEBFA)), contentAlignment = Alignment.Center) {
                    Text("👦🏻", fontSize = 51.sp)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("اسم الطفل", color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("لا توجد بيانات مرتبطة", color = Muted, fontSize = 12.sp)
                }
                Surface(color = Color(0xFFF1F4F8), shape = RoundedCornerShape(30.dp)) {
                    Text("غير متاح", color = Muted, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = Line)
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                ChildMetric("◷", "آخر تحديث", "غير متاح", Modifier.weight(1f))
                VerticalDivider(Modifier.height(44.dp), color = Color(0xFFB9CCE4))
                ChildMetric("⌖", "الموقع", "بانتظار البيانات", Modifier.weight(1f))
                VerticalDivider(Modifier.height(44.dp), color = Color(0xFFB9CCE4))
                ChildMetric("▣", "البطارية", "غير متاح", Modifier.weight(1f))
            }
            Surface(color = DeepBlue, shape = RoundedCornerShape(30.dp), modifier = Modifier.fillMaxWidth()) {
                Text("عرض التفاصيل   ›", color = Color.White, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 13.dp))
            }
        }
    }
}

@Composable
private fun ChildMetric(icon: String, title: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(icon, color = Blue, fontSize = 20.sp)
        Text(title, color = Muted, fontSize = 10.sp)
        Text(value, color = Ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
private fun AlertsSection(onViewAll: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp), color = Color.White, shadowElevation = 3.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFE0E9F5))
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("آخر التنبيهات", color = Ink, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("عرض الكل  ←", color = Blue, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable(onClick = onViewAll))
            }
            Spacer(Modifier.height(10.dp))
            AlertRow("i", "لا توجد بيانات تنبيهات بعد", "سيظهر هنا آخر تنبيه بعد ربط مصدر البيانات", Color(0xFFEAF3FF), Blue)
            Spacer(Modifier.height(8.dp))
            AlertRow("•", "حالة البيانات", "لم يتم ربط مصدر البيانات بعد", Color(0xFFF2F5FA), Muted)
        }
    }
}

@Composable
private fun AlertRow(icon: String, title: String, subtitle: String, bg: Color, accent: Color) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(bg).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(accent.copy(alpha = .13f)), contentAlignment = Alignment.Center) {
            Text(icon, color = accent, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            Text(title, color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Muted, fontSize = 10.sp)
        }
        Text("‹", color = accent, fontSize = 23.sp)
    }
}

@Composable
private fun BottomNavigation(selected: String, onSelect: (String) -> Unit) {
    val items = listOf("الرئيسية" to "⌂", "الأبناء" to "♧", "الخريطة" to "⌖", "التنبيهات" to "♢", "الإعدادات" to "⚙")
    Surface(color = Color.White, shadowElevation = 10.dp, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 5.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            items.forEach { (label, glyph) ->
                val active = selected == label
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                        .background(if (active) Color(0xFFE7F1FF) else Color.Transparent)
                        .clickable { onSelect(label) }.padding(vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(glyph, color = if (active) Blue else Muted, fontSize = 24.sp)
                    Text(label, color = if (active) Blue else Ink, fontSize = 10.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun ChildrenScreen() {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("الأبناء", color = Ink, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = Color.White,
            shape = RoundedCornerShape(22.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Line),
            shadowElevation = 2.dp
        ) {
            Column(
                Modifier.fillMaxWidth().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Text("♧", color = Blue, fontSize = 38.sp)
                Text("لا توجد ملفات مرتبطة حتى الآن", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(
                    "ستظهر هنا ملفات الأبناء بعد إنشاء ملف وربط جهاز بموافقة واضحة.",
                    color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center
                )
                Text(
                    "لا توجد بيانات فعلية لعرضها حاليًا.",
                    color = Muted, fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun MapScreen() {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("الخريطة", color = Ink, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        Surface(
            modifier = Modifier.fillMaxWidth().height(280.dp),
            color = Color.White,
            shape = RoundedCornerShape(22.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Line)
        ) {
            Column(
                Modifier.fillMaxSize().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text("⌖", color = Blue, fontSize = 48.sp)
                Spacer(Modifier.height(8.dp))
                Text("الموقع غير متاح", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(
                    "ستظهر المواقع هنا بعد الربط وتفعيل مشاركة الموقع بموافقة واضحة.",
                    color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun AlertsScreen() {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("التنبيهات", color = Ink, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = Color.White,
            shape = RoundedCornerShape(22.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Line)
        ) {
            Column(
                Modifier.fillMaxWidth().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("♢", color = Blue, fontSize = 38.sp)
                Text("لا توجد تنبيهات مسجلة", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(
                    "سيظهر سجل التنبيهات بعد تفعيل مصادر البيانات. لن نعرض تنبيهات تجريبية كأنها حقيقية.",
                    color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun LegalScreen() {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("الإعدادات والمعلومات", color = Ink, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        Text("الشفافية والخصوصية جزء أساسي من أمان.", color = Muted, fontSize = 13.sp)
        LegalCard("سياسة الخصوصية", "ما الذي يجمعه التطبيق وكيف تُستخدم البيانات؟", listOf(
            "النسخة الحالية واجهة أولية ولا ترسل بيانات شخصية إلى خادم.",
            "لا يوجد حاليًا ربط أجهزة أو حسابات أو تتبع موقع فعلي داخل هذه النسخة.",
            "أي ميزة مستقبلية للموقع أو التنبيهات أو الصور تتطلب إفصاحًا واضحًا ومراجعة الأذونات والموافقة قبل تفعيلها.",
            "لن تُستخدم البيانات للإعلانات السلوكية أو بيعها."
        ))
        LegalCard("شروط الاستخدام", "استخدام مسؤول وحدود الخدمة", listOf(
            "التطبيق أداة مساعدة وليس بديلًا عن التواصل المباشر أو خدمات الطوارئ.",
            "قد تتأخر البيانات أو تنقطع بعد إضافة الاتصال؛ لا تعتبر الحالة المعروضة ضمانًا للسلامة.",
            "يُمنع الاستخدام للتجسس الخفي أو الوصول غير المصرح به.",
            "يجب احترام خصوصية الطفل وحقوقه ومراعاة عمره قبل تفعيل أي ميزة."
        ))
        LegalCard("حقوق النشر", "© 2026 Amaan — جميع الحقوق محفوظة", listOf(
            "الشفرة والتصميمات الأصلية وهوية أمان محفوظة لأصحاب الحقوق في المشروع.",
            "مكونات Android وAndroidX وJetpack Compose تظل خاضعة لتراخيص أصحابها.",
            "لا يجوز نسخ مواد المشروع أو إعادة توزيعها دون إذن، مع مراعاة تراخيص الأطراف الثالثة."
        ))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = Color.White,
            shape = RoundedCornerShape(18.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, Line)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("التواصل", color = Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("elsayed.app.support@gmail.com", color = Blue, fontSize = 13.sp)
                Text("إصدار المستندات: 22 ديسمبر 2026", color = Muted, fontSize = 11.sp)
                Text("هذه معلومات أولية للنسخة التجريبية، وتُحدّث قبل تفعيل أي معالجة فعلية للبيانات.", color = Muted, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun LegalCard(title: String, subtitle: String, points: List<String>) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.White,
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 2.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, Line)
    ) {
        Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(title, color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Muted, fontSize = 12.sp)
            points.forEach { point ->
                Row(verticalAlignment = Alignment.Top) {
                    Text("•", color = Gold, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))
                    Text(point, color = Ink, fontSize = 12.sp, lineHeight = 19.sp)
                }
            }
        }
    }
}

@Composable
private fun ChildDetails(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Page).statusBarsPadding().padding(18.dp)) {
        Text("‹  الرئيسية", color = Blue, modifier = Modifier.clickable(onClick = onBack), fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(22.dp))
        Text("تفاصيل الطفل", color = Ink, fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text("لم يتم ربط بيانات الطفل بهذه الشاشة بعد.", color = Muted, fontSize = 14.sp)
        Text("لن نعرض موقعًا أو بطارية أو حالة اتصال غير متاحة.", color = Muted, fontSize = 13.sp)
    }
}
