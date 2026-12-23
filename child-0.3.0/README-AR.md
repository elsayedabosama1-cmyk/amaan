# أمان — سورس تطبيق الابن (0.2.9)

تطبيق الموبايل المتابَع: `com.amaan.app`، versionCode 12، versionName 0.2.9.
ده نفس الكود اللي اتبنى منه الـAPK اللي اتسلّم.

## المطلوب
- JDK 17
- Android SDK: platform 36 و build-tools 36.0.0
- Gradle 8.13 (مفيش wrapper في المشروع)

## البناء
```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
export JAVA_HOME=/path/to/jdk17
export AMAAN_KEYSTORE_PATH=/path/to/child.jks
export AMAAN_STORE_PASSWORD=...   # الباسورد مش في الحزمة
export AMAAN_KEY_ALIAS=amaan
export AMAAN_KEY_PASSWORD=...
export AMAAN_VERSION_CODE=6
gradle :app:assembleRelease -x lintVitalRelease
```
أو حط نفس القيم في `keystore.properties` في جذر المشروع.

`AMAAN_VERSION_CODE` إجباري عمليًا: من غيره بيبقى 1 والموبايل بيرفض التحديث.

## تحفّظ على `USE_EXACT_ALARM`

التطبيق بيعلن `USE_EXACT_ALARM` عشان منبّه الحراسة يفضل **دقيق**. السبب: استثناء تشغيل خدمة أمامية من الخلفية في أندرويد بيغطي «المنبّه الدقيق» بس؛ المنبّه غير الدقيق مش داخل في الاستثناء، والخدمة بتترفض من غير ما حد يعرف. الصلاحية دي بتتاخد تلقائي على أندرويد ١٣+ من غير أي طلب من المستخدم.

لو التطبيق نزل Google Play في يوم من الأيام، الصلاحية دي محتاجة تبرير في الـPlay Console (use case: تطبيق عائلي بيسترجع خدمة حماية بعد ما النظام يوقفها)، وPlay ممكن ترفضها. البديل ساعتها: طلب «التنبيهات والتذكيرات» من المستخدم + استثناء توفير الطاقة، والاعتماد على البدء من `BOOT_COMPLETED` (مسموح بنوع location) كمسار أساسي.

## ملاحظات
- مفيش أي keystore ولا كلمة سر ولا توكن في الحزمة.
- لو المفتاح اتغير، الموبايل لازم يتشال منه التطبيق القديم الأول.
- أوامر الصور مقفولة افتراضيًا (`photoRequestsAllowed = false`) لحد ما تتفعّل من شاشة التطبيق.
