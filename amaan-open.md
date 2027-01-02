# amaan-open.md — اللي لسه ناقص في تطبيق الوالد (1.3.2)

آخر تحديث: ٢ يناير ٢٠٢٧.

## ١) `/v1/device/rotate` — مطلوب تنفيذه في الخادم

إعادة ضبط جهاز الوالد بتشتغل دلوقتي على **بديل** لأن المسار الذري مش موجود في `backend/worker.js`:

- التطبيق بيجرّب `POST /v1/device/rotate` الأول.
- لو رجع `404`/`405` بينادي `POST /v1/revoke` (اللي بيقبل الجهاز يلغي نفسه)، وبعدها بيتأكد بنداء موقّع إن الهوية القديمة بقت `403 device_revoked`.
- لو الإثبات نجح: مسح محلي + `POST /v1/register` بهوية جديدة.

**أثر البديل:** `/v1/register` بيعمل **أسرة جديدة**، فالجهاز الجديد مش شايف الأجهزة الطفل القديمة، والتطبيق بيعرض `needsRepair = true` ورسالة إنهم محتاجين ربط من جديد. البيانات القديمة تفضل في أسرة يتيمة على الخادم.

**المطلوب:** تنفيذ العقد المكتوب في `amaan-rotate-contract.md`. لما يتنفذ، التطبيق بيستخدمه تلقائيًا من غير أي تعديل: `retireOldIdentity()` في `data/ParentRepository.kt` بيدخل المسار الذري أولًا.

## ٢) نطاق لكل طفل — مكتمل

- كل أمر واستعلام بياخد `deviceId` صريح من الشاشة: `sendCommand`, `setZone`, `clearZone`, `refreshApps`, `refreshBlockCommands`, `blockApp`, `unblockApp`. و`AmaanApi.command()` بقى بياخد الجهاز الهدف بدل `store.childDeviceId`.
- `MainActivity` بيحسب `shownChildId` (الطفل المعروض بالـid) وبيبعته مع كل نداء — مش «الطفل المختار حاليًا».
- `RepoState` فيه مخازن لكل طفل: `appsByChild`, `appsAtByChild`, `blockCommandsByChild`, `zones`، والحقول المفردة (`apps`, `appsAt`, `blockCommands`, `zoneLat/zoneLon/zoneRadiusM`) بقت **إسقاط** للطفل المختار بس، وبتتحدث في نفس اللحظة من مفتاحه.
- اتحذفت الحقول المفردة اللي كانت بتتملى من «أحدث حدث لأي طفل»: `location`, `locationAt`, `locationAccuracy`, `battery`, `locked`, `statusAt`, `lastPhotoPath`, `lastPhotoAt`. بيانات كل طفل بقت في `ChildView` بتاعتها بس.
- مناطق الأمان بقت متخزنة لكل طفل (`Store.zones` + `ChildZones`)، فمنطقة طفل ما بتظهرش تحت اسم طفل تاني ولا بتضيع بعد إعادة التشغيل.

## ٣) `USE_EXACT_ALARM` و`isMonitoringTool` في مانيفست الوالد

ما اتلمستش في الشجرة دي (`AndroidManifest.xml` متطابق مع الأصل). القرار (شيل `USE_EXACT_ALARM`، سيب `SCHEDULE_EXACT_ALARM`، وتأكيد إن `isMonitoringTool` مرة واحدة) لسه محتاج يتنفذ — قرار محور ٣ مش محوري.

## ٤) التوقيع

`versionCode = 14` و`versionName = "1.3.2"` في `app/build.gradle.kts`. الـAPK اللي بنيته debug وغير موقّع بمفتاحك: للتأكيد على إن الشجرة بتتبني، مش للتوزيع.
