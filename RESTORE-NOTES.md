# RESTORE-NOTES — السورس اللي بنى آخر نسختين مسلّمتين

## من فين جه السورس

مفيش أي فرع في المستودع بيطابق اللي اتبنى منه آخر نسختين. الشجرة اللي جوه الـzip ده اتبنت كده:

**تطبيق الطفل (`child-app/`)**
1. `amaan-child-0.3.0-full-source.zip` — السورس الكامل اللي اتبعت في المهمة.
2. `amaan-child-device-owner-*.patch` — باتش الـdevice-owner (اتطبق كامل).
3. شغل المهمة نفسه (مش موجود في أي patch): الأوامر الموقّعة (`CommandAuth`)، سجل الأوامر (`CommandLedger`)، تثبيت رابط السيرفر (`RelayUrl`)، مستوى الحماية (`Protection`, `ProtectionStatus`, `GuardDowntime`), تأكيد الاقتران (`Pairing`), قاعدة «مفيش إشعار = مفيش تصوير» (`Notify`), الحجب (`BlockService`, `BlockMonitor`, `BlockNotifier`, `BlockOverlay`, `BlockReporter`, `BlockAdminReceiver`, `AppBlockStore`, `ProtectedApps`, `AppListReporter`, `AppBlockPermissions`), تعديلات على `GuardService`, `GuardWatchdog`, `GeofenceReceiver`, `RelayClient`, `RelayTransport`, `Settings`, `Consent`, `MainActivity`.

**تطبيق الوالد (`parent-app/`)**
1. `amaan-parent-1.3.1-full-source.zip` — السورس الكامل.
2. باتشات 1.3.2: `relink-client` (بدون هنك شاشة اللوج), `notify-commands`, `settings-protection`, `1.3.1-online-fix` (الجزء الخاص بالتطبيق).
3. شغل المهمة: `crypto/CommandAuth`, `data/LockPolicy`, `data/AlertLogic`, `data/BlockLogic`, `data/RelinkLogic`, تعديلات على `AmaanApi` (أوامر موقّعة + `COMMAND_TTL_MS`), `DeviceKeys`, `Models`, `ChildView`, `ParentRepository`, `Store` (قفل التطبيق), `MainActivity`, `SettingsScreen`, `ChildDetailScreen`, وإعداد توقيع حقيقي في `app/build.gradle.kts`.

## النسخ بالظبط

| التطبيق | applicationId | versionName | versionCode | compileSdk | targetSdk | AGP | Kotlin |
|---|---|---|---|---|---|---|---|
| الطفل | `com.amaan.app` | 0.4.0 | 14 | 36 | 36 | 8.13.2 | 2.2.20 |
| الوالد | `com.amaan.parent` | 1.3.1 | 13 | 35 | 35 | 8.6.1 | 2.0.21 |

الـAPK المسلّمان:
- الطفل: 13,397,146 بايت، sha256 `244458fb3ef5dc4fc7c953d046c4cd0477c867cd6d31e5ffe7797be2e4e6f8e2`
- الوالد: 29,165,653 بايت، sha256 `e5c9e6dc8ae2e3bba15e59f1e0443d0d7a22d813251cca92ebb956a40b11af26`

## اللي كان ناقص في المستودع (main عند كوميت a4d7b23)

- `child-app/` في المستودع كان 0.2.10 بـ23 ملف Kotlin؛ الشجرة دي 0.4.0 بـ51 ملف. **17 ملف** موجود هنا ومش موجود هناك، و**7 ملفات** مشتركة لكن مختلفة.
- ملفان موجودان في المستودع ومش موجودين هنا: `CameraOwner.kt` و`CameraOwnerBinding.kt` — دول من خط تطوير تاني، والبناء المسلّم مفيهومش. اتشالوا عشان الشجرة تطابق الـAPK بالظبط.
- `parent-app/` في المستودع كان 1.1.9 (vc10)؛ الشجرة دي 1.3.1 (vc13). **7 ملفات** زيادة هنا، و**16 ملف** مشترك مختلف.
- مجلد `parent-app/archives/` (نسخ 1.1.6–1.1.8) مش موجود في الـzip — مش جزء من البناء.

## البناء

    cd child-app  && ./gradlew assembleDebug      # أو assembleRelease
    cd parent-app && ./gradlew assembleDebug

- JDK 17، Android SDK platform 36 + build-tools 36.0.0 للطفل، وplatform 35 للوالد.
- التوقيع من متغيرات البيئة أو `keystore.properties` (مش جوه الـzip، ومش هيتحط في git):
  - الطفل: `AMAAN_KEYSTORE_PATH`, `AMAAN_STORE_PASSWORD`, `AMAAN_KEY_ALIAS`, `AMAAN_KEY_PASSWORD`
  - الوالد: `AMAAN_PARENT_KEYSTORE_PATH`, `AMAAN_PARENT_STORE_PASSWORD`, `AMAAN_PARENT_KEY_ALIAS`, `AMAAN_PARENT_KEY_PASSWORD`
- رقم الإصدار للطفل من `AMAAN_VERSION_CODE` (افتراضي 13) — البناء المسلّم استخدم 14.
- رابط السيرفر المثبّت في البناء: `https://amaan-backend.elsayedabosama1.workers.dev` (في `child-app/app/build.gradle.kts`)، ويمكن تجاوزه بـ`AMAAN_RELAY_URL`.

## التحقق بعد البناء

    apksigner verify --print-certs app/build/outputs/apk/debug/app-debug.apk
    aapt2 dump badging app/build/outputs/apk/debug/app-debug.apk | head -1

لازم تطلع نفس البصمات اللي في `SIGNING.md`، ونفس `versionName`/`versionCode`.
