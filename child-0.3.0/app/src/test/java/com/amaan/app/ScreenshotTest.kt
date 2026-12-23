package com.amaan.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the app's own screens on the JVM. Each test sets the stored state first, then launches
 * the real MainActivity, so what comes out is the real UI for that state, not a mockup.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xxhdpi")
class ScreenshotTest {

    private fun ctx(): Context = ApplicationProvider.getApplicationContext()

    private fun grantAll() {
        val app = ctx().applicationContext as android.app.Application
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
            android.Manifest.permission.ACCESS_BACKGROUND_LOCATION,
            android.Manifest.permission.CAMERA,
            android.Manifest.permission.POST_NOTIFICATIONS,
        )
    }

    private fun freshState(consent: Boolean) {
        val c = ctx()
        c.getSharedPreferences("amaan_consent", Context.MODE_PRIVATE).edit().clear().apply()
        c.getSharedPreferences("amaan", Context.MODE_PRIVATE).edit().clear().apply()
        if (consent) ConsentStore(c).record(ConsentText.VERSION, 1766300000000L)
    }

    @Test fun consentScreen() {
        freshState(consent = false)
        Robolectric.buildActivity(MainActivity::class.java).setup().use {
            captureScreenRoboImage("build/screenshots/amaan-01-consent.png")
        }
    }

    @Test fun childSetupScreen() {
        freshState(consent = true)
        val s = Settings(ctx())
        s.childName = "سارة"
        s.guardOn = false
        s.paired = false
        Robolectric.buildActivity(MainActivity::class.java).setup().use {
            captureScreenRoboImage("build/screenshots/amaan-03-setup.png")
        }
    }

    @Test fun childScreen() {
        freshState(consent = true)
        grantAll()
        val s = Settings(ctx())
        s.childName = "سارة"
        s.guardOn = true
        s.paired = true
        s.relayUrl = "https://amaan-relay.example.workers.dev"
        s.deviceId = "dev_7f3a91"
        s.householdId = "hh_2c81"
        s.registered = true
        Robolectric.buildActivity(MainActivity::class.java).setup().use {
            captureScreenRoboImage("build/screenshots/amaan-02-child-paired.png")
        }
    }
}
