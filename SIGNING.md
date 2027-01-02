# SIGNING — مفاتيح توقيع أمان (بصمات فقط)

الملف ده مرجع للبصمات. **مفيش أي مفتاح خاص أو كلمة سر هنا، ولازم ما يتحطش في المستودع أبدًا.**
المفتاحان محفوظان خارج المستودع، وكلمات السر في الخزنة.

## تطبيق الطفل — `com.amaan.app`

| البند | القيمة |
|---|---|
| الـalias | `amaan-child` |
| الخوارزمية | RSA 4096 / SHA256withRSA |
| الصلاحية | 30 سنة — لحد 2056-12-20 |
| Subject | `CN=Amaan Child, OU=Amaan, O=Amaan, L=Cairo, C=EG` |
| **SHA-256** | `47:7B:FE:90:E8:93:9B:C0:AC:DA:0C:E5:0C:82:EF:6C:20:67:90:5F:B7:91:E1:8A:26:F3:77:38:F5:71:D9:9E` |
| SHA-1 | `62:FC:2B:50:49:0F:F9:2F:61:71:6E:62:25:13:3A:5F:45:2C:99:BF` (من المفتاح الأول، للمرجع) |
| أول بناء موقّع به | 0.4.0 (versionCode 14) — sha256 للـAPK `244458fb3ef5dc4fc7c953d046c4cd0477c867cd6d31e5ffe7797be2e4e6f8e2` |

## تطبيق الوالد — `com.amaan.parent`

| البند | القيمة |
|---|---|
| الـalias | `amaan-parent` |
| الخوارزمية | RSA 4096 / SHA256withRSA |
| الصلاحية | 30 سنة — لحد 2056-12-20 |
| Subject | `CN=Amaan Parent, OU=Amaan, O=Amaan, L=Cairo, C=EG` |
| **SHA-256** | `44:11:F7:DA:6A:AE:15:00:18:FF:E8:AB:4C:A8:44:C9:3A:3D:CE:36:B5:30:31:E3:18:DA:49:6E:AA:0E:C6:E0` |
| أول بناء موقّع به | 1.3.1 (versionCode 13) — sha256 للـAPK `e5c9e6dc8ae2e3bba15e59f1e0443d0d7a22d813251cca92ebb956a40b11af26` |

## المفتاح القديم

تطبيق الطفل كان قبل كده بيتوقّع بمفتاح `amaan-release.jks` (موجود في مستودع `amaan-signing`). من 0.4.0 بقى بمفتاح جديد، فالنسخة الجديدة **مش هتتركب فوق القديمة**: لازم إلغاء تثبيت ثم تثبيت ثم إعادة ربط للجهاز.

## التحقق

    apksigner verify --print-certs app-debug.apk
    keytool -list -v -keystore amaan-child.jks -alias amaan-child

أي نسخة منشورة ببصمة مختلفة عن اللي فوق لازم تتوقف وتتراجع.
