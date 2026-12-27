package com.amaan.parent.data

/**
 * The arithmetic behind profile pictures, kept out of the Android classes so it can be tested
 * without a phone.
 *
 * Two rules matter here. A picture is shrunk to fit 512x512 but never stretched up: blowing a small
 * photo up to 512 makes it blurry and only costs bytes. And a picture is only fetched when the hash
 * the relay reports differs from the one already on the phone, which is what stops the app from
 * downloading the same face on every refresh.
 */
object AvatarLogic {

    /** Longest edge the relay expects; the app downscales to this before uploading. */
    const val MAX_EDGE = 512

    /** The relay's hard ceiling for one picture. */
    const val MAX_BYTES = 150 * 1024

    /** JPEG quality used when re-encoding. 85 keeps a face clean at 512 without the file growing. */
    const val QUALITY = 85

    /**
     * The size a picture should be drawn at, keeping its shape. A picture already inside the limit
     * keeps its own size, so a small picture is never enlarged.
     */
    fun fit(width: Int, height: Int, maxEdge: Int = MAX_EDGE): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return 0 to 0
        val longest = maxOf(width, height)
        if (longest <= maxEdge) return width to height
        val scale = maxEdge.toDouble() / longest
        val w = Math.round(width * scale).toInt().coerceAtLeast(1)
        val h = Math.round(height * scale).toInt().coerceAtLeast(1)
        return w to h
    }

    /**
     * The file name a picture is cached under. The relay's hash is hex, so it is safe as a name;
     * anything else is refused rather than turned into a path.
     */
    fun cacheName(hash: String?): String? {
        val clean = hash?.trim().orEmpty()
        if (clean.length < 8 || clean.length > 64) return null
        if (!clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return clean.lowercase() + ".jpg"
    }

    /**
     * Whether this picture has to be downloaded. No hash from the relay means the device has no
     * picture at all; the same hash as the phone means what is already there is current.
     */
    fun needsFetch(remoteHash: String?, localHash: String?): Boolean {
        val remote = remoteHash?.trim().orEmpty()
        if (remote.isEmpty()) return false
        return !remote.equals(localHash?.trim().orEmpty(), ignoreCase = true)
    }

    /** True when the relay would refuse these bytes, so the app can say so before sending. */
    fun tooLarge(bytes: Int): Boolean = bytes > MAX_BYTES
}
