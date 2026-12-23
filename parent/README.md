# تطبيق ولي الأمر — `com.amaan.parent`

سورس تطبيق ولي الأمر (1.1.5) بعد إصلاحات التدقيق، محفوظ هنا كأرشيف مضغوط
`amaan-parent-1.1.5-src.zip` (٥٧ ملف، فيه `gradlew` والـwrapper).

**ليه مضغوط:** رفعه كشجرة ملفات بيحتاج رفع كل مجلد لوحده من واجهة GitHub. الأرشيف بيضمن إن
السورس كامل ومحفوظ من غير أي ملف ناقص. فك الضغط بيطلّع نفس هيكل المشروع بالحرف:

```bash
unzip amaan-parent-1.1.5-src.zip -d parent-src
cd parent-src
./gradlew :app:assembleRelease
```

**sha256:** `03d4590a7632c30ab03a5dfdae8eb3e2ff9f4932aa01ebd33525a4ac81a269ef`

**النسخة:** `versionName 1.1.5` / `versionCode 6` (كان 1.1.4 / 5).

**اللي اتغير في 1.1.5:**

- `sync/ParentSyncService.kt` + `AndroidManifest.xml`: نوع الخدمة بقى `specialUse` بدل `dataSync`.
  السبب: `dataSync` ممنوع يبدأ من `BOOT_COMPLETED` على أندرويد ١٥، وله سقف ٦ ساعات في ٢٤ ساعة.
  و`onTimeout` اتضاف (API 34 و35) بيوقف الخدمة بهدوء ويعيد تسليح المراقب.
- `sync/BootReceiver.kt` + `sync/ParentWatchdog.kt` (ملف جديد): البوت بيبدأ الخدمة مباشرة **وكمان**
  بيسلّح منبّه دوري كشبكة أمان. نفس نمط تطبيق الطفل.
- `net/AmaanApi.kt`: زرار فحص الخادم بقى بينده `/health` (المسار الصح؛ `/v1/health` مش موجود)،
  و`photoBytes()` بترجّع الكود مع البايتات عشان ٤٠١/٤٠٣ ما يبقوش صمت.
- `data/ParentRepository.kt`: عدّاد كود الربط بيقرا `expires_in` (مع بقاء دعم `expires_at`)،
  و`deleteAccount()` جديد بيمسح البيت من السيرفر، والصور المحفوظة بتتمسح عند إلغاء الربط/إعادة
  الضبط/محو التسجيل.
- `data/PhotoStore.kt`: `clear()` بتمسح صور الابنة من الجهاز.
- `ui/SettingsScreen.kt` + `ui/MainActivity.kt`: زرار «حذف بيانات الأسرة من الخادم والجهاز» بتأكيد
  واضح، والنجاح بيظهر بس بعد ما السيرفر يأكد.
- `AndroidManifest.xml`: `ACCESS_NETWORK_STATE` اتشالت (مش مستخدمة)، و`USE_EXACT_ALARM` +
  `SCHEDULE_EXACT_ALARM` اتضافوا لمنبّه المراقب.

**يعتمد على:** نشر `worker.js` الجديد اللي بيرجّع `payload` مفروش في `/v1/events` — من غيره
البطارية والموقع مش هيظهروا في التطبيق (وده اللي كان بيحصل في 1.1.4).
