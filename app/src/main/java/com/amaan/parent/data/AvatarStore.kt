package com.amaan.parent.data

import android.content.Context
import java.io.File

/**
 * Profile pictures live on the relay (one row per device in D1, replaced in place, never kept
 * twice), and the phone keeps a copy so a face shows up instantly and is only downloaded again when
 * the hash changes.
 *
 * Nothing here is in the app's photo folder: these are small, shareable pictures, not the child's
 * screenshots, and clearing one must never touch the other.
 */
object AvatarStore {

    private const val FOLDER = "avatars"

    fun dir(context: Context): File = File(context.filesDir, FOLDER).apply { mkdirs() }

    /** Where the picture with this hash is kept, or null when the hash is not usable as a name. */
    fun fileFor(context: Context, hash: String?): File? =
        AvatarLogic.cacheName(hash)?.let { File(dir(context), it) }

    /** The cached picture for this hash, if it is still on the phone. */
    fun saved(context: Context, hash: String?): File? =
        fileFor(context, hash)?.takeIf { it.exists() && it.length() > 0 }

    fun save(context: Context, hash: String?, bytes: ByteArray): File? = runCatching {
        val file = fileFor(context, hash) ?: return null
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        file
    }.getOrNull()

    /**
     * Drops every picture except the ones the screens still use. Without this a child who changes
     * their picture ten times leaves ten copies on the phone.
     */
    fun prune(context: Context, keep: Set<String>) {
        val keepNames = keep.mapNotNull { AvatarLogic.cacheName(it) }.toSet()
        runCatching {
            dir(context).listFiles()?.forEach { if (it.name !in keepNames) it.delete() }
        }
    }

    /**
     * Removes every picture. Called when the pairing or the household goes away: a child's face
     * must not outlive the parent's link to that child.
     */
    fun clear(context: Context) {
        runCatching { dir(context).listFiles()?.forEach { it.delete() } }
    }
}
