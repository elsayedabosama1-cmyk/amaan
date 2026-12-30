package com.amaan.app

/**
 * The single owner of the camera on this phone.
 *
 * Every camera use (a one-shot capture or a live stream) goes through this object, so two things
 * can never happen at once: a capture and a stream fighting over the same provider, and a second
 * capture binding while the previous one is still releasing. That double-bind is what made the
 * camera fail intermittently and leave the foreground service stuck on the camera type.
 *
 * The states are explicit so the phone and the parent can both see what the camera is doing:
 *
 *   IDLE -> INITIALIZING -> CAPTURING -> RELEASING -> IDLE
 *   IDLE -> INITIALIZING -> STREAMING -> STOPPING -> RELEASING -> IDLE
 *   any  -> ERROR -> RELEASING -> IDLE
 *
 * Nothing here touches Android: the hardware work lives behind [Binding], which the app fills with
 * CameraX. That keeps the whole state machine testable on a plain JVM, which is where its bugs
 * actually live.
 */
class CameraOwner(
    private val binding: Binding,
    private val log: (String) -> Unit = {}
) {

    /** The hardware side. Returns false / null and sets [Binding.lastError] when it fails. */
    interface Binding {
        val lastError: String
        fun open(front: Boolean): Boolean
        fun capture(): String?
        fun close()
    }

    enum class State {
        IDLE,
        INITIALIZING,
        CAPTURING,
        STREAMING,
        STOPPING,
        RELEASING,
        ERROR
    }

    /** What asked for the camera. Kept so the status line can name it. */
    enum class Kind { CAPTURE, STREAM }

    @Volatile
    var state: State = State.IDLE
        private set

    @Volatile
    var kind: Kind? = null
        private set

    @Volatile
    var lastError: String = ""
        private set

    /** A short line the settings screen shows and the parent gets as an event. */
    fun statusLine(): String = when (state) {
        State.IDLE -> "الكاميرا فاضية"
        State.INITIALIZING -> "بجهّز الكاميرا"
        State.CAPTURING -> "بصوّر صورة"
        State.STREAMING -> "بث الكاميرا شغال"
        State.STOPPING -> "بوقف البث"
        State.RELEASING -> "بفك الكاميرا"
        State.ERROR -> "خطأ في الكاميرا: ${lastError.ifBlank { "سبب غير معروف" }}"
    }

    /**
     * Takes the camera for one photo. Refused (with a readable reason) while anything else holds
     * it: a stream must be stopped first, and a second capture is never started on top of one that
     * is still releasing.
     */
    fun beginCapture(front: Boolean): Boolean {
        if (state != State.IDLE) {
            lastError = busyReason(Kind.CAPTURE)
            log("capture refused: $lastError")
            return false
        }
        kind = Kind.CAPTURE
        state = State.INITIALIZING
        log("capture: initializing")
        if (!binding.open(front)) return fail("فتح الكاميرا فشل: ${binding.lastError.ifBlank { "سبب غير معروف" }}")
        state = State.CAPTURING
        log("capture: capturing")
        return true
    }

    /** The photo is done (saved or failed). Either way the camera goes back to nobody. */
    fun endCapture(path: String?): String? {
        if (kind != Kind.CAPTURE) return path
        val result = path ?: run {
            lastError = binding.lastError.ifBlank { "التقاط الصورة فشل" }
            null
        }
        release()
        return result
    }

    /** Takes the camera for a stream. One stream at a time, same rules as a capture. */
    fun beginStream(front: Boolean): Boolean {
        if (state != State.IDLE) {
            lastError = busyReason(Kind.STREAM)
            log("stream refused: $lastError")
            return false
        }
        kind = Kind.STREAM
        state = State.INITIALIZING
        log("stream: initializing")
        if (!binding.open(front)) return fail("فتح الكاميرا فشل: ${binding.lastError.ifBlank { "سبب غير معروف" }}")
        state = State.STREAMING
        log("stream: streaming")
        return true
    }

    /** Ends the stream and frees the camera. Safe to call twice. */
    fun endStream() {
        if (kind != Kind.STREAM) return
        if (state == State.STREAMING) {
            state = State.STOPPING
            log("stream: stopping")
        }
        release()
    }

    /**
     * Records a failure and frees the hardware, but stays in ERROR until someone calls [release].
     * The state is left visible on purpose: the settings screen shows it and the parent gets it as
     * an event, so a camera that keeps failing is reported instead of silently retried.
     */
    fun fail(reason: String): Boolean {
        lastError = reason
        state = State.ERROR
        kind = null
        log("error: $reason")
        binding.close()
        log("hardware freed, waiting for release")
        return false
    }

    /**
     * Frees the camera from wherever it is, ERROR included. The only place that unbinds, except
     * after a failure: [fail] already closed the hardware, so releasing from ERROR only clears it.
     */
    fun release() {
        if (state == State.IDLE) {
            kind = null
            return
        }
        if (state == State.ERROR) {
            kind = null
            state = State.IDLE
            log("idle after error")
            return
        }
        state = State.RELEASING
        log("releasing")
        binding.close()
        kind = null
        state = State.IDLE
        log("idle")
    }

    private fun busyReason(wanted: Kind): String = when {
        wanted == Kind.CAPTURE && state == State.STREAMING -> "بث الكاميرا شغال دلوقتي — استنى يخلص أو وقّفه"
        wanted == Kind.STREAM && state == State.CAPTURING -> "في صورة بتتصور دلوقتي — استنى تخلص"
        state == State.INITIALIZING || state == State.RELEASING -> "الكاميرا مش جاهزة دلوقتي (${statusLine()}) — جرّب بعد لحظة"
        else -> "الكاميرا مشغولة (${statusLine()})"
    }
}
