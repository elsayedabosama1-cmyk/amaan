# عقد مسارات حجب التطبيقات — v1.0 (نهائي)

كل المسارات تحت نفس نموذج التوقيع الموجود: كل طلب موقّع بمفتاح الجهاز، والبيت بيتحدد من
`device.household_id`. الأخطاء بترجع `{error, ...}` بكود HTTP.

## ١) قائمة التطبيقات

### `POST /v1/apps` — من جهاز الطفل
```json
{ "apps": [ { "package": "com.whatsapp", "label": "WhatsApp" } ] }
```
- **استبدال كامل**: صفوف الجهاز بتتمسح وتتكتب من جديد في نفس الطلب.
- حدود: ٤٠٠ تطبيق، `package` بشكل `a.b.c` وطوله ≤ ١٥٠، `label` ≤ ١٠٠ (لو فاضي بيبقى الـpackage).
- ردود: `200 {ok, count, updated_at}` · `400 bad_package | bad_app` · `403 child_only` ·
  `409 not_paired` · `413 too_many_apps`.
- **أثر جانبي مقصود:** أي تطبيق مش في القائمة الجديدة وليه حجب نشط (أو مستلم/منتظر) بيتقفل فورًا
  بحالة `failed` وسبب `app_uninstalled`، والوالد بيشوفها.

### `GET /v1/apps?device_id=<child>` — للوالد
```json
{ "device_id": "...", "updated_at": 1766556000000,
  "apps": [ { "package": "com.whatsapp", "label": "WhatsApp" } ] }
```
- `device_id` (أو `childId`) مطلوب · `403 parent_only` · `404 unknown_device` · `403 not_your_device`.
- جهاز ما رفعش لسه: `200 {apps: [], updated_at: null}`.

## ٢) الأوامر

### `POST /v1/command` — من الوالد
```json
{ "device_id": "<child>", "type": "block",
  "payload": { "package": "com.whatsapp", "until": 1766559600000 } }
```
- `block`: `until` = epoch ms أو `null` (لحد ما الوالد يلغي).
- `unblock`: `{ "package": "com.whatsapp" }` فقط.
- ردود: `201 {id}` · `400 bad_package` · `422 unknown_package` (التطبيق مش في `device_apps`) ·
  `422 until_in_past` · `422 protected_package` · `403 not_your_device`.
- **أولوية الإلغاء:** أمر `unblock` بيلغي فورًا أي أمر `block` لنفس الباكدج لسه في حالة
  `pending`/`received`: بيتحول `cancelled` (سبب `unblock_queued`) وبيتعمل له ack عشان مايتسلّمش
  للجهاز خالص.

### `POST /v1/command/ack` — من الجهاز (نهائي، بيطلع الأمر من الطابور)
```json
{ "id": "cmd-...", "status": "executed", "state": "active", "reason": null }
```
- `status`: `executed` | `failed` (زي الأول، متوافق مع كل الأوامر القديمة).
- `state` اختياري وفقط لأوامر `block`/`unblock`.
- رد: `200 {ok, changed, state?, state_error?}` — لو الحالة اترفضت، الأمر بيتعمله ack برضه
  (عشان مايقفلش الطابور) و`state_error` بيقول السبب.

### `POST /v1/command/state` — من الجهاز (تحديث بعد الـack)
```json
{ "id": "cmd-...", "state": "expired" }
```
- للانتقالات اللي بتحصل بعد التنفيذ: `active → expired | cancelled | failed`.
- ردود: `200 {ok, state, changed}` · `404 unknown_command` · `409 bad_transition` ·
  `403 child_only`.

### `GET /v1/commands?device_id=<child>&state=<s>&limit=<n>` — للوالد
```json
{ "device_id": "...", "commands": [
  { "id": "cmd-...", "type": "block", "package": "com.whatsapp", "label": "WhatsApp",
    "until": 1766559600000, "state": "active", "reason": null,
    "created_at": 1766556000000, "updated_at": 1766556012000, "applied_at": 1766556012000 } ] }
```
- `limit` افتراضي ٥٠ وأقصى ٢٠٠ · الأحدث أولًا · `403 not_your_device`.
- **الانتهاء المشتق:** لو `state = active` و`until + 60s < now`، القراءة بترجّع `expired` من غير ما
  تكتب. الصف المخزّن يفضل `active` لحد ما الجهاز يأكد إنه شال الحجب فعلًا.

## ٣) دورة حياة الحالة

```
pending ──> received ──> active ──> expired
   │            │           └────> cancelled
   └────────────┴──────────> failed
```
| من | مسموح إلى |
|---|---|
| `pending` | `received`, `active`, `failed` |
| `received` | `active`, `failed` |
| `active` | `expired`, `cancelled`, `failed` |
| `expired` / `cancelled` / `failed` | لا شيء (نهائية) |

- **السيرفر عمره ما بيحط `active`** — دي بتيجي من ack/state من الجهاز بس.
- تكرار نفس الحالة = `200 changed:false` (idempotent).

## ٤) سجل التدقيق

كل عملية بتتكتب في `audit_log` (والأحداث البارزة كمان في `events` عشان تظهر في الخط الزمني للوالد):

| action | actor | target | meta |
|---|---|---|---|
| `block_queued` / `unblock_queued` | جهاز الوالد | جهاز الطفل | `{package, label, until}` |
| `block_received` / `block_active` / `block_expired` / `block_cancelled` / `block_failed` | جهاز الطفل | الـpackage | `{command, type, package, reason}` |

كل صف فيه `household_id`, `actor_device_id`, `ts`. مع `command_states` (فيه `issued_by` = جهاز
الوالد، `created_at` = وقت الإصدار، `applied_at` = وقت التنفيذ الفعلي، `until` = المدة، `reason` =
سبب الفشل) بيبقى السجل كامل: مين، لمين، أنهي تطبيق، إمتى، المدة، إمتى اتنفذ، والنتيجة.

## ٥) قائمة الحماية (لا تُحجب)

السيرفر بيرفض `protected_package` (422) لـ: `android`, `com.android.systemui`, `com.android.settings`,
`com.android.phone`, `com.android.server.telecom`, `com.android.dialer`, `com.google.android.dialer`,
`com.android.emergency`, `com.android.permissioncontroller`, `com.google.android.permissioncontroller`,
`com.android.packageinstaller`, `com.google.android.packageinstaller`, `com.android.launcher`,
`com.android.launcher3`, `com.google.android.apps.nexuslauncher`, `com.amaan.app`, `com.amaan.parent`،
وأي باكدج يبدأ بـ`com.android.internal.` أو `com.android.providers.`.

الجهاز بيفرض نفس القائمة **وزيادة**: الـdialer الافتراضي الفعلي (`TelecomManager.defaultDialerPackage`)
والـlauncher النشط (`resolveActivity(ACTION_MAIN/CATEGORY_HOME)`). لو الأمر عدّى من السيرفر بأي سبب،
الجهاز بيرفضه بحالة `failed` وسبب `protected_package`.

## ٦) أسباب الفشل اللي الوالد بيشوفها

| reason | المعنى |
|---|---|
| `no_usage_access` | صلاحية «الاستخدام» مش ممنوحة على الفون |
| `no_overlay_permission` | صلاحية «الظهور فوق التطبيقات» مش ممنوحة |
| `app_not_installed` | التطبيق مش متسطّب وقت التنفيذ |
| `app_uninstalled` | التطبيق اتشال وهو محجوب |
| `service_start_failed` | النظام رفض تشغيل خدمة الحجب |
| `protected_package` | التطبيق في قائمة الحماية |
| `until_passed` | الأمر وصل بعد ما وقته خلص — ماتنفذش |
| `bad_package` | اسم باكدج غير صالح |

## ٧) اللي على السيرفر محتاج نشر

1. `wrangler d1 execute amaan-backend-staging --file=schema.sql` — بيضيف جدولين جديدين بس
   (`device_apps`, `command_states`)، كلهم `CREATE TABLE IF NOT EXISTS` فمش بيلمس أي جدول موجود.
2. `wrangler deploy` — النسخة الجديدة من `worker.js`.
3. مفيش أي تغيير في الجداول القديمة، ولا أي مسار قديم اتغيّر شكله.
