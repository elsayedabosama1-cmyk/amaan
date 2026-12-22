# تطبيق ولي الأمر — `com.amaan.parent`

سورس تطبيق ولي الأمر (1.1.4) بعد توصيل شبكته بالـAPI الجديد، محفوظ هنا كأرشيف مضغوط
`amaan-parent-1.1.4-newapi.zip` (٥٦ ملف، فيه `gradlew` والـwrapper).

**ليه مضغوط:** رفعه كشجرة ملفات بيحتاج رفع كل مجلد لوحده من واجهة GitHub. الأرشيف بيضمن إن
السورس كامل ومحفوظ من غير أي ملف ناقص. فك الضغط بيطلّع نفس هيكل المشروع بالحرف:

```bash
unzip amaan-parent-1.1.4-newapi.zip -d parent-src
cd parent-src
./gradlew :app:assembleRelease
```

**sha256:** `6134af0a188880a06401e28f0053ba9f347a020a35a944dfd91f4627cde857f9`

**اللي اتغير عن 1.1.4 الأصلي — تلات ملفات:**

- `net/AmaanApi.kt`: `/v1/pair/code` بدل `/v1/pair/start`، و`device_id` مع كل أمر،
  و`/v1/device/revoke` بدل `/v1/revoke`، ودعم `DELETE`، وإضافة `children()` و`storage()` و
  `deleteDevice()` و`deleteAccount()` و`photoBytes(id)`.
- `data/ParentRepository.kt`: إلغاء سوكت الوالد (مش موجود في الباك-إند الجديد)، والاعتماد على
  polling كل ١٥ ثانية، وسحب الصور من `/v1/photo?id=`، وقراءة `children[]` من `/v1/household`،
  والتعامل مع ٤٠١ بعد حذف الحساب كـ«الجلسة اتقفلت» والرجوع لشاشة الإعداد.
- `data/Models.kt`: قراءة وقت الحدث من `ts` (ملي ثانية → ثواني) مع بقاء دعم `created_at`.

الشاشات ما اتلمستش. تفاصيل «الناقص» في تقرير التسليم.
