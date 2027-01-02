# أمان — قائمة التعديلات المطلوبة في الكود الحقيقي

ربط الصفحات + شاشة المساعدة والدعم + فحص التحديثات.
مسارات الملفات نسبةً لجذر المستودع (اللي فيه `child-app/` و`parent-app/`).

آخر تحديث للورقة: ٢ يناير ٢٠٢٧ — مبنية على الشجرة الحقيقية اللي بنت الإصدارين (الابن 0.4.0/vc14، الوالد 1.3.1/vc13) وعلى الردود الحية لموقع السياسات.

---

## ٠. تنبيه لازم يتحل قبل أي نشر (اقرأه الأول)

الملفان المنشوران على صفحة الإصدارات مش هما الملفين اللي بنيتهم، ومش موقّعين بنفس المفتاح:

| | اللي بنيته أنا (٢٨ ديسمبر) | المنشور على GitHub Releases (اللي `latest.json` بيشاور عليه) |
|---|---|---|
| الابن | 13,397,146 بايت · sha256 `244458fb…e6f8e2` | 13,420,361 بايت · sha256 `eaad9b3c…d397f27` |
| الوالد | 29,165,653 بايت · sha256 `e5c9e6dc…b11af26` | 29,192,328 بايت · sha256 `fe7de4b8…bf8db3` |
| شهادة الابن | `47:7B:FE:90:…:71:D9:9E` (CN=Amaan Child) | `a1:63:d4:0c:…:aa:a5:39` (CN=Amaan) |
| شهادة الوالد | `44:11:F7:DA:…:0E:C6:E0` (CN=Amaan Parent) | `a1:63:d4:0c:…:aa:a5:39` (CN=Amaan) |

النتيجة العملية: أي جهاز عليه نسخة من اللي بنيته **مش هيقدر يثبّت** النسخة المنشورة فوقها (اختلاف التوقيع = `INSTALL_FAILED_UPDATE_INCOMPATIBLE`)، والعكس صحيح. لازم قرار: يا ننشر نسخة موقّعة بمفاتيح `amaan-child.jks`/`amaan-parent.jks` (اللي في `SIGNING.md`)، يا نعتمد المفتاح الموحّد `CN=Amaan` ونكتبه في `SIGNING.md` ونقول للمستخدمين يشيلوا النسخة القديمة. **مفيش نشر قبل ما القرار ده يتحدد.**

---

## ١. ثوابت الروابط (ملف جديد في كل تطبيق)

### `child-app/app/src/main/java/com/amaan/app/SupportLinks.kt` (جديد)

```kotlin
package com.amaan.app

/**
 * كل صفحة عامة بيفتحها التطبيق. مكان واحد، عشان أي رابط يتغيّر يتغيّر مرة واحدة.
 * الصفحات دي منشورة على نفس موقع السياسات اللي بيخدم باقي تطبيقات المطوّر.
 */
object SupportLinks {
    const val POLICIES_BASE = "https://elsayed-app-support.github.io/policies"
    const val PRIVACY = "$POLICIES_BASE/amaan.html"
    const val CHILD_SAFETY = "$POLICIES_BASE/amaan-child-safety.html"
    const val TERMS = "$POLICIES_BASE/policy.html"
    const val LATEST_JSON = "$POLICIES_BASE/latest.json"
    const val SUPPORT_EMAIL = "elsayed.app.support@gmail.com"
    /** المفتاح بتاع التطبيق ده جوه latest.json. */
    const val UPDATE_KEY = "amaan-child"
}
```

### `parent-app/app/src/main/java/com/amaan/parent/data/SupportLinks.kt` (جديد)

نفس الملف بالحرف، مع تغييرين: `package com.amaan.parent.data` و`UPDATE_KEY = "amaan-parent"`.

### دالة فتح الرابط (تحط في نفس الملف اللي بيستخدمها)

```kotlin
private fun openUrl(ctx: android.content.Context, url: String) {
    runCatching {
        ctx.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
```

---

## ٢. فحص التحديثات (ملف جديد في كل تطبيق)

### `parent-app/app/src/main/java/com/amaan/parent/data/UpdateCheck.kt` (جديد)

```kotlin
package com.amaan.parent.data

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** نتيجة سؤال موقع السياسات: فيه إصدار أحدث ولا لأ. */
sealed class UpdateResult {
    data class Newer(
        val version: String,
        val versionCode: Int,
        val pageUrl: String,
        val sha256: String?
    ) : UpdateResult()
    data class Current(val version: String) : UpdateResult()
    data class Failed(val reason: String) : UpdateResult()
}

object UpdateCheck {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    /** بتحجب — تنادى من coroutine. مبتـthrowش أبدًا. */
    fun check(ctx: Context): UpdateResult {
        val installed = runCatching {
            @Suppress("DEPRECATION")
            val i = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            i.versionCode to (i.versionName ?: "")
        }.getOrNull() ?: return UpdateResult.Failed("مش قادر أقرا إصدار التطبيق")

        return try {
            val req = Request.Builder()
                .url("${SupportLinks.LATEST_JSON}?t=${System.currentTimeMillis()}")
                .header("Cache-Control", "no-cache")
                .build()
            client.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful || body.isBlank()) {
                    return UpdateResult.Failed("الخادم رد ${res.code}")
                }
                val app = JSONObject(body)
                    .getJSONObject("apps")
                    .optJSONObject(SupportLinks.UPDATE_KEY)
                    ?: return UpdateResult.Failed("التطبيق مش متسجل في ملف الإصدارات")
                val code = app.optInt("versionCode", 0)
                val name = app.optString("version", "")
                if (code > installed.first) {
                    UpdateResult.Newer(
                        version = name,
                        versionCode = code,
                        pageUrl = app.optString("url").ifBlank { app.optString("apk") },
                        sha256 = app.optString("sha256").ifBlank { null }
                    )
                } else {
                    UpdateResult.Current(installed.second.ifBlank { installed.first.toString() })
                }
            }
        } catch (e: Exception) {
            UpdateResult.Failed(e.message ?: "مفيش اتصال")
        }
    }
}
```

نسخة الابن: نفس الملف بـ`package com.amaan.app` و`SupportLinks.UPDATE_KEY = "amaan-child"` (الملف بيقرا المفتاح من `SupportLinks` فمفيش تغيير تاني).

**ليه مفيش `BuildConfig.VERSION_CODE`:** تطبيق الوالد `buildFeatures` فيه `compose = true` بس من غير `buildConfig = true`، فأي استخدام لـ`BuildConfig` هناك محتاج تعديل في `build.gradle.kts`. القراءة من `PackageManager` بتشتغل في الاثنين من غير أي تعديل جرادل.

**شكل `latest.json` الحقيقي** (مقروء من الموقع النهاردة، تاريخ الملف 2027-01-01):

```json
{ "updated": "2027-01-01",
  "apps": { "amaan-parent": { "version": "1.3.1", "versionCode": 13, "url": "…/releases/tag/…",
                              "apk": "…/releases/download/…/amaan-parent-1.3.1-vc13.apk", "sha256": "fe7de4b8…" },
            "amaan-child":  { "version": "0.4.0", "versionCode": 14, "url": "…", "apk": "…", "sha256": "eaad9b3c…" } } }
```

المفتاحان `amaan-parent` و`amaan-child` **موجودين فعلًا** في الملف المنشور — يعني شاشة فحص التحديثات هتشتغل من أول مرة من غير أي تعديل في `latest.json`. (أرقام الـsha256 بس هي اللي محتاجة تتطابق مع النسخة اللي هتتنشر فعلًا — شوف القسم ٠.)

**قاعدة أمان:** الشاشة بتعرض «فيه إصدار أحدث» + زرار يفتح صفحة الإصدار في المتصفح. مفيش تنزيل صامت ولا تثبيت تلقائي ولا `REQUEST_INSTALL_PACKAGES`.

---

## ٣. تطبيق الوالد — شاشة المساعدة والدعم

### `parent-app/app/src/main/java/com/amaan/parent/ui/HelpScreen.kt` (جديد)

```kotlin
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
 * المساعدة والدعم: نفس بنود باقي تطبيقات المطوّر، بنفس البريد.
 * كل بند بيفتح صفحة منشورة أو بيفتح البريد — مفيش نص مكتوب جوه التطبيق بيتغيّر لوحده.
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
                OutlinedButton(onClick = { mail("استفسار عن أمان (الوالد)") }, modifier = Modifier.fillMaxWidth()) {
                    Text("اتصل بنا")
                }
                OutlinedButton(onClick = { mail("مركز خدمة العملاء — أمان (الوالد)") }, modifier = Modifier.fillMaxWidth()) {
                    Text("مركز خدمة العملاء")
                }
            }

            SectionCard(title = "السياسات والحقوق") {
                OutlinedButton(onClick = { open(SupportLinks.PRIVACY) }, modifier = Modifier.fillMaxWidth()) {
                    Text("سياسة الخصوصية")
                }
                OutlinedButton(onClick = { open(SupportLinks.TERMS) }, modifier = Modifier.fillMaxWidth()) {
                    Text("الشروط والأحكام")
                }
                OutlinedButton(onClick = { open(SupportLinks.CHILD_SAFETY) }, modifier = Modifier.fillMaxWidth()) {
                    Text("حماية الطفل")
                }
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
```

### `parent-app/app/src/main/java/com/amaan/parent/ui/SettingsScreen.kt` (تعديل)

1. في توقيع `SettingsScreen` (بعد `onLockToggle: (Boolean) -> Unit`، سطر ٦٠) ضيف:
   ```kotlin
       onOpenHelp: () -> Unit
   ```
2. جوه الـ`Column`، بعد `SectionCard(title = "حذف البيانات")` وقبل نص «أمان — تطبيق الأب…» (حوالي سطر ٢٨٧)، ضيف:
   ```kotlin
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
   ```

### `parent-app/app/src/main/java/com/amaan/parent/ui/MainActivity.kt` (تعديل)

1. جوه `when`، بعد بلوك `route == "settings" -> SettingsScreen(...)` (حوالي سطر ٣٢٧)، ضيف:
   ```kotlin
                   route == "help" -> HelpScreen(onBack = { route = "settings" })
   ```
2. في نداء `SettingsScreen(...)` نفسه، ضيف بارامتر:
   ```kotlin
                       onOpenHelp = { route = "help" },
   ```
   (وبارامتر `lockEnabled`/`onLockToggle` اللي بعده يفضلوا زي ما هما — الترتيب مش مهم لو بالأسماء.)

---

## ٤. تطبيق الابن — ربط السياسة والمساعدة

### `child-app/app/src/main/java/com/amaan/app/MainActivity.kt` (تعديل واحد، ٣ مواضع)

**أ) في `ConsentScreen` (حوالي سطر ١٢١):** بعد `Card { Text("اللي التطبيق بيعمله") … }` وقبل `Card { Row { Checkbox … } }`، ضيف:

```kotlin
        Card {
            Text("السياسة الكاملة", color = Teal, fontSize = 15.sp)
            Spacer(Modifier.height(6.dp))
            Text(
                "قبل ما توافق، تقدر تقرا النص الكامل للسياسة وصفحة حماية الطفل. الموافقة دي على النص اللي فوق، والصفحات دي بتشرحه بالتفصيل.",
                color = Color.White, fontSize = 12.sp
            )
            val ctx = androidx.compose.ui.platform.LocalContext.current
            TextButton(onClick = { openUrl(ctx, SupportLinks.PRIVACY) }) {
                Text("سياسة الخصوصية", color = Teal, fontSize = 13.sp)
            }
            TextButton(onClick = { openUrl(ctx, SupportLinks.CHILD_SAFETY) }) {
                Text("حماية الطفل", color = Teal, fontSize = 13.sp)
            }
        }
```

**ب) في `ChildScreen`، بعد `Card { Text("الموافقة") … }` (حوالي سطر ٥٤٨) وقبل `CommandLogCard(act, onOpenLog)`، ضيف:**

```kotlin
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
                openUrl(act, "mailto:${SupportLinks.SUPPORT_EMAIL}?subject=" +
                    android.net.Uri.encode("أمان — سؤال عن جهازي"))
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
                            is UpdateResult.Newer -> "فيه إصدار أحدث: ${r.version} (${r.versionCode}). اطلبي من ولي أمرك يحدّث التطبيق."
                            is UpdateResult.Failed -> "مش قادر أتأكد من التحديث دلوقتي (${r.reason})."
                        }
                        checking = false
                    }
                }
            ) { Text(if (checking) "بيبحث…" else "البحث عن تحديثات", color = Teal, fontSize = 13.sp) }
            updateText?.let { Text(it, color = Color.White, fontSize = 12.sp) }
        }
```

**ج) في آخر الملف (بعد آخر composable، قبل نهاية الملف):** ضيف الدالة المساعدة:

```kotlin
/** بيفتح صفحة منشورة في المتصفح. أي فشل بيتساب من غير ما يوقّع التطبيق. */
private fun openUrl(ctx: android.content.Context, url: String) {
    runCatching {
        ctx.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
```

> ملاحظة تنفيذية: `updateText` بيتكتب من thread تاني — لو الـpush agent مش مرتاح لده، يلفّه في `runOnUiThread` أو يستخدم `rememberCoroutineScope().launch { withContext(Dispatchers.IO) { UpdateCheck.check(act) } }`. نفس السلوك.

---

## ٥. جدول الملفات (خلاصة)

| # | المسار | نوع | الغرض |
|---|---|---|---|
| ١ | `child-app/app/src/main/java/com/amaan/app/SupportLinks.kt` | جديد | ثوابت الروابط |
| ٢ | `child-app/app/src/main/java/com/amaan/app/UpdateCheck.kt` | جديد | فحص التحديثات |
| ٣ | `child-app/app/src/main/java/com/amaan/app/MainActivity.kt` | تعديل (٣ مواضع) | روابط في شاشة الموافقة + كارت المساعدة + `openUrl` |
| ٤ | `parent-app/app/src/main/java/com/amaan/parent/data/SupportLinks.kt` | جديد | ثوابت الروابط |
| ٥ | `parent-app/app/src/main/java/com/amaan/parent/data/UpdateCheck.kt` | جديد | فحص التحديثات |
| ٦ | `parent-app/app/src/main/java/com/amaan/parent/ui/HelpScreen.kt` | جديد | شاشة المساعدة والدعم |
| ٧ | `parent-app/app/src/main/java/com/amaan/parent/ui/SettingsScreen.kt` | تعديل (٢ مواضع) | بارامتر `onOpenHelp` + كارت |
| ٨ | `parent-app/app/src/main/java/com/amaan/parent/ui/MainActivity.kt` | تعديل (٢ مواضع) | مسار `help` + تمرير البارامتر |

مفيش تعديل مطلوب في `build.gradle.kts` (الاثنان عندهم OkHttp وorg.json على أندرويد)، ومفيش تعديل في `AndroidManifest.xml` (مفيش صلاحية جديدة: `ACTION_VIEW` مش محتاج)، ومفيش تعديل في `latest.json` (المفتاحان موجودان).

---

## ٦. النصوص المستخدمة (للمراجعة قبل التطبيق)

| الموضع | النص |
|---|---|
| عنوان شاشة الوالد | المساعدة والدعم |
| كارت الإعدادات | اتصل بنا، مركز خدمة العملاء، حماية الطفل، الشروط والأحكام، سياسة الخصوصية، والبحث عن تحديثات. |
| بريد الدعم | elsayed.app.support@gmail.com |
| عنوان بريد الوالد | استفسار عن أمان (الوالد) / مركز خدمة العملاء — أمان (الوالد) |
| عنوان بريد الابن | أمان — سؤال عن جهازي |
| آخر إصدار | أنت على آخر إصدار (1.3.1). |
| فيه أحدث | فيه إصدار أحدث: X (N). + «افتح صفحة التنزيل» |
| فشل الشبكة | مش قادر أتأكد من التحديث دلوقتي (السبب). جرّب تاني بعد شوية. |
| للابن عند وجود تحديث | فيه إصدار أحدث: X (N). اطلبي من ولي أمرك يحدّث التطبيق. |
| في شاشة الموافقة | السياسة الكاملة + «قبل ما توافق، تقدر تقرا النص الكامل للسياسة وصفحة حماية الطفل…» |

---

## ٧. إزاي نتحقق إن التعديلات شغالة

1. **البناء:** `cd parent-app && ./gradlew assembleDebug` و`cd child-app && ./gradlew assembleDebug` — لازم يعدّوا من غير تحذيرات `unresolved reference`.
2. **الروابط (يدوي على الجهاز):** كل بند في شاشة المساعدة بيفتح المتصفح على الصفحة الصح. أقصر فحص آلي: `adb shell am start -a android.intent.action.VIEW -d https://elsayed-app-support.github.io/policies/amaan.html` بيفتح، لكن الأهم إن الـIntent اللي التطبيق بيبعته صح — يتأكد من اللوج (`adb logcat | grep -i activitymanager`).
3. **فحص التحديثات (٣ حالات):**
   - النسخة المثبتة = آخر نسخة في `latest.json` → «أنت على آخر إصدار».
   - نقلّي `versionCode` في نسخة تجريبية من الملف (أو نثبّت بناء أقدم) → «فيه إصدار أحدث» + صفحة التنزيل.
   - الطيران (airplane mode) → رسالة الفشل، من غير أي crash.
4. **الصفحات نفسها:** `amaan.html` و`amaan-child-safety.html` لسه **مش منشورتين** — لحد ما يترفعوا، الروابط هتفتح 404. لازم يترفعوا في نفس دفعة النشر.

---

## ٨. اللي لسه محتاج قرار من المستخدم

1. **مفتاح التوقيع** (القسم ٠): نعتمد مفاتيح `amaan-child.jks`/`amaan-parent.jks` ولا المفتاح الموحّد `CN=Amaan` اللي النسخ المنشورة موقّعة بيه؟ القرار ده بيحدد إذا كان المستخدمين محتاجين يشيلوا التطبيق ويعيدوا التثبيت.
2. **صفحة «حماية الطفل» العامة** الموجودة على الموقع (`child-safety.html`) بتتكلم عن كل التطبيقات؛ صفحة أمان الجديدة (`amaan-child-safety.html`) هي الخاصة بالتطبيق. مطلوب تأكيد إننا ننشر الاتنين وبنربط الخاصة من التطبيق.
