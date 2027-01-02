package com.amaan.parent.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the photo screen on the JVM (no emulator) and writes a PNG so the layout can be
 * inspected for real.
 *
 * The PNGs go to the build's temp directory, and the "real photo" is generated here, so the test
 * needs nothing from the machine it runs on and nothing extra in the repository.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoViewerScreenshotTest {

    private fun tempDir(): File = File(System.getProperty("java.io.tmpdir") ?: ".", "amaan-shots").apply { mkdirs() }

    /** A small real JPEG on disk, so the viewer is asked to decode an actual file. */
    private fun samplePhoto(): String {
        val f = File(tempDir(), "sample-photo.jpg")
        if (!f.exists() || f.length() == 0L) {
            val bmp = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(android.graphics.Color.rgb(32, 96, 128))
            File(f.path).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        return f.path
    }

    private fun shoot(name: String, path: String?) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val view = ComposeView(activity).apply {
            setContent {
                AmaanTheme {
                    // Same RTL setup MainActivity applies, so the screenshot matches the app.
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        PhotoViewerScreen(path = path, onBack = { })
                    }
                }
            }
        }
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()

        val width = 1080
        val height = 2340
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, width, height)
        shadowOf(Looper.getMainLooper()).idle()

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File(tempDir(), "$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test
    fun rendersRealPhoto() = shoot("parent-photo-viewer", samplePhoto())

    @Test
    fun rendersMissingPhotoMessage() = shoot("parent-photo-missing", null)
}
