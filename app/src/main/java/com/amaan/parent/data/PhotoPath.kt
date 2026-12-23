package com.amaan.parent.data

import java.io.File

/**
 * The one place that decides where a photo lives on this phone.
 *
 * It exists because the save side and the lookup side used to disagree: [PhotoStore] wrote to
 * `filesDir/photos`, while the repository looked for the same photo in `cacheDir/photos`. A saved
 * photo therefore disappeared from the log after the app was restarted, and Android is free to
 * empty the cache at any moment. Both sides go through here now, and a unit test pins that a photo
 * saved through this path is still found by a freshly built lookup.
 *
 * Nothing here needs Android: it takes a plain [File] for the app's files directory, so it can be
 * tested on a JVM with a temporary folder.
 */
object PhotoPath {

    const val DIR_NAME = "photos"

    /** The photos folder under the app's private files directory. Never the cache. */
    fun dir(filesDir: File): File = File(filesDir, DIR_NAME)

    /** The file that holds one photo. The id comes from the relay, so it is cleaned first. */
    fun file(filesDir: File, id: String): File = File(dir(filesDir), fileName(id))

    /**
     * An id turned into a safe file name: letters, digits, dash and underscore survive, everything
     * else becomes an underscore, so a hostile id cannot walk out of the photos folder.
     */
    fun fileName(id: String): String {
        val safe = buildString {
            for (ch in id) append(if (ch.isLetterOrDigit() || ch == '-' || ch == '_') ch else '_')
        }
        // An id of punctuation only ("///", "...", "   ") cleans to nothing but underscores, and
        // that is not a name: it used to become "___.jpg" and every such photo landed on the same
        // file. Anything with a real character keeps its cleaned id, underscores included.
        return (if (safe.any { it != '_' }) safe else "photo") + ".jpg"
    }
}
