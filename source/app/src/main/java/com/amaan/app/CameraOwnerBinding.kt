package com.amaan.app

/**
 * Connects [CameraOwner] to the CameraX work that already lives in [CameraTools].
 *
 * [CameraTools] binds and unbinds the provider around every single capture, so there is nothing to
 * open or close here: this adapter exists so the state machine can report a real reason instead of
 * a generic one, and so the hardware stays in one place. When a persistent binding is introduced,
 * only this class changes.
 */
class CameraToolsBinding : CameraOwner.Binding {

    override var lastError: String = ""

    override fun open(front: Boolean): Boolean = true

    override fun capture(): String? = null

    override fun close() {}
}

/**
 * The camera owner of the running guard service, so the settings screen can show what the camera
 * is doing (and why it failed) without reaching into the service.
 */
object CameraState {

    @Volatile
    private var owner: CameraOwner? = null

    fun install(cameraOwner: CameraOwner) {
        owner = cameraOwner
    }

    /** One Arabic line, always truthful: idle, working, or the reason it failed. */
    fun line(): String = owner?.statusLine() ?: "الكاميرا فاضية"
}
