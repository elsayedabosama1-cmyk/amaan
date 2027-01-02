package com.amaan.parent.data

import android.content.Context
import com.amaan.parent.crypto.DeviceKeys
import com.amaan.parent.net.AmaanApi
import com.amaan.parent.net.AmaanSocket
import com.amaan.parent.notify.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * The whole parent side in one place: registration, pairing, commands, the parent socket,
 * polling fallback, photo frames and notifications.
 *
 * Nothing here talks to anything except the relay's documented routes.
 */
class ParentRepository private constructor(private val app: Context) {

    val store = Store(app)
    private val api = AmaanApi(store)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshLock = Mutex()

    private val _state = MutableStateFlow(RepoState())
    val state: StateFlow<RepoState> = _state.asStateFlow()

    private var activeCount = 0
    private var pollJob: Job? = null
    private var socket: AmaanSocket? = null
    private var initialLoadDone = false
    private var commandsLoaded = false
    private var lastHouseholdTry = 0L
    private var lastProtectionTry = 0L
    private var lastChildrenTry = 0L
    private var lastStorageTry = 0L
    private var lastCommandsTry = 0L

    init {
        val cached = loadCachedEvents()
        _state.value = derived(
            RepoState(
                baseUrl = store.baseUrl,
                registered = store.registered,
                deviceName = store.deviceName,
                deviceId = store.deviceId,
                childDeviceId = store.childDeviceId,
                zoneLat = store.zoneLat.takeIf { !it.isNaN() },
                zoneLon = store.zoneLon.takeIf { !it.isNaN() },
                zoneRadiusM = store.zoneRadiusM,
                styleUrl = store.styleUrl,
                serviceEnabled = store.serviceEnabled,
                knownNames = namesFrom(store.knownNames),
                zones = ChildZones.decode(store.zones),
                events = cached
            ),
            cached
        )
    }

    init {
        // A reset that was interrupted resumes at the step it stopped on.
        if (store.resetRecord.active) scope.launch { resetDevice() }
    }

    /* ------------------------------------------------------------ lifecycle */

    fun acquire() {
        activeCount += 1
        if (activeCount == 1) startSync()
    }

    fun release() {
        activeCount = (activeCount - 1).coerceAtLeast(0)
        if (activeCount == 0) stopSync()
    }

    private fun startSync() {
        if (!store.registered || store.baseUrl.isBlank()) return
        // The relay has no parent socket: /v1/ws/parent does not exist there. The poll below is the
        // channel, and it was always the delivery guarantee even when the socket was up.
        if (socket != null) {
            runCatching { socket?.stop() }
            socket = null
        }
        if (pollJob == null) {
            pollJob = scope.launch {
                while (isActive) {
                    refresh()
                    // The protection state has its own clock, on purpose: the dashboard's state comes
                    // from the relay, so a broken event feed must not freeze it on an old answer.
                    val now = System.currentTimeMillis()
                    if (now - lastProtectionTry > PROTECTION_POLL_MS) {
                        lastProtectionTry = now
                        val protectionResult = runCatching { refreshProtection() }.getOrNull()
                        // A protection read that failed shows up as a stale state in the section, not
                        // as a sync error: the event feed may be perfectly healthy.
                        if (protectionResult?.isFailure == true && _state.value.sync.ok == true) {
                            _state.value = _state.value.copy(error = null)
                        }
                    }
                    delay(15_000L)
                }
            }
        }
    }

    /** The child the screen is showing right now; the projection, never a command target. */
    private fun selectedChild(): String? = _state.value.selectedChildId ?: store.childDeviceId

    private fun stopSync() {
        socket?.stop()
        socket = null
        pollJob?.cancel()
        pollJob = null
        // No socket exists to be "connected": the flag now only mirrors the last real sync.
        _state.value = _state.value.copy(socketConnected = false)
    }

    /* ------------------------------------------------------------- settings */

    fun setBaseUrl(url: String) {
        store.baseUrl = url
        refreshFromStore()
        if (store.registered && store.baseUrl.isNotBlank()) {
            stopSync()
            startSync()
        }
    }

    fun setDeviceName(name: String) {
        store.deviceName = name
        _state.value = _state.value.copy(deviceName = name)
    }

    fun setStyleUrl(url: String) {
        store.styleUrl = url
        _state.value = _state.value.copy(styleUrl = url)
    }

    fun setServiceEnabled(enabled: Boolean) {
        store.serviceEnabled = enabled
        _state.value = _state.value.copy(serviceEnabled = enabled)
    }

    fun clearMessages() {
        _state.value = _state.value.copy(message = null, error = null)
    }

    private fun refreshFromStore() {
        _state.value = _state.value.copy(
            baseUrl = store.baseUrl,
            registered = store.registered,
            deviceName = store.deviceName,
            deviceId = store.deviceId,
            childDeviceId = store.childDeviceId,
            childName = store.childName,
            zoneLat = store.zoneLat.takeIf { !it.isNaN() },
            zoneLon = store.zoneLon.takeIf { !it.isNaN() },
            zoneRadiusM = store.zoneRadiusM,
            styleUrl = store.styleUrl,
            serviceEnabled = store.serviceEnabled
        )
    }

    /* ---------------------------------------------------------- registration */

    suspend fun register(): Result<Unit> = withContext(Dispatchers.IO) {
        if (store.baseUrl.isBlank()) {
            return@withContext fail("لازم تحط رابط الخادم الأول")
        }
        busy(true)
        try {
            val res = api.register(store.deviceName.ifBlank { "أب" })
            when (res.code) {
                201, 409 -> {
                    store.registered = true
                    val household = res.json?.optString("household_id").orEmpty()
                    if (household.isNotBlank()) store.householdId = household
                    refreshFromStore()
                    _state.value = _state.value.copy(message = "الجهاز اتسجل. المفتاح جوه Keystore.")
                    startSync()
                    refresh()
                    Result.success(Unit)
                }
                401 -> fail("التوقيع مرفوض (${res.message()}). اتأكد إن ساعة الموبايل مضبوطة.")
                else -> fail("التسجيل فشل: ${res.message()}")
            }
        } catch (e: Exception) {
            fail(e.message ?: "التسجيل فشل")
        } finally {
            busy(false)
        }
    }

    suspend fun checkHealth(): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val res = api.health()
            if (res.ok) {
                _state.value = _state.value.copy(message = "الخادم شغال ✓")
                Result.success(Unit)
            } else {
                fail("الخادم رد ${res.code}")
            }
        } catch (e: Exception) {
            fail("مش قادر أوصل للخادم: ${e.message}")
        }
    }

    /* --------------------------------------------------------------- pairing */

    suspend fun startPairing(): Result<String> = withContext(Dispatchers.IO) {
        if (!store.registered) {
            return@withContext failResult("سجل الجهاز الأول")
        }
        busy(true)
        try {
            val res = api.pairStart()
            if (!res.ok) {
                return@withContext failResult("كود الربط فشل: ${res.message()}")
            }
            val code = res.json?.optString("code").orEmpty()
            // The relay answers expires_in (seconds from now). The old one answered expires_at (an
            // absolute second). Both are read, so the countdown on the setup screen is right either
            // way instead of sitting at zero.
            val absolute = res.json?.optLong("expires_at", 0L) ?: 0L
            val inSeconds = res.json?.optLong("expires_in", 0L) ?: 0L
            val expiresAt = when {
                absolute > 0L -> absolute
                inSeconds > 0L -> System.currentTimeMillis() / 1000L + inSeconds
                else -> 0L
            }
            if (code.isBlank()) {
                return@withContext failResult("الخادم مرجعش كود")
            }
            _state.value = _state.value.copy(
                pairCode = code,
                pairExpiresAt = expiresAt,
                message = "الكود صالح ١٠ دقايق. دخّله على موبايل الابنة."
            )
            // The parent learns about the child only through its first event.
            scope.launch {
                repeat(20) {
                    refresh()
                    if (store.childDeviceId != null) return@launch
                    delay(15_000L)
                }
            }
            Result.success(code)
        } catch (e: Exception) {
            failResult("كود الربط فشل: ${e.message}")
        } finally {
            busy(false)
        }
    }

    /* -------------------------------------------------------------- commands */

    /**
     * Sends one command to one child. [deviceId] is always the child the screen is about, so a
     * command can never be delivered to a sibling because the selection moved on.
     */
    suspend fun sendCommand(deviceId: String, type: String, payload: JSONObject? = null): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (!store.registered) {
                return@withContext fail("سجل الجهاز الأول")
            }
            try {
                if (deviceId.isBlank()) return@withContext fail("مفيش جهاز طفل محدد")
                val res = api.command(deviceId, type, payload)
                when {
                    res.ok -> {
                        _state.value = _state.value.copy(message = "الأمر اتبعت ✓")
                        Result.success(Unit)
                    }
                    res.code == 409 && res.message().contains("no_child") ->
                        fail("مفيش جهاز ابنة مربوط لسه")
                    res.code == 409 -> fail("لسه مفيش ربط. اعمل كود ربط الأول.")
                    res.code == 429 -> fail("بعّتت أوامر كتير في وقت قصير. استنى دقيقة.")
                    res.code == 401 || res.code == 403 -> {
                        authProblem(res.code, res.message())
                        fail("الجهاز مش مقبول على الخادم (${res.message()})")
                    }
                    else -> fail("الأمر فشل: ${res.message()}")
                }
            } catch (e: Exception) {
                fail("الأمر فشل: ${e.message}")
            }
        }

    suspend fun setZone(deviceId: String, lat: Double, lon: Double, radiusM: Int): Result<Unit> {
        if (deviceId.isBlank()) return fail("مفيش جهاز طفل محدد")
        val payload = JSONObject()
            .put("lat", lat)
            .put("lon", lon)
            .put("radius_m", radiusM)
        val result = sendCommand(deviceId, "set_zone", payload)
        if (result.isSuccess) {
            val selected = deviceId == selectedChild()
            if (selected) {
                // The single zone fields describe the selected child only; another child's zone
                // is never shown under her name.
                store.zoneLat = lat
                store.zoneLon = lon
                store.zoneRadiusM = radiusM
            }
            _state.value = _state.value.copy(
                zones = _state.value.zones + (deviceId to ChildZone(lat, lon, radiusM)),
                zoneLat = if (selected) lat else _state.value.zoneLat,
                zoneLon = if (selected) lon else _state.value.zoneLon,
                zoneRadiusM = if (selected) radiusM else _state.value.zoneRadiusM
            )
            store.zones = ChildZones.encode(_state.value.zones)
        }
        return result
    }

    suspend fun clearZone(deviceId: String): Result<Unit> {
        if (deviceId.isBlank()) return fail("مفيش جهاز طفل محدد")
        val result = sendCommand(deviceId, "clear_zone", null)
        if (result.isSuccess) {
            val selected = deviceId == selectedChild()
            if (selected) {
                store.zoneLat = Double.NaN
                store.zoneLon = Double.NaN
            }
            _state.value = _state.value.copy(
                zones = _state.value.zones - deviceId,
                zoneLat = if (selected) null else _state.value.zoneLat,
                zoneLon = if (selected) null else _state.value.zoneLon
            )
            store.zones = ChildZones.encode(_state.value.zones)
        }
        return result
    }

    /**
     * Deletes the household on the relay and everything this phone kept: the registration, the
     * cached events and the saved photos. The screens only go back to setup after the relay says
     * the data is gone — a local wipe that quietly left the server copy behind would be the worst
     * of both worlds.
     */
    suspend fun deleteAccount(): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val res = api.deleteAccount()
            if (!res.ok) {
                return@withContext fail("حذف بيانات الأسرة فشل: ${res.message()}")
            }
            stopSync()
            store.wipeRegistration()
            PhotoStore.clear(app)
            AvatarStore.clear(app)
            _state.value = RepoState(
                baseUrl = store.baseUrl,
                deviceName = store.deviceName,
                styleUrl = store.styleUrl,
                serviceEnabled = store.serviceEnabled,
                message = "اتمسحت بيانات الأسرة من الخادم ومن الجهاز."
            )
            Result.success(Unit)
        } catch (e: Exception) {
            fail("حذف بيانات الأسرة فشل: ${e.message}")
        }
    }

    /* ---------------------------------------------------------------- revoke */

    suspend fun unpair(): Result<Unit> {
        val child = _state.value.selectedChildId ?: store.childDeviceId
            ?: return fail("لسه مفيش جهاز ابنة معروف. مفيش حاجة تتلغي.")
        return unpairChild(child)
    }

    /**
     * Full reset: revoke this device on the relay, then come back with a fresh device id and
     * the same Keystore key.
     */
    /**
     * Full reset of this parent device.
     *
     * The order is the whole point (see [ResetLogic]): the relay retires the old identity first and
     * proves it, and only then does this phone erase anything. If any step is refused or the network
     * is gone, the local registration stays exactly as it was and the record says why. If the phone
     * dies mid-way, the next launch resumes from the step it stopped on.
     *
     * The identity itself is rotated in place (`POST /v1/device/rotate`): a new Keystore key and a new
     * device id inside the same household, so the children stay paired and their history is kept. The
     * request is signed with the OLD key, which is why [DeviceKeys] keeps both keys until the relay
     * answers. A relay without that route falls back to revoke + re-register, which is what this app
     * did before.
     */
    suspend fun resetDevice(): Result<Unit> = withContext(Dispatchers.IO) {
        if (store.baseUrl.isBlank()) return@withContext fail("لازم تحط رابط الخادم الأول")
        busy(true)
        try {
            var record = store.resetRecord
            if (!record.active) {
                record = ResetRecord(
                    phase = ResetPhase.PREPARED,
                    oldDeviceId = store.deviceId,
                    oldHouseholdId = store.householdId,
                    startedAt = System.currentTimeMillis()
                )
            }
            // The id the new identity will have, written down before the relay is asked. With it the
            // app can tell a lost answer apart from a refusal: it asks the relay whether that exact
            // identity works, instead of being stranded between two keys.
            if (record.newDeviceId.isBlank()) record = record.copy(newDeviceId = java.util.UUID.randomUUID().toString())
            store.resetRecord = record
            stopSync()

            // 1) The relay retires the old identity and proves it.
            if (ResetLogic.nextStep(record) == ResetStep.CONTACT_SERVER) {
                val now = System.currentTimeMillis()
                when (val retired = retireIdentity(record)) {
                    is Retired.InPlace -> {
                        record = ResetLogic.advance(record, ResetEvent.RevokedProof, now)
                            .copy(rotated = true, newDeviceId = retired.deviceId)
                        if (retired.householdId.isNotBlank()) store.householdId = retired.householdId
                    }
                    is Retired.Revoked -> record = ResetLogic.advance(record, ResetEvent.RevokedProof, now)
                    is Retired.Refused ->
                        record = ResetLogic.advance(record, ResetEvent.RevokeRejected(retired.code, retired.detail), now)
                    is Retired.NoNetwork -> record = ResetLogic.advance(record, ResetEvent.NetworkFailure, now)
                    is Retired.Unsupported -> record = ResetLogic.advance(record, ResetEvent.NetworkFailure, now)
                }
                store.resetRecord = record
                if (ResetLogic.nextStep(record) != ResetStep.WIPE_LOCAL) {
                    return@withContext fail(ResetLogic.blockedMessage(record))
                }
            }

            // 2) The local identity. A rotation already gave the relay the new id, so this adopts it
            // and keeps the household, the children and the cached history; the old key leaves the
            // phone here and only here. Without a rotation this is the old wipe: fresh id, nothing kept.
            val wiped = ResetLogic.advance(record, ResetEvent.LocalWiped, System.currentTimeMillis())
            if (wiped.phase != ResetPhase.LOCAL_WIPED) {
                return@withContext fail(ResetLogic.blockedMessage(record))
            }
            record = wiped
            store.resetRecord = record
            if (record.rotated) {
                DeviceKeys.commitRotation()
                store.adoptRotatedIdentity(record.newDeviceId, store.householdId)
                _state.value = _state.value.copy(
                    registered = true,
                    deviceId = store.deviceId,
                    childDeviceId = store.childDeviceId
                )
            } else {
                DeviceKeys.cancelRotation()
                store.wipeRegistration()
                PhotoStore.clear(app)
                AvatarStore.clear(app)
                _state.value = _state.value.copy(registered = false, childDeviceId = null, events = emptyList())
            }
            refreshFromStore()

            // 3) The new identity on the relay. A rotation registered it already; the fallback still
            // has to register the id the wipe just made.
            if (ResetLogic.nextStep(record) == ResetStep.REGISTER) {
                if (record.rotated) {
                    record = ResetLogic.advance(record, ResetEvent.Registered, System.currentTimeMillis())
                } else {
                    val res = api.register(store.deviceName.ifBlank { "أب" })
                    if (res.code != 201 && res.code != 409) {
                        val failed = ResetLogic.advance(
                            record,
                            ResetEvent.RegisterFailed(res.code, res.message()),
                            System.currentTimeMillis()
                        )
                        store.resetRecord = failed
                        return@withContext fail(failed.lastError ?: "التسجيل الجديد فشل")
                    }
                    val newHousehold = res.json?.optString("household_id").orEmpty()
                    if (newHousehold.isNotBlank()) store.householdId = newHousehold
                    record = ResetLogic.advance(record, ResetEvent.Registered, System.currentTimeMillis())
                }
                record = record.copy(needsRepair = ResetLogic.needsRepair(record.oldHouseholdId, store.householdId))
            }

            // 4) Finish: the record is cleared only once the new identity is registered.
            store.registered = true
            store.resetRecord = ResetRecord()
            refreshFromStore()
            _state.value = _state.value.copy(message = ResetLogic.doneMessage(record))
            startSync()
            refresh()
            Result.success(Unit)
        } catch (e: Exception) {
            fail("إعادة الضبط فشلت: ${e.message}")
        } finally {
            busy(false)
        }
    }

    /** What the relay did with the old identity. */
    private sealed class Retired {
        /** The relay rotated in place: same household, new device id, new key already installed. */
        data class InPlace(val deviceId: String, val householdId: String) : Retired()

        /** No rotate route on this relay; the revoke + re-register path proved the retirement. */
        object Revoked : Retired()

        /** This relay has neither route. Nothing was retired. */
        object Unsupported : Retired()

        data class Refused(val code: Int, val detail: String) : Retired()

        object NoNetwork : Retired()
    }

    /**
     * Retires the old identity, preferring the atomic route.
     *
     * `/v1/device/rotate` is one household, one key rotation, the children stay. A relay without it
     * answers 404/405, and then `/v1/revoke` is the fallback: it does accept a device revoking itself,
     * and the result is proved with a signed call — only `403 device_revoked` counts as proof, because
     * a route that silently no-ops would answer 200 as well.
     */
    private fun retireIdentity(record: ResetRecord): Retired {
        val rotated = rotateInPlace(record)
        return if (rotated is Retired.Unsupported) retireByRevoke(record) else rotated
    }

    /**
     * The atomic path. The new key is made first and kept beside the old one; the request is signed
     * with the old key, which is still the active one until [DeviceKeys.commitRotation].
     */
    private fun rotateInPlace(record: ResetRecord): Retired {
        // A previous attempt may have reached the relay and lost the answer. The new key is still
        // waiting, so ask with it directly instead of rotating a second time.
        probeRotated(record)?.let { return it }

        val pendingJwk = try {
            DeviceKeys.beginRotation()
        } catch (e: Exception) {
            // No usable keystore on this phone: fall back to the revoke path rather than fail the reset.
            return Retired.Unsupported
        }

        val res = try {
            api.rotateDevice(pendingJwk, record.newDeviceId.ifBlank { null }, "user_reset")
        } catch (e: Exception) {
            // The request may have arrived. Ask with the identity it would have created before
            // deciding that the rotation did not happen.
            probeRotated(record)?.let { return it }
            DeviceKeys.cancelRotation()
            return Retired.NoNetwork
        }
        if (res.ok) {
            val id = res.json?.optString("device_id").orEmpty().ifBlank { record.newDeviceId }
            val household = res.json?.optString("household_id").orEmpty()
            if (id.isBlank()) {
                DeviceKeys.cancelRotation()
                return Retired.Refused(res.code, "الخادم ما رجّعش هوية جديدة")
            }
            return Retired.InPlace(id, household)
        }
        if (res.code == 404 || res.code == 405) {
            DeviceKeys.cancelRotation()
            return Retired.Unsupported
        }
        // A taken id can also mean the last attempt did land. Only the probe can tell.
        if (res.code == 409) probeRotated(record)?.let { return it }
        DeviceKeys.cancelRotation()
        return Retired.Refused(res.code, res.message())
    }

    /**
     * Did the identity we were about to create already start working? Answers [Retired.InPlace] when
     * it did, and null when there is nothing to prove (no pending key, no id written down).
     */
    private fun probeRotated(record: ResetRecord): Retired? {
        val alias = DeviceKeys.pendingAlias() ?: return null
        if (record.newDeviceId.isBlank()) return null
        val res = try {
            api.householdAs(record.newDeviceId, alias)
        } catch (e: Exception) {
            return null
        }
        if (!res.ok) return null
        val household = res.json?.optString("household_id").orEmpty()
        return Retired.InPlace(record.newDeviceId, household)
    }

    /** The fallback: revoke the old id, then prove the old key is refused. */
    private fun retireByRevoke(record: ResetRecord): Retired {
        val revoke = try {
            api.revokeSelf(record.oldDeviceId)
        } catch (e: Exception) {
            return Retired.NoNetwork
        }
        if (!revoke.ok && revoke.code != 404) {
            return Retired.Refused(revoke.code, revoke.message())
        }
        val proof = try {
            api.protection()
        } catch (e: Exception) {
            return Retired.NoNetwork
        }
        if (proof.code != 403) {
            return Retired.Refused(proof.code, "الخادم لسه بيقبل هوية الجهاز القديمة")
        }
        return Retired.Revoked
    }

    /* ----------------------------------------------------------------- events */

    suspend fun refresh() = withContext(Dispatchers.IO) {
        refreshLock.withLock {
            if (!store.registered || store.baseUrl.isBlank()) return@withLock
            // The feed is read oldest first, one page at a time, and the cursor only ever moves
            // forward. A phone that was off for a day can have several pages waiting; taking only the
            // newest page and moving the cursor to it would step over everything older for ever.
            var since = EventCursor.windowStart(store.lastEventTs)
            var after = store.lastEventId
            var cursorTs = store.lastEventTs
            var cursorId = store.lastEventId
            val known = _state.value.events.map { it.id }.toMutableSet()
            val fresh = ArrayList<AmEvent>()
            var pages = 0
            while (pages < MAX_EVENT_PAGES) {
                val res = try {
                    api.events(since, after, AmaanApi.EVENTS_PAGE)
                } catch (e: Exception) {
                    recordSyncFailure(e.message ?: "مش قادر أوصل للخادم")
                    return@withLock
                }
                if (!res.ok) {
                    recordSyncFailure("الخادم رد ${res.code}: ${res.message()}")
                    if (res.code == 401 || res.code == 403) authProblem(res.code, res.message())
                    return@withLock
                }
                recordSyncSuccess()
                val json = res.json ?: break
                val array = json.optJSONArray("events") ?: break
                val page = ArrayList<AmEvent>(array.length())
                for (i in 0 until array.length()) {
                    val event = parseEvent(array.getJSONObject(i)) ?: continue
                    if (!known.add(event.id)) continue
                    val local = event.withLocalPhoto(app)
                    page.add(if (local.photoPath == null) fetchPhoto(local) else local)
                }
                if (page.isNotEmpty()) {
                    fresh.addAll(page)
                    val merged = RepoLogic.mergeEvents(_state.value.events, page)
                    store.eventsCache = eventsToJson(merged)
                    _state.value = derived(_state.value.copy(events = merged), merged)
                }
                // The cursor follows the rows that were actually read, so a page that comes back
                // empty still walks the feed forward instead of asking for it again.
                val nextSince = json.optLong("next_since", since)
                val nextAfter = json.optString("next_after", after)
                val moved = EventCursor.advance(cursorTs, cursorId, nextSince, nextAfter)
                cursorTs = moved.first
                cursorId = moved.second
                val advanced = nextSince > since || (nextSince == since && nextAfter != after)
                pages++
                if (!json.optBoolean("has_more", false) || !advanced) break
                since = nextSince
                after = nextAfter
            }
            if (cursorTs != store.lastEventTs || cursorId != store.lastEventId) {
                store.lastEventTs = cursorTs
                store.lastEventId = cursorId
            }

            if (store.childDeviceId == null || store.childName == null) discoverChild()
            // Battery and lock state from the relay itself, not only from the last status event:
            // once a minute is enough and costs one small signed GET.
            val now = System.currentTimeMillis()
            if (now - lastChildrenTry > 60_000L) {
                lastChildrenTry = now
                refreshChildren()
            }
            // Storage numbers move slowly (rows and photos), so five minutes is plenty.
            if (now - lastStorageTry > 300_000L) {
                lastStorageTry = now
                refreshStorage()
            }
            // A command changes state only when the phone answers, so a minute is enough — but it
            // has to be read in the background. Without this a block that failed or ran out is only
            // discovered if the parent happens to open the blocking screen.
            if (now - lastCommandsTry > 60_000L) {
                lastCommandsTry = now
                val target = selectedChild()
                if (!target.isNullOrBlank()) refreshBlockCommands(target)
            }

            if (fresh.isNotEmpty() && initialLoadDone) notifyFor(fresh)
            initialLoadDone = true
        }
    }

    /**
     * GET /v1/household is the clean way to learn the paired child. The relay may not have it
     * yet (404), and then the first event from the child is what identifies it.
     * Expected shape: {"household_id": "...", "devices": [{"id": "...", "role": "child", ...}]}.
     */
    private fun discoverChild() {
        val now = System.currentTimeMillis()
        if (now - lastHouseholdTry < 20_000L) return
        lastHouseholdTry = now
        val res = try {
            api.household()
        } catch (e: Exception) {
            return
        }
        if (!res.ok) return
        val json = res.json ?: return
        val child = childFrom(json) ?: return
        if (child.first.isBlank() || child.first == store.deviceId) return
        store.childDeviceId = child.first
        if (child.second != null) store.childName = child.second
        _state.value = _state.value.copy(childDeviceId = child.first, childName = child.second)
    }

    /** Returns (device id, name) of the paired child, whichever shape the relay answers with. */
    private fun childFrom(json: JSONObject): Pair<String, String?>? {
        json.optString("child_device_id").takeIf { it.isNotBlank() }?.let { return it to null }
        json.optJSONObject("child")?.let { child ->
            val id = child.optString("device_id").ifBlank { child.optString("id") }
            if (id.isNotBlank()) return id to child.optString("name").takeIf { n -> n.isNotBlank() }
        }
        json.optJSONArray("children")?.let { children ->
            for (i in 0 until children.length()) {
                val child = children.optJSONObject(i) ?: continue
                val id = child.optString("id").ifBlank { child.optString("device_id") }
                if (id.isNotBlank()) return id to child.optString("name").takeIf { n -> n.isNotBlank() }
            }
        }
        val devices = json.optJSONArray("devices") ?: return null
        for (i in 0 until devices.length()) {
            val device = devices.optJSONObject(i) ?: continue
            if (device.optString("role") != "child") continue
            val id = device.optString("id").ifBlank { device.optString("device_id") }
            if (id.isNotBlank()) {
                return id to device.optString("name").takeIf { n -> n.isNotBlank() }
            }
        }
        return null
    }

    private fun onPhotoFrame(meta: JSONObject, bytes: ByteArray) {
        val id = meta.optString("id").ifBlank { "photo-${System.currentTimeMillis()}" }
        val kind = meta.optString("kind", "back")
        val createdAt = meta.optLong("created_at", System.currentTimeMillis() / 1000L)
        val path = PhotoStore.save(app, id, bytes)

        val event = AmEvent(
            id = id,
            deviceId = _state.value.childDeviceId.orEmpty(),
            type = "photo",
            createdAt = createdAt,
            payload = JSONObject()
                .put("kind", kind)
                .put("bytes", bytes.size)
                .put("sha256", meta.optString("sha256"))
                .put("live", true),
            photoPath = path
        )
        val merged = (listOf(event) + _state.value.events)
            .distinctBy { it.id }
            .sortedByDescending { it.createdAt }
            .take(200)
        store.eventsCache = eventsToJson(merged)
        store.lastEventTs = maxOf(store.lastEventTs, createdAt)
        _state.value = derived(
            _state.value.copy(
                events = merged
            ),
            merged
        )
        Notifier.alert(
            app,
            "صورة جديدة",
            if (kind == "front") "سيلفي وصل من موبايل الابنة" else "صورة وصلت من موبايل الابنة",
            id.hashCode()
        )
    }

    private fun notifyFor(fresh: List<AmEvent>) {
        for (event in fresh) {
            when (event.type) {
                "alert" -> Notifier.alert(
                    app,
                    AlertLogic.title(event.payload.text("kind")),
                    alertBody(event),
                    event.id.hashCode()
                )
                "photo" -> Notifier.alert(
                    app,
                    "صورة جديدة",
                    if (event.payload.text("kind") == "front") "سيلفي وصل" else "صورة وصلت",
                    event.id.hashCode()
                )
                else -> Unit
            }
        }
    }

    /**
     * The words for one alert. The phone's own sentence wins when it sent one; the kind is the
     * fallback, and [AlertLogic] knows every kind the child can send — including the ones this
     * screen used to collapse into a single generic line.
     */
    private fun alertBody(event: AmEvent): String =
        AlertLogic.body(event.payload.text("kind"), event.payload.text("message"))

    /* ------------------------------------- children, storage, one-device delete */

    /**
     * GET /v1/children: who is in the household and what the relay last saw (battery, lock state,
     * last seen). This is the live answer; the status event in the log is only a snapshot of when
     * the child last sent one.
     */
    suspend fun refreshChildren(): Result<Unit> = withContext(Dispatchers.IO) {
        if (!store.registered || store.baseUrl.isBlank()) {
            return@withContext fail("سجل الجهاز الأول")
        }
        try {
            val res = api.children()
            if (!res.ok) return@withContext fail("قراءة الأجهزة فشلت: ${res.message()}")
            val devices = RepoLogic.parseChildren(res.json)
            val child = devices.firstOrNull { it.id != store.deviceId && (it.role == null || it.role == "child") }
            if (child != null) {
                if (store.childDeviceId != child.id) store.childDeviceId = child.id
                if (child.name != null) store.childName = child.name
            }
            // The selection follows the relay's list: the child that was selected stays selected
            // while it is still there, and the first child is chosen only when nothing valid is.
            val keep = _state.value.selectedChildId ?: store.childDeviceId
            val selected = devices.firstOrNull { it.id == keep } ?: devices.firstOrNull()
            if (selected != null) {
                if (store.childDeviceId != selected.id) store.childDeviceId = selected.id
                if (selected.name != null) store.childName = selected.name
            }
            rememberNames(devices.map { it.id to (it.name ?: it.id.take(6)) })
            _state.value = _state.value.copy(
                children = devices,
                selectedChildId = selected?.id,
                childDeviceId = selected?.id,
                childName = selected?.name ?: store.childName
            )
            Result.success(Unit)
        } catch (e: Exception) {
            fail("قراءة الأجهزة فشلت: ${e.message}")
        }
    }

    /**
     * Brings the profile pictures up to date. Each device's picture is downloaded only when its
     * hash differs from what is already on the phone, so a refresh with nothing changed costs
     * nothing. The screens draw whatever ends up in [RepoState.avatars].
     */
    suspend fun refreshAvatars(): Result<Unit> = withContext(Dispatchers.IO) {
        if (store.baseUrl.isBlank()) return@withContext Result.success(Unit)
        try {
            val devices = _state.value.children
            val keep = LinkedHashSet<String>()
            val paths = LinkedHashMap<String, String>(_state.value.avatars)
            for (device in devices) {
                val hash = device.avatarHash ?: continue
                keep.add(hash)
                val cached = AvatarStore.saved(app, hash)
                if (cached != null) {
                    paths[device.id] = cached.absolutePath
                    continue
                }
                val got = api.avatarBytes(device.id)
                val bytes = got.bytes ?: continue
                val saved = AvatarStore.save(app, hash, bytes) ?: continue
                paths[device.id] = saved.absolutePath
            }
            // A picture nobody shows any more is deleted: a child who changes their face ten times
            // must not leave ten copies on the phone.
            for ((id, path) in paths.toList()) {
                val hash = java.io.File(path).name.removeSuffix(".jpg")
                if (hash !in keep) paths.remove(id)
            }
            AvatarStore.prune(app, keep)
            _state.value = _state.value.copy(avatars = paths)
            Result.success(Unit)
        } catch (e: Exception) {
            fail("قراءة الصور فشلت: ${e.message}")
        }
    }

    /**
     * Sets a profile picture. A blank target is the parent's own; a child's id is that child's.
     * The bytes are already downscaled to 512 and under 150 KB by the caller; the relay checks the
     * size and the JPEG header again, and a refusal is reported, never swallowed.
     */
    suspend fun setAvatar(jpeg: ByteArray, target: String? = null): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (store.baseUrl.isBlank()) return@withContext fail("مفيش رابط خادم محفوظ")
            if (jpeg.isEmpty()) return@withContext fail("الصورة فاضية")
            if (AvatarLogic.tooLarge(jpeg.size)) return@withContext fail("الصورة كبيرة — الحد ١٥٠ ك.ب")
            try {
                val res = api.putAvatar(jpeg, target)
                if (!res.ok) return@withContext fail("رفع الصورة فشل: ${res.message()}")
                val id = target?.takeIf { it.isNotBlank() } ?: store.deviceId
                val hash = res.json?.optString("hash").orEmpty().ifBlank { null }
                val saved = AvatarStore.save(app, hash, jpeg)
                if (saved != null) {
                    _state.value = _state.value.copy(
                        avatars = _state.value.avatars + (id to saved.absolutePath)
                    )
                }
                // The list now carries the new hash, so the next refresh knows there is nothing
                // to download for this device.
                refreshChildren()
                Result.success(Unit)
            } catch (e: Exception) {
                fail("رفع الصورة فشل: ${e.message}")
            }
        }

    /**
     * GET /v1/apps for the selected child: the apps that child's phone reported. Nothing is invented
     * when the list is empty — the screen says the phone has not uploaded one yet.
     */
    suspend fun refreshApps(deviceId: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (deviceId.isBlank()) return@withContext fail("مفيش جهاز طفل محدد")
        if (store.baseUrl.isBlank()) return@withContext fail("مفيش رابط خادم محفوظ")
        try {
            val res = api.apps(deviceId)
            if (!res.ok) return@withContext fail("قراءة تطبيقات الموبايل فشلت: ${res.message()}")
            val apps = BlockLogic.parseApps(res.json)
            val at = res.json?.optLong("updated_at", 0L) ?: 0L
            val selected = deviceId == selectedChild()
            _state.value = _state.value.copy(
                appsByChild = _state.value.appsByChild + (deviceId to apps),
                appsAtByChild = _state.value.appsAtByChild + (deviceId to at),
                apps = if (selected) apps else _state.value.apps,
                appsAt = if (selected) at else _state.value.appsAt
            )
            Result.success(Unit)
        } catch (e: Exception) {
            fail("قراءة تطبيقات الموبايل فشلت: ${e.message}")
        }
    }

    /** GET /v1/commands for the selected child, so the screen knows what is blocked right now. */
    suspend fun refreshBlockCommands(deviceId: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (deviceId.isBlank()) return@withContext fail("مفيش جهاز طفل محدد")
        if (store.baseUrl.isBlank()) return@withContext fail("مفيش رابط خادم محفوظ")
        try {
            val res = api.commands(deviceId)
            if (!res.ok) return@withContext fail("قراءة أوامر الحجب فشلت: ${res.message()}")
            val commands = BlockLogic.parseCommands(res.json)
            val selected = deviceId == selectedChild()
            _state.value = _state.value.copy(
                blockCommandsByChild = _state.value.blockCommandsByChild + (deviceId to commands),
                blockCommands = if (selected) commands else _state.value.blockCommands
            )
            announceCommandChanges(commands, deviceId)
            Result.success(Unit)
        } catch (e: Exception) {
            fail("قراءة أوامر الحجب فشلت: ${e.message}")
        }
    }

    /**
     * Tells the parent what happened to a command since the last poll: the phone received it, it is
     * in force, it failed, or its time ran out. The first look after a start only records where
     * everything stands — opening the app must not replay the family's whole history as alarms.
     *
     * A derived `expired` (the relay answers it on read without writing the row) still shows up here
     * because the comparison is against the state the app last saw, not against a server timestamp.
     */
    private fun announceCommandChanges(commands: List<BlockCommand>, childId: String) {
        val previous = BlockLogic.parseStates(store.commandStates)
        val first = !commandsLoaded
        commandsLoaded = true
        store.commandStates = BlockLogic.statesJson(BlockLogic.snapshot(commands))
        if (first || previous.isEmpty()) return
        val childName = nameOf(childId)
        for (cmd in BlockLogic.transitions(previous, commands)) {
            val notice = BlockLogic.notice(cmd, childName) ?: continue
            Notifier.alert(app, notice.title, notice.text, notice.tag)
        }
    }

    /**
     * Blocks one app for a duration. A null [minutes] means "until the parent lifts it", which is the
     * only case the phone cannot end by itself, so the screen always offers the unblock for it.
     */
    suspend fun blockApp(deviceId: String, packageName: String, minutes: Int?): Result<Unit> = withContext(Dispatchers.IO) {
        val child = deviceId
        if (child.isBlank()) return@withContext fail("مفيش جهاز طفل محدد")
        try {
            val until = BlockLogic.untilFor(minutes, System.currentTimeMillis())
            val res = api.blockCommand(BlockLogic.blockBody(child, packageName, until))
            if (!res.ok) return@withContext fail(blockError(res))
            refreshBlockCommands(child)
            Result.success(Unit)
        } catch (e: Exception) {
            fail("إرسال أمر الحجب فشل: ${e.message}")
        }
    }

    /** Lifts a block now. The relay cancels a pending block for the same app before it is delivered. */
    suspend fun unblockApp(deviceId: String, packageName: String): Result<Unit> = withContext(Dispatchers.IO) {
        val child = deviceId
        if (child.isBlank()) return@withContext fail("مفيش جهاز طفل محدد")
        try {
            val res = api.blockCommand(BlockLogic.unblockBody(child, packageName))
            if (!res.ok) return@withContext fail(blockError(res))
            refreshBlockCommands(child)
            Result.success(Unit)
        } catch (e: Exception) {
            fail("إلغاء الحجب فشل: ${e.message}")
        }
    }

    /** The relay's refusal, said in a way the parent can act on. */
    private fun blockError(res: AmaanApi.Res): String {
        val reason = res.json?.optString("error").orEmpty()
        val detail = BlockLogic.reasonLabel(reason)
        return if (detail == reason) "أمر الحجب اترفض: ${res.message()}" else "أمر الحجب اترفض: $detail"
    }

    /**
     * GET /v1/protection: the protection state of every child, and the changes the relay recorded.
     *
     * The relay decides the state; this only stores the answer and turns each *new* change into one
     * notification. A poll that changes nothing notifies nothing, which is what keeps a 12-second
     * refresh from becoming a 12-second alarm.
     */
    suspend fun refreshProtection(): Result<Unit> = withContext(Dispatchers.IO) {
        if (!store.registered || store.baseUrl.isBlank()) {
            return@withContext fail("سجل الجهاز الأول")
        }
        try {
            val res = api.protection()
            if (!res.ok) return@withContext fail("قراءة حالة الحماية فشلت: ${res.message()}")
            val now = System.currentTimeMillis()
            val protection = ProtectionLogic.parse(res.json, now)
            _state.value = _state.value.copy(protection = protection)
            rememberNames(protection.children.map { it.deviceId to it.name })
            announceRelinkClaims(protection)

            // The relay keeps up to 50 historical transitions. On the first sync they are history,
            // not news: the parent must not be woken for a change that happened before this phone
            // ever asked.
            if (!store.protectionAlertsInitialized) {
                store.protectionNotifiedAt = protection.alerts.maxOfOrNull { it.ts } ?: 0L
                store.protectionAlertsInitialized = true
            }
            val fresh = ProtectionLogic.newAlerts(protection.alerts, store.protectionNotifiedAt)
            for (alert in fresh) {
                val title = ProtectionLogic.alertTitle(alert) ?: continue
                val text = ProtectionLogic.alertText(alert, nameOf(alert.deviceId)) ?: continue
                Notifier.alert(app, title, text, alert.id.hashCode())
            }
            if (fresh.isNotEmpty()) {
                store.protectionNotifiedAt = fresh.maxOf { it.ts }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            fail("قراءة حالة الحماية فشلت: ${e.message}")
        }
    }

    /**
     * A device that claimed a relink code with a different key is parked until the parent decides.
     * That claim is the one relink moment worth a notification: the parent asked for the relink, but
     * nothing moves again until they answer, and the code alone does not tell them it happened.
     */
    private fun announceRelinkClaims(protection: Protection) {
        for (child in protection.children) {
            val relink = child.relink ?: continue
            if (!relink.awaitingDecision) continue
            if (store.relinkNotifiedId == relink.id) continue
            store.relinkNotifiedId = relink.id
            Notifier.alert(
                app,
                "جهاز بيطلب ياخد مكان ${child.name}",
                "${relink.newDeviceName ?: "جهاز جديد"} حاول يتربط مكان ${child.name}. افتح شاشة الحماية وقرارك.",
                relink.id.hashCode()
            )
        }
    }

    /**
     * Keeps every device name the app has seen. A device that leaves the household — replaced by a
     * relink, revoked, or deleted — stops appearing in `/v1/children`, but its rows stay in the log;
     * without this they would show a shortened id instead of the child's name.
     */
    private fun rememberNames(pairs: List<Pair<String, String>>) {
        if (pairs.isEmpty()) return
        val known = namesFrom(store.knownNames)
        var changed = false
        for ((id, name) in pairs) {
            if (id.isBlank() || name.isBlank()) continue
            if (known[id] == name) continue
            known[id] = name
            changed = true
        }
        if (!changed) return
        // Twenty devices is more than one family replaces, and it keeps the stored map small.
        val capped = known.entries.toList().takeLast(20).associate { it.key to it.value }
        store.knownNames = namesJson(capped)
        _state.value = _state.value.copy(knownNames = capped)
    }

    private fun namesFrom(json: String?): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        if (json.isNullOrBlank()) return out
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return out
        for (key in obj.keys()) {
            val name = obj.optString(key)
            if (name.isNotBlank()) out[key] = name
        }
        return out
    }

    private fun namesJson(names: Map<String, String>): String {
        val obj = JSONObject()
        for ((id, name) in names) obj.put(id, name)
        return obj.toString()
    }

    /* --------------------------------------------------------------------- relink */

    /**
     * Starts a relink for one child. The relay answers with the single-use code the parent reads out
     * and when it stops working; a 409 means a request is already open and carries that request's
     * code, which is the same thing the screen needs.
     */
    suspend fun requestRelink(deviceId: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (store.baseUrl.isBlank()) return@withContext fail("مفيش رابط خادم محفوظ")
        try {
            val res = api.relinkRequest(deviceId)
            val code = res.json?.optString("code")?.takeIf { it.isNotBlank() }
            if (!res.ok && code == null) return@withContext fail("طلب إعادة الربط فشل: ${res.message()}")
            _state.value = _state.value.copy(
                relinkCode = code,
                relinkDeviceId = deviceId,
                relinkExpiresAt = res.json?.optLong("expires_at", 0L) ?: 0L
            )
            refreshProtection()
            Result.success(Unit)
        } catch (e: Exception) {
            fail("طلب إعادة الربط فشل: ${e.message}")
        }
    }

    /** Drops the request and its code, and the device goes back to the state it was really in. */
    suspend fun cancelRelink(deviceId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val res = api.relinkCancel(deviceId)
            if (!res.ok) return@withContext fail("إلغاء إعادة الربط فشل: ${res.message()}")
            clearRelinkCode(deviceId)
            refreshProtection()
            Result.success(Unit)
        } catch (e: Exception) {
            fail("إلغاء إعادة الربط فشل: ${e.message}")
        }
    }

    /** Accepts the parked device: it takes the old device's place and name. */
    suspend fun approveRelink(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val res = api.relinkApprove(id)
            if (!res.ok) return@withContext fail("الموافقة فشلت: ${res.message()}")
            _state.value = _state.value.copy(relinkCode = null, relinkDeviceId = null, relinkExpiresAt = 0L)
            refreshProtection()
            refreshChildren()
            Result.success(Unit)
        } catch (e: Exception) {
            fail("الموافقة فشلت: ${e.message}")
        }
    }

    /** Refuses it: the relay deletes everything that device uploaded, and nothing takes the place. */
    suspend fun rejectRelink(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val res = api.relinkReject(id)
            if (!res.ok) return@withContext fail("الرفض فشل: ${res.message()}")
            _state.value = _state.value.copy(relinkCode = null, relinkDeviceId = null, relinkExpiresAt = 0L)
            refreshProtection()
            Result.success(Unit)
        } catch (e: Exception) {
            fail("الرفض فشل: ${e.message}")
        }
    }

    private fun clearRelinkCode(deviceId: String) {
        if (_state.value.relinkDeviceId != deviceId) return
        _state.value = _state.value.copy(relinkCode = null, relinkDeviceId = null, relinkExpiresAt = 0L)
    }

    /** A child's name from the household list, so a notification never says "جهاز". */
    private fun nameOf(deviceId: String): String =
        _state.value.children.firstOrNull { it.id == deviceId }?.name
            ?: ChildViews.shortName(deviceId)

    /** GET /v1/storage: how much this household is using on the relay. */
    suspend fun refreshStorage(): Result<Unit> = withContext(Dispatchers.IO) {
        if (!store.registered || store.baseUrl.isBlank()) {
            return@withContext fail("سجل الجهاز الأول")
        }
        try {
            val res = api.storage()
            if (!res.ok) return@withContext fail("قراءة التخزين فشلت: ${res.message()}")
            val storage = RepoLogic.parseStorage(res.json)
                ?: return@withContext fail("الخادم مرجعش أرقام تخزين")
            _state.value = _state.value.copy(storage = storage)
            Result.success(Unit)
        } catch (e: Exception) {
            fail("قراءة التخزين فشلت: ${e.message}")
        }
    }

    /**
     * DELETE /v1/device: removes one device and leaves the household standing. Deleting the child
     * is the same as unpairing it (its photos must not stay on this phone); deleting this device
     * ends the session and goes back to setup.
     */
    suspend fun deleteDevice(deviceId: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (deviceId.isBlank()) return@withContext fail("مفيش جهاز محدد")
        if (!store.registered) return@withContext fail("سجل الجهاز الأول")
        try {
            val res = api.deleteDevice(deviceId)
            if (!res.ok) return@withContext fail("حذف الجهاز فشل: ${res.message()}")
            val remaining = _state.value.children.filterNot { it.id == deviceId }
            when (deviceId) {
                store.deviceId -> {
                    stopSync()
                    store.wipeRegistration()
                    PhotoStore.clear(app)
                    AvatarStore.clear(app)
                    _state.value = RepoState(
                        baseUrl = store.baseUrl,
                        deviceName = store.deviceName,
                        styleUrl = store.styleUrl,
                        serviceEnabled = store.serviceEnabled,
                        message = "الجهاز ده اتحذف من الخادم. سجّل من جديد."
                    )
                }
                store.childDeviceId -> {
                    store.clearPairing()
                    PhotoStore.clear(app)
                    AvatarStore.clear(app)
                    _state.value = _state.value.copy(
                        children = remaining,
                        childDeviceId = null,
                        pairCode = null,
                        events = emptyList(),
                        message = "اتحذف جهاز الابنة وبياناته."
                    )
                }
                else -> _state.value = _state.value.copy(
                    children = remaining,
                    message = "اتحذف الجهاز."
                )
            }
            Result.success(Unit)
        } catch (e: Exception) {
            fail("حذف الجهاز فشل: ${e.message}")
        }
    }

    /* ------------------------------------------------------- child selection */

    /**
     * Picks the child every card, command and photo on the screen belongs to. It is persisted, so a
     * restart comes back to the same child instead of quietly switching to another one.
     */
    fun selectChild(deviceId: String) {
        if (deviceId.isBlank()) return
        store.childDeviceId = deviceId
        val child = _state.value.children.firstOrNull { it.id == deviceId }
        if (child?.name != null) store.childName = child.name
        val zone = _state.value.zones[deviceId]
        _state.value = _state.value.copy(
            selectedChildId = deviceId,
            childDeviceId = deviceId,
            childName = child?.name ?: _state.value.childName,
            // The single slots below are a projection of this one child, filled from her own keys.
            apps = _state.value.appsByChild[deviceId].orEmpty(),
            appsAt = _state.value.appsAtByChild[deviceId] ?: 0L,
            blockCommands = _state.value.blockCommandsByChild[deviceId].orEmpty(),
            zoneLat = zone?.lat,
            zoneLon = zone?.lon,
            zoneRadiusM = zone?.radiusM ?: 300
        )
    }

    /**
     * Unpairs ONE child: the relay revokes that device, and only that child's events and saved
     * photos are removed here. The other children keep their data, and if the removed child was
     * the selected one the screen moves to another child instead of going blank.
     */
    suspend fun unpairChild(deviceId: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (deviceId.isBlank()) return@withContext fail("مفيش جهاز محدد")
        try {
            val res = api.revoke(deviceId)
            if (!res.ok) return@withContext fail("إلغاء ربط الجهاز فشل: ${res.message()}")
            forgetChild(deviceId)
            _state.value = _state.value.copy(message = "تم إلغاء ربط الجهاز.")
            Result.success(Unit)
        } catch (e: Exception) {
            fail("إلغاء ربط الجهاز فشل: ${e.message}")
        }
    }

    /** Removes one child's events, photos and settings, and never touches the others. */
    private fun forgetChild(deviceId: String) {
        val gone = _state.value.events.filter { it.deviceId == deviceId }
        gone.forEach { PhotoStore.delete(it.photoPath) }
        val kept = _state.value.events.filterNot { it.deviceId == deviceId }
        store.eventsCache = eventsToJson(kept)
        store.lastEventTs = kept.maxOfOrNull { it.createdAt } ?: 0L
        val remaining = _state.value.children.filterNot { it.id == deviceId }
        val next = if (_state.value.selectedChildId == deviceId) remaining.firstOrNull()?.id else _state.value.selectedChildId
        if (store.childDeviceId == deviceId) store.childDeviceId = next
        if (next != null && next != store.childDeviceId) store.childDeviceId = next
        _state.value = derived(
            _state.value.copy(
                events = kept,
                children = remaining,
                selectedChildId = next,
                childDeviceId = next,
                childName = remaining.firstOrNull { it.id == next }?.name,
                pairCode = null
            ),
            kept
        )
    }

    /* ------------------------------------------------------------- internals */

    /** The last attempt to read /v1/events worked. This is what the connection dot shows. */
    private fun recordSyncSuccess() {
        val now = System.currentTimeMillis()
        val health = _state.value.sync.success(now)
        _state.value = _state.value.copy(sync = health, socketConnected = true)
    }

    /** The last attempt failed; the reason is kept so the screen can say what actually happened. */
    private fun recordSyncFailure(reason: String) {
        val now = System.currentTimeMillis()
        val health = _state.value.sync.failure(now, reason)
        _state.value = _state.value.copy(sync = health, socketConnected = false)
    }


    private fun derived(base: RepoState, events: List<AmEvent>): RepoState {
        // Nothing per-child is written here: every child's battery, location and photo live in her
        // own ChildView, built from her own events. One slot filled from "the newest event of any
        // child" is exactly how one child's data ends up under another child's name.
        val child = events.firstOrNull { it.deviceId.isNotBlank() && it.deviceId != store.deviceId }?.deviceId
        if (child != null && store.childDeviceId == null) store.childDeviceId = child
        return base.copy(childDeviceId = store.childDeviceId)
    }

    /**
     * 403 means the device was revoked. 401 means the relay does not know this device at all — which
     * is what happens after the household is deleted from the relay. Both end the same way for the
     * user: the registration is gone and the app goes back to setup. A 401 is not a network error.
     */
    private fun authProblem(code: Int, message: String) {
        if (code == 401 || code == 403) {
            store.wipeRegistration()
            stopSync()
            PhotoStore.clear(app)
            AvatarStore.clear(app)
            _state.value = _state.value.copy(
                registered = false,
                childDeviceId = null,
                events = emptyList(),
                error = if (code == 403) {
                    "الجهاز ده ملغي على الخادم. سجّل من جديد."
                } else {
                    "الخادم مش عارف الجهاز ده — غالبًا اتمسح من السيرفر. سجّل من جديد."
                }
            )
        } else {
            _state.value = _state.value.copy(
                error = "مشكلة في الخادم (${message.ifBlank { code.toString() }})."
            )
        }
    }

    private fun onSelfRevoked() {
        stopSync()
        store.wipeRegistration()
        _state.value = _state.value.copy(
            registered = false,
            childDeviceId = null,
            pairCode = null,
            events = emptyList(),
            socketConnected = false,
            error = "الجهاز ده اتلغى من الطرف التاني. سجّل من جديد."
        )
    }

    private fun busy(value: Boolean) {
        _state.value = _state.value.copy(busy = value)
    }

    private fun fail(message: String): Result<Unit> {
        _state.value = _state.value.copy(error = message)
        return Result.failure(IllegalStateException(message))
    }

    private fun failResult(message: String): Result<String> {
        _state.value = _state.value.copy(error = message)
        return Result.failure(IllegalStateException(message))
    }

    private fun loadCachedEvents(): List<AmEvent> {
        val raw = store.eventsCache ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                parseEvent(array.getJSONObject(i))?.withLocalPhoto(app)
            }.sortedByDescending { it.createdAt }
        }.getOrDefault(emptyList())
    }

    private fun eventsToJson(events: List<AmEvent>): String {
        val array = JSONArray()
        events.forEach { event ->
            array.put(
                JSONObject()
                    .put("id", event.id)
                    .put("device_id", event.deviceId)
                    .put("type", event.type)
                    .put("created_at", event.createdAt)
                    .put("payload", event.payload ?: JSONObject.NULL)
            )
        }
        return array.toString()
    }

    /** The socket used to push the bytes; now the parent pulls them by event id and stores them. */
    private fun fetchPhoto(event: AmEvent): AmEvent {
        if (event.type != "photo") return event
        val photo = try {
            api.photoBytes(event.id)
        } catch (e: Exception) {
            return event
        }
        if (photo.code == 401 || photo.code == 403) {
            // The relay does not know this device any more. Every other route would answer the same,
            // so end the session here instead of leaving the app half working with no explanation.
            authProblem(photo.code, "photo ${photo.code}")
            return event
        }
        val bytes = photo.bytes ?: return event
        val path = PhotoStore.save(app, event.id, bytes) ?: return event
        return event.copy(photoPath = path)
    }

    /**
     * Points the event at the photo that is already on this phone. It asks [PhotoStore] for the
     * path instead of building one: the save side and this lookup used to disagree (filesDir vs
     * cacheDir), so every saved photo disappeared from the log after a restart.
     */
    private fun AmEvent.withLocalPhoto(context: Context): AmEvent {
        if (type != "photo") return this
        val file = PhotoStore.saved(context, id) ?: return this
        return copy(photoPath = file.absolutePath)
    }

    companion object {
        /** Protection is a small signed GET; a minute is often enough and never hides a real change. */
        private const val PROTECTION_POLL_MS = 60_000L

        /**
         * How many pages one poll reads before it stops and leaves the rest to the next poll. The
         * cursor has already moved past everything read, so a large backlog drains over a few polls
         * instead of one request holding the phone awake for minutes.
         */
        private const val MAX_EVENT_PAGES = 25

        @Volatile
        private var instance: ParentRepository? = null

        fun get(context: Context): ParentRepository =
            instance ?: synchronized(this) {
                instance ?: ParentRepository(context.applicationContext).also { instance = it }
            }
    }
}
