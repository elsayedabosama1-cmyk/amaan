# الملفات المتغيرة + أوامر git

## تطبيق الطفل — `child/app/src/main/`

**جديدة (٩):**
```
java/com/amaan/app/AppBlockStore.kt        تخزين الحجب محليًا (بيفضل بعد الريستارت)
java/com/amaan/app/AppBlockPermissions.kt  فحص/فتح صلاحيات الاستخدام والـoverlay والـadmin
java/com/amaan/app/AppListReporter.kt      رفع قائمة التطبيقات (عند التغيير أو كل ١٢ ساعة)
java/com/amaan/app/BlockOverlay.kt         شاشة التغطية
java/com/amaan/app/BlockMonitor.kt         حلقة الكشف كل ثانية + كشف انتهاء الحجب/شيل التطبيق/سحب الصلاحية
java/com/amaan/app/BlockService.kt         foreground service (نوع specialUse)
java/com/amaan/app/BlockReporter.kt        تقارير الحالة مع طابور لما النت يقطع
java/com/amaan/app/BlockAdminReceiver.kt   device admin بسيط (حماية من الحذف)
java/com/amaan/app/BlockNotifier.kt        تنبيه تفعيل مسؤول الجهاز
java/com/amaan/app/ProtectedApps.kt        قائمة الحماية (ثابتة + الـdialer والـlauncher الفعليين)
res/xml/device_admin.xml                   تعريف الـadmin (بدون سياسات)
```

**معدّلة (٨):**
```
AndroidManifest.xml                 +PACKAGE_USAGE_STATS, SYSTEM_ALERT_WINDOW, FOREGROUND_SERVICE_SPECIAL_USE
                                    +BlockService (specialUse + property), +BlockAdminReceiver
java/.../Router.kt                  +Command.Block / Command.Unblock / CommandOutcome
java/.../CommandChannel.kt          map للأمرين + تمرير الـid + ack بالحالة
java/.../RelayClient.kt             ack(state,reason) + reportState() + postApps()
java/.../RemoteTransport.kt         +sendApps()
java/.../RelayTransport.kt          +sendApps()
java/.../GuardService.kt            تنفيذ block/unblock + رفض المحمي/المنتهي + flush للتقارير + رفع القائمة
java/.../BootReceiver.kt            إعادة تشغيل الحجب بعد الريستارت
java/.../Settings.kt                +lastAppsHash / lastAppsAt / lastAdminPrompt
```

## السيرفر — `backend/`

```
worker.js        +/v1/apps (POST/GET) +/v1/commands +/v1/command/state
                 + قائمة الحماية + سجل التدقيق + إغلاق حجب التطبيق اللي اتشال
                 + أولوية الإلغاء + حقول applied_at/label/issued_by
schema.sql       +device_apps +command_states (جدولان جديدان فقط، CREATE IF NOT EXISTS)
test/run.mjs     +٤٧ اختبار (الإجمالي ٢٢٦)
```

## تعديلات بعد أول كومبايل حقيقي

```
RemoteTransport.kt  NoopTransport نفّذ sendApps (كان ناقص -> "Object 'NoopTransport' is not abstract")
AndroidManifest.xml +QUERY_ALL_PACKAGES (من غيرها قائمة التطبيقات ناقصة على أندرويد ١١+)
GuardService.kt     حلقة الـbeacon بقت بتنادي BlockReporter.flush + AppListReporter.uploadIfNeeded
                    (إعادة محاولة كل beaconMinutes بدل تشغيل الخدمة بس)
```

## أوامر git

```bash
git checkout -b app-blocking security-fixes
# انسخ محتوى الـzip فوق الشجرة (نفس المسارات)
git add -A
git commit -m "app blocking: overlay block driven by relay commands, with audit trail and protected list"
git push -u origin app-blocking
```

## نشر السيرفر

```bash
cd backend
npx wrangler d1 execute amaan-backend-staging --remote --file=schema.sql   # جدولان جديدان فقط
npx wrangler deploy
```

مفيش أي migration على الجداول القديمة، ومفيش أي مسار قديم اتغيّر.
