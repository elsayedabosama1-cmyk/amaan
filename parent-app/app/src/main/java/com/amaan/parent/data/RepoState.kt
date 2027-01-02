package com.amaan.parent.data

/** One child's safe zone: the circle the parent drew for that device alone. */
data class ChildZone(val lat: Double, val lon: Double, val radiusM: Int)

/** Everything the screens render. One source of truth for the app. */
data class RepoState(
    val baseUrl: String = "",
    val registered: Boolean = false,
    val deviceName: String = "أب",
    val deviceId: String = "",
    val childDeviceId: String? = null,
    val childName: String? = null,
    val pairCode: String? = null,
    val pairExpiresAt: Long = 0L,
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    /**
     * Kept for the screens that still read it, but it no longer describes a socket: the parent app
     * polls, so this is "the last sync to the relay worked". The real state is [sync].
     */
    val socketConnected: Boolean = false,
    val sync: SyncHealth = SyncHealth(),
    val children: List<RepoLogic.Child> = emptyList(),
    /**
     * Cached profile picture per device id, as a local file path. Filled by the repository from the
     * avatar cache, never fetched by the screens themselves.
     */
    val avatars: Map<String, String> = emptyMap(),
    /** Which child every card, command and photo on the screen belongs to. */
    val selectedChildId: String? = null,
    /** The protection state of every child, as the relay last reported it. Empty until it arrives. */
    val protection: Protection = Protection.EMPTY,
    /** The apps the selected child reported, and when it last reported them. */
    val apps: List<AppEntry> = emptyList(),
    val appsAt: Long = 0L,
    /** Block and unblock commands for the selected child, newest first. */
    val blockCommands: List<BlockCommand> = emptyList(),
    /** Names of devices that have left the household, so their old log rows keep a name. */
    val knownNames: Map<String, String> = emptyMap(),
    /** The code the parent reads out to link a device again, and the child it belongs to. */
    val relinkCode: String? = null,
    val relinkDeviceId: String? = null,
    val relinkExpiresAt: Long = 0L,
    val storage: RepoLogic.Storage? = null,
    /**
     * Per-child data, keyed by the child's device id. Nothing here is ever read across children:
     * every command and every cached answer names the child it belongs to.
     */
    val appsByChild: Map<String, List<AppEntry>> = emptyMap(),
    val appsAtByChild: Map<String, Long> = emptyMap(),
    val blockCommandsByChild: Map<String, List<BlockCommand>> = emptyMap(),
    val zones: Map<String, ChildZone> = emptyMap(),
    val zoneLat: Double? = null,
    val zoneLon: Double? = null,
    val zoneRadiusM: Int = 300,
    val events: List<AmEvent> = emptyList(),
    val styleUrl: String = Store.DEFAULT_STYLE,
    val serviceEnabled: Boolean = true
) {
    val paired: Boolean get() = childDeviceId != null

    fun zoneFor(childId: String?): ChildZone? = childId?.let { zones[it] }

    fun appsFor(childId: String?): List<AppEntry> = childId?.let { appsByChild[it] }.orEmpty()

    fun blockCommandsFor(childId: String?): List<BlockCommand> =
        childId?.let { blockCommandsByChild[it] }.orEmpty()
}
