package com.amaan.parent.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * The bug this pins down: photos were saved to filesDir/photos and looked for in cacheDir/photos,
 * so every saved photo disappeared from the log after a restart. Both sides go through [PhotoPath]
 * now, and this test proves a saved photo is still found by a lookup built afterwards.
 */
class PhotoPathTest {

    private fun tempFilesDir(): File {
        val dir = File(System.getProperty("java.io.tmpdir"), "amaan-photo-test-" + UUID.randomUUID())
        dir.mkdirs()
        return dir
    }

    @Test
    fun aSavedPhotoIsFoundAfterTheRepositoryIsRebuilt() {
        val filesDir = tempFilesDir()

        // What PhotoStore.save does: write the bytes at the shared path.
        val saved = PhotoPath.file(filesDir, "evt-123")
        saved.parentFile!!.mkdirs()
        saved.writeBytes(byteArrayOf(1, 2, 3, 4))

        // What a fresh repository does on start-up: ask for the same path, not a guessed one.
        val found = PhotoPath.file(filesDir, "evt-123")
        assertTrue(found.exists())
        assertEquals(4L, found.length())
        assertEquals(saved.absolutePath, found.absolutePath)
    }

    @Test
    fun photosLiveUnderTheFilesDirectoryNotTheCache() {
        val filesDir = tempFilesDir()
        val path = PhotoPath.file(filesDir, "evt-9")
        assertEquals(PhotoPath.DIR_NAME, path.parentFile!!.name)
        assertEquals(filesDir.absolutePath, path.parentFile!!.parentFile!!.absolutePath)
        assertFalse(path.absolutePath.contains("cache"))
    }

    @Test
    fun aHostileIdCannotEscapeThePhotosFolder() {
        val filesDir = tempFilesDir()
        val path = PhotoPath.file(filesDir, "../../etc/passwd")
        assertEquals(filesDir.absolutePath + "/" + PhotoPath.DIR_NAME, path.parentFile!!.absolutePath)
        assertFalse(path.name.contains("/"))
    }

    @Test
    fun anEmptyIdStillGetsAFileName() {
        assertEquals("photo.jpg", PhotoPath.fileName(""))
        assertEquals("photo.jpg", PhotoPath.fileName("///"))
    }

    @Test
    fun anIdOfPunctuationOnlyFallsBackInsteadOfBecomingUnderscores() {
        assertEquals("photo.jpg", PhotoPath.fileName("///"))
        assertEquals("photo.jpg", PhotoPath.fileName("..."))
        assertEquals("photo.jpg", PhotoPath.fileName("   "))
        assertEquals("photo.jpg", PhotoPath.fileName("_"))
    }

    @Test
    fun aRealIdKeepsItsOwnCharacters() {
        assertEquals("evt-123.jpg", PhotoPath.fileName("evt-123"))
        assertEquals("_a_.jpg", PhotoPath.fileName("_a_"))
        assertEquals("abc_1.jpg", PhotoPath.fileName("abc 1"))
    }

    @Test
    fun anUnknownPhotoIsNotClaimedToExist() {
        val filesDir = tempFilesDir()
        assertFalse(PhotoPath.file(filesDir, "never-saved").exists())
    }
}
