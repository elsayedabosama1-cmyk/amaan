# أمان — Amaan

تطبيق حماية أبوي للأندرويد: بيبعت حالة الجهاز وموقعه كل مدة، وبيصوّر صورة أو بث قصير
من الكاميرا لما الوالد يطلبها. الحماية بتشتغل كخدمة أمامية ثابتة (foreground service).

## الحزم
- تطبيق الوالد: `com.amaan.parent`
- تطبيق الطفل: `com.amaan.app`

## الإصدار الحالي
0.2.6 (versionCode 9)

## الأمان والتوقيع
الـAAB موقّع بمفتاح الإصدار:
- Subject: `CN=Amaan Child, O=Amaan, C=EG`
- SHA-256: `DD:71:59:74:BA:DA:05:DC:E0:9F:FF:4F:18:E9:E1:9C:CD:12:DF:9E:92:4B:D6:B7:58:5A:32:69:A7:D5:46:89`

## سياسة الخصوصية
https://elsayedabosama1-cmyk.github.io/policies/amaan.html

## الملفات
- `amaan-child-0.2.6-9.aab` — حزمة أندرويد للنشر على Google Play.
- `PRIVACY.md` — ملخص سياسة الخصوصية.

## السورس
سورس تطبيق الطفل كامل في مجلد `source/` (Kotlin + Jetpack Compose). تطبيق ولي الأمر
(`com.amaan.parent`) وسورس الـrelay في حزم منفصلة.
