# أمان — سورس تطبيق الابن (0.2.3)

تطبيق الموبايل المتابَع: `com.amaan.app`، versionCode 6، versionName 0.2.3.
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

## ملاحظات
- مفيش أي keystore ولا كلمة سر ولا توكن في الحزمة.
- لو المفتاح اتغير، الموبايل لازم يتشال منه التطبيق القديم الأول.
- أوامر الصور مقفولة افتراضيًا (`photoRequestsAllowed = false`) لحد ما تتفعّل من شاشة التطبيق.
