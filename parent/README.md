# تطبيق ولي الأمر — `com.amaan.parent`

سورس تطبيق ولي الأمر (1.1.6)، محفوظ هنا كأرشيف مضغوط `amaan-parent-1.1.6-src.zip` (٥٨ ملف).

```bash
unzip amaan-parent-1.1.6-src.zip -d parent-src
cd parent-src
./gradlew :app:assembleRelease
```

**sha256:** `2b779519e0622ab60a23a2b532b2ab2c2ddc9273a88e476a34ab99326f53f7e6`

**النسخة:** `versionName 1.1.6` / `versionCode 7` (كان 1.1.5 / 6).

**اللي اتغير في 1.1.6:**

- `net/AmaanApi.kt`: جسم `/v1/register` بقى يبعت `pubkey` كـ**كائن JSON** (`JSONObject(DeviceKeys.publicJwk())`)
  بدل نص. السيرفر كان بيرد `bad_pubkey` على النص، فالتسجيل كان بيفشل من أول خطوة على الجهاز الحقيقي.
  البناء اتفصل في `AmaanApi.registerBody(name, pubkeyJwk)` عشان الاختبار يثبت الشكل.
- `app/src/test/java/com/amaan/parent/net/RegisterBodyTest.kt`: اختبار جديد بيتأكد إن `pubkey` كائن
  فيه `x` و`y` (مش نص)، وإن `role`/`name` لسه موجودين.

**اللي اتغير في 1.1.5 (نفس الأرشيف، للسجل):** نوع خدمة المزامنة `specialUse` بدل `dataSync`،
`ParentWatchdog` + `onTimeout` + بدء من البوت، `/health` بدل `/v1/health`، عدّاد الربط بيقرا
`expires_in`، زرار «حذف بيانات الأسرة»، ومسح الصور المحلية عند إلغاء الربط/إعادة الضبط/الحذف.

**يعتمد على:** `worker.js` اللي بيرجّع `payload` مفروش في `/v1/events`، واللي بيقبل `pubkey` ككائن.
