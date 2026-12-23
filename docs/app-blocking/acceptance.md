# مطابقة بنود المواصفات — بند بند

| # | البند | الحالة | التنفيذ | الدليل |
|---|---|---|---|---|
| ١ | سجل تدقيق لكل حجب/إلغاء: مين، الطفل، التطبيق، وقت الإصدار، المدة، وقت التنفيذ، النتيجة، سبب الفشل — على السيرفر | ✅ | `audit_log` + `events` + جدول `command_states` (`issued_by`, `label`, `created_at`, `applied_at`, `until`, `state`, `reason`) | ٥ اختبارات: `block_queued`, `block_active`, وجود الـlabel، `applied_at` قبل/بعد التأكيد |
| ٢ | قائمة حماية لا تُحجب، مفروضة على السيرفر **و** الجهاز | ✅ | السيرفر: `PROTECTED_PACKAGES` + `PROTECTED_PREFIXES` → 422 `protected_package`. الجهاز: `ProtectedApps` + الـdialer والـlauncher الفعليين | ٥ اختبارات سيرفر (dialer, emergency, systemui, settings, com.amaan.app) |
| ٣ | الحجب الساري يرجع لوحده بعد الريستارت | ✅ | `BootReceiver` بيشغّل `BlockService` لو `AppBlockStore` فيه حجب، و`GuardService` بيعمل نفس الحاجة عند كل تشغيل | كود + مراجعة (محتاج جهاز) |
| ٤ | التطبيق المستهدف اتشال: القيد يتقفل والحالة تتغير بسبب واضح | ✅ | السيرفر: عند رفع قائمة تطبيقات جديدة، أي حجب لتطبيق مش موجود → `failed` / `app_uninstalled`. الجهاز: المونيتور بيكتشف كل ثانية | اختبار: «uninstalling the app closes its block with a reason» |
| ٥ | الإلغاء بيغلب أي حجب معلّق، والحجب اللي وقته خلص مايتنفذش | ✅ | السيرفر: `unblock` بيحوّل أي `block` في `pending/received` لـ`cancelled` وبيعمل له ack. الجهاز: `until_passed` قبل أي تنفيذ | اختباران: «the undelivered block is cancelled by the unblock»، «the phone is handed the unblock, never the cancelled block» |
| ٦ | الجهاز مش متاح: الحالة «في الانتظار»، وممنوع «تم التفعيل» قبل تأكيد الجهاز | ✅ | `command_states.state` بيبدأ `pending`، والسيرفر مالوش أي مسار بيحط `active` | اختباران: «block starts pending»، «nothing is shown active before the phone confirms» |
| ٧ | مكوّن الحجب وقع (صلاحية اتقفلت أو خدمة اتقتلت): «فشل التنفيذ» بسبب مفهوم + تنبيه للوالد | ✅ | `BlockMonitor` بيفحص كل ثانية الصلاحيتين؛ لو اتقفلوا → كل حجب نشط بيتشال ويتقرر `failed` بـ`no_usage_access`/`no_overlay_permission` + `sendAlert` | كود + مراجعة (محتاج جهاز) |
| ٨ | اختبارات القبول | ✅ سيرفر / ⏳ جهاز | ٤٧ اختبار جديد في `test/run.mjs` (الإجمالي ٢٢٦، كلهم ناجحين) | `test-results.txt` |

## خريطة اختبارات القبول (بند بند)

| الاختبار المطلوب | عندنا |
|---|---|
| اختيار تطبيق صح | `POST /v1/apps` + `GET /v1/apps` + رفض `bad_package` |
| إرسال الأمر | `POST /v1/command` block |
| استلامه | `GET /v1/command/next` + `state: received` |
| تفعيله | ack `state: active` + `applied_at` |
| إن التطبيق مفتحش | على الجهاز (overlay) — مش قابل للاختبار من غير فون |
| إلغاء يدوي | `unblock` + `cancelled` |
| انتهاء تلقائي | `state: expired` + الانتهاء المشتق في `GET` |
| انقطاع إنترنت | `BlockReporter` بيحفظ التقارير ويبعتها لاحقًا (زي `StopReporter`) — محتاج جهاز |
| ريستارت | `BootReceiver` — محتاج جهاز |
| عدم تعطيل الطوارئ والنظام | رفض `protected_package` على السيرفر والجهاز |
| عدم تنفيذ أوامر قديمة متعارضة | `unblock` بيلغي الحجب المعلّق + رفض `until_in_past` + رفض `bad_transition` |
| سجل التدقيق | `audit_log` + `command_states` |

## بنود مش منطبقة (بصراحة)

1. **`setPackagesSuspended`** في المواصفات: التنفيذ عندنا overlay، فبنفسّر «التعليق» على إنه منع
   الاستخدام بالعرض. الفرق العملي: النظام ما بيمنعش فتح التطبيق نفسه، إحنا بنغطي الشاشة. لو المطلوب
   تعليق حقيقي، ده مسار Device Owner اللي وقفناه قبل كده.
2. **«التطبيق مفتحش»** كاختبار آلي: مش ممكن من غير جهاز حقيقي.
3. **الحجب بيتحكم فيه الوالد من واجهة الوالد**: مش في نطاقي — بس العقد جاهز لوكيل الوالد.

## اللي متأكدش منه

**الكود مااتبناش هنا.** بيئة الشغل مفيهاش Gradle/SDK كاملين (تجميع AGP اشتغل، تحميل منصة
أندرويد ٣٦ علّق). اللي اتأكدت منه: السيرفر بالكامل (٢٢٦ اختبار)، والكود مكتوب على نفس أنماط
التطبيق الموجود. **الـCI عندك (GitHub Actions) هو أول كومبايل حقيقي** — لو طلع خطأ، ابعتلي اللوج
وأصلحه في دقايق.
