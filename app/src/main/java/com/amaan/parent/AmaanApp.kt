package com.amaan.parent

import android.app.Application
import com.amaan.parent.data.ParentRepository
import com.amaan.parent.notify.Notifier
import org.maplibre.android.MapLibre

class AmaanApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.ensureChannels(this)
        ParentRepository.get(this)
        // MapLibre without an API key: the style URL carries the tiles.
        runCatching { MapLibre.getInstance(this) }
    }
}
