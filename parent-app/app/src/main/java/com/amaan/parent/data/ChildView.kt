package com.amaan.parent.data

/**
 * Everything the home screen shows about one child, computed from the household's single event
 * list. The relay answers /v1/events for the whole household and puts `device_id` on every row, so
 * the app has to split that stream per child itself. Doing it here, as a pure function, means the
 * screen can never mix two children's battery, location or photo — the mistake that would be worst
 * to make in a safety app.
 */
data class ChildView(
    val id: String,
    val name: String,
    val battery: Int?,
    val locked: Boolean?,
    val online: Boolean?,
    val lastSeenAt: Long,
    val location: GeoPoint?,
    val locationAt: Long,
    val lastPhotoPath: String?,
    val lastPhotoAt: Long,
    val events: List<AmEvent>,
    val alertCount: Int,
    /** The child's key fingerprint as her phone last reported it, or null before the first report. */
    val fingerprint: String? = null
) {
    /** True once anything has actually arrived from this child; before that the screen says so. */
    val hasData: Boolean get() = lastSeenAt > 0L || events.isNotEmpty()
}

object ChildViews {

    /**
     * One row per child: the devices the relay listed, plus any device that has already sent an
     * event (so a child shows up the moment it posts, even before /v1/children answers). The
     * parent's own device is never a child.
     */
    fun all(
        children: List<RepoLogic.Child>,
        events: List<AmEvent>,
        selfDeviceId: String
    ): List<ChildView> {
        val ids = LinkedHashMap<String, RepoLogic.Child?>()
        for (child in children) {
            if (child.id.isBlank() || child.id == selfDeviceId) continue
            ids[child.id] = child
        }
        for (event in events) {
            val id = event.deviceId
            if (id.isBlank() || id == selfDeviceId || ids.containsKey(id)) continue
            ids[id] = null
        }
        return ids.map { (id, child) -> of(id, child, events) }
    }

    fun of(id: String, child: RepoLogic.Child?, events: List<AmEvent>): ChildView {
        val mine = events.filter { it.deviceId == id }.sortedByDescending { it.createdAt }
        val location = mine.firstOrNull { it.type == "location" }
        val status = mine.firstOrNull { it.type == "status" }
        val photo = mine.firstOrNull { it.type == "photo" && it.photoPath != null }
        val lat = location?.payload.num("lat")
        val lon = location?.payload.num("lon")
        val newest = mine.firstOrNull()?.createdAt ?: 0L
        return ChildView(
            id = id,
            name = child?.name ?: shortName(id),
            // The relay's own status row wins; the last status event is the fallback.
            battery = child?.battery ?: status?.payload.int("battery"),
            locked = child?.locked ?: status?.payload.bool("locked"),
            online = child?.online,
            lastSeenAt = maxOf(child?.lastSeenAt ?: 0L, newest, status?.createdAt ?: 0L),
            location = if (lat != null && lon != null) GeoPoint(lat, lon) else null,
            locationAt = location?.createdAt ?: 0L,
            lastPhotoPath = photo?.photoPath,
            lastPhotoAt = photo?.createdAt ?: 0L,
            events = mine,
            alertCount = mine.count { it.type == "alert" },
            fingerprint = mine.firstOrNull { it.type == "status" && !it.payload.text("fp").isNullOrBlank() }
                ?.payload?.text("fp")
        )
    }

    /**
     * How long a device may stay silent and still count as connected.
     *
     * The child app beacons every 30 minutes (`beaconMinutes` in the child's Settings), so one
     * missed round must not turn a child's card red. This is the same 90-minute window the relay
     * uses before it stops calling a device "protected", so the card and the protection section
     * can never contradict each other.
     */
    const val CONNECTED_WINDOW_MS = 90 * 60 * 1000L

    /**
     * True only when the device is reachable now.
     *
     * The rule this replaces was `lastSeenAt > 0`, which showed "متصل" for a phone that had not
     * been heard from in days: it answered "did this device ever report", not "is it connected".
     * A device that has never reported is not connected either, and one that missed a beacon or two
     * still is. The relay's own `online` flag wins when it says true, so the day the relay starts
     * computing it the app follows it without another change here.
     *
     * [nowMs] is in the same unit as [ChildView.lastSeenAt]: seconds.
     */
    fun connected(child: ChildView, nowMs: Long): Boolean {
        if (child.online == true) return true
        if (child.lastSeenAt <= 0L) return false
        return nowMs - child.lastSeenAt <= CONNECTED_WINDOW_MS / 1000L
    }

    /** A name for a device the relay has not named yet: the start of its id, never an invented name. */
    fun shortName(id: String): String = "جهاز ${id.take(6)}"
}
