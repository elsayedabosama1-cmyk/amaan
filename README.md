# أمان — Amaan

تطبيق حماية أبوي للأندرويد: تطبيق للوالد يتابع الأجهزة، وتطبيق للطفل يبعت الحالة والموقع ويستقبل الأوامر. المستودع ده فيه البرنامج كله في مكان واحد.

| المجلد | إيه اللي جواه | الحزمة | النسخة |
|---|---|---|---|
| `parent-app/` | تطبيق الوالد (Kotlin + Compose): الأجهزة، الصور، حالة الحماية | `com.amaan.parent` | 1.1.9 (vc 10) |
| `child-app/` | تطبيق الطفل: الخدمة الأمامية، الموقع، الكاميرا، الاقتران | `com.amaan.app` | 0.2.10 |
| `backend/` | الـWorker بتاع الـrelay + المخطط والترحيلات والاختبارات | — | — |
| `docs/` | البروتوكول، السياسات، عقد حالة الحماية | — | — |

`parent-app/archives/` فيها نسخ المصدر القديمة (1.1.6 و1.1.7 و1.1.8) للرجوع بس، والكود الحالي في `parent-app/app`.

## البناء

كل تطبيق مشروع Gradle مستقل وله الـwrapper بتاعه:

    cd parent-app && ./gradlew assembleDebug     # Gradle 8.7 · AGP 8.6.1 · Kotlin 2.0.21
    cd child-app  && ./gradlew assembleDebug     # Gradle 8.13 · AGP 8.13.2 · Kotlin 2.2.20

الـbackend على كلاودفلير، واختباراته محليًا: `cd backend && node test/run.mjs`

## التوقيع

المفتاح مش في المستودع ومش هيتحط فيه. البناء الموقّع بيقرأ من متغيرات بيئة أو من `keystore.properties` محلي (والاتنين في `.gitignore`): `AMAAN_KEYSTORE_PATH` و `AMAAN_STORE_PASSWORD` و `AMAAN_KEY_ALIAS` و `AMAAN_KEY_PASSWORD`. في CI المفتاح بيتفك من `AMAAN_KEYSTORE_BASE64` في أسرار المستودع.

## الإصدارات

الحزم (`.aab` و `.apk`) مش بتتخزن في git، بتنزل كـrelease assets بس.

## الخصوصية

سياسة الخصوصية في PRIVACY.md، والصفحة المنشورة: https://elsayedabosama1-cmyk.github.io/policies/amaan.html
