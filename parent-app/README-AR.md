# أمان — سورس تطبيق الأب (1.1.7)

تطبيق ولي الأمر: `com.amaan.parent`، versionCode 8، versionName 1.1.7.
ده نفس الكود اللي اتبنى منه الـAPK اللي اتسلّم.

## المطلوب
- JDK 17
- Android SDK: platform 35 و build-tools 35.0.0
- Gradle: فيه wrapper في المشروع (8.7)

## البناء
```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
export JAVA_HOME=/path/to/jdk17
./gradlew :app:assembleRelease -PdebugSignRelease=true -x lintVitalRelease
```
الناتج: `app/build/outputs/apk/release/app-release.apk`.

`-PabiFilter=arm64-v8a,armeabi-v7a` بيطلع APK أصغر (حوالي 10 ميجا بدل 19).
`-PdebugSignRelease=true` بيوقّع بمفتاح الـdebug بتاع Gradle؛ لمفتاحك الخاص شيل الفلاج وحدّد `signingConfig` في `app/build.gradle.kts`.

## ملاحظات
- مفيش أي مفتاح توقيع ولا كلمة سر ولا توكن في الحزمة.
- `local.properties` مش موجود — بيتعمل محليًا (فيه مسار الـSDK).
- الاختبارات: `./gradlew :app:testDebugUnitTest` (Robolectric).
