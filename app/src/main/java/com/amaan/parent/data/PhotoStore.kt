package com.amaan.parent.data

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * Photos are live-only on the relay: the JPEG arrives once on the parent socket and is never
 * stored there. So the parent keeps it on the device the moment it lands, and the app can open
 * it full screen later. Nothing is uploaded anywhere.
 */
object PhotoStore {

    private const val MAX_FILES = 40

    /**
     * The folder photos live in. The path itself comes from [PhotoPath], which the repository's
     * lookup uses too: writing here and reading there is what made a saved photo vanish from the
     * log after a restart.
     */
    fun dir(context: Context): File = PhotoPath.dir(context.filesDir).apply { mkdirs() }

    /** Where the photo with this id is (or would be) stored. */
    fun pathFor(context: Context, id: String): File = PhotoPath.file(context.filesDir, id)

    /** The saved photo for this event id, if it is still on the phone. */
    fun saved(context: Context, id: String): File? = pathFor(context, id).takeIf { exists(it.absolutePath) }

    fun save(context: Context, id: String, bytes: ByteArray): String? = runCatching {
        val file = pathFor(context, id)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        prune(context)
        file.absolutePath
    }.getOrNull()

    fun latest(context: Context): File? = dir(context).listFiles()?.maxByOrNull { it.lastModified() }

    /**
     * Deletes every photo this app saved. Called when the pairing or the whole household goes away:
     * photos of the child must not outlive the link the parent had to them.
     */
    fun clear(context: Context) {
        runCatching { dir(context).listFiles()?.forEach { it.delete() } }
    }

    /** Deletes one saved photo, used when a single child is unpaired or removed. */
    fun delete(path: String?): Boolean = runCatching {
        if (path == null) false else File(path).delete()
    }.getOrDefault(false)

    fun exists(path: String?): Boolean = path != null && File(path).let { it.exists() && it.length() > 0 }

    /** Copies the saved JPEG into the phone's gallery (Pictures/Amaan). Returns false on failure. */
    fun saveToGallery(context: Context, path: String): Boolean = runCatching {
        val source = File(path)
        if (!source.exists()) return false

        val name = "amaan_${System.currentTimeMillis()}.jpg"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Amaan")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            resolver.openOutputStream(uri)?.use { out -> source.inputStream().use { it.copyTo(out) } } ?: return false
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            true
        } else {
            val bitmap = BitmapFactory.decodeFile(path) ?: return false
            MediaStore.Images.Media.insertImage(context.contentResolver, bitmap, name, "أمان") != null
        }
    }.getOrDefault(false)

    private fun prune(context: Context) {
        dir(context).listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(MAX_FILES)
            ?.forEach { it.delete() }
    }
}
