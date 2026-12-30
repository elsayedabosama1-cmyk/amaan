package com.amaan.parent.ui

import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.amaan.parent.data.GeoPoint
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.fillColor
import org.maplibre.android.style.layers.PropertyFactory.fillOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

data class ZoneOverlay(val lat: Double, val lon: Double, val radiusM: Int)

private const val LOC_SOURCE = "amaan-location"
private const val LOC_LAYER = "amaan-location-layer"
private const val ZONE_SOURCE = "amaan-zone"
private const val ZONE_FILL = "amaan-zone-fill"
private const val ZONE_LINE = "amaan-zone-line"

/**
 * MapLibre without any API key: the tiles come from the style URL (default is the free
 * OpenFreeMap liberty style, and it can be changed in settings).
 */
@Composable
fun AmaanMap(
    modifier: Modifier = Modifier,
    styleUrl: String,
    location: GeoPoint?,
    zone: ZoneOverlay?,
    recenterSignal: Int,
    onLongPress: (GeoPoint) -> Unit
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentOnLongPress by rememberUpdatedState(onLongPress)

    var mapView by remember { mutableStateOf<MapView?>(null) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var centered by remember { mutableStateOf(false) }
    var lastSignal by remember { mutableStateOf(0) }

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                MapView(ctx).also { view ->
                    view.onCreate(null)
                    mapView = view
                    view.getMapAsync { m ->
                        map = m
                        m.uiSettings.isCompassEnabled = true
                        m.uiSettings.isRotateGesturesEnabled = true
                        m.uiSettings.isTiltGesturesEnabled = false
                        m.addOnMapLongClickListener { point ->
                            currentOnLongPress(GeoPoint(point.latitude, point.longitude))
                            true
                        }
                    }
                }
            }
        )
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView?.onStart()
                Lifecycle.Event.ON_RESUME -> mapView?.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView?.onPause()
                Lifecycle.Event.ON_STOP -> mapView?.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            mapView?.onDestroy()
        }
    }

    LaunchedEffect(map, styleUrl) {
        val m = map ?: return@LaunchedEffect
        m.setStyle(Style.Builder().fromUri(styleUrl)) { loaded ->
            installLayers(loaded)
            style = loaded
        }
    }

    LaunchedEffect(style, location, zone) {
        val loaded = style ?: return@LaunchedEffect
        drawLocation(loaded, location)
        drawZone(loaded, zone)
    }

    LaunchedEffect(location, recenterSignal) {
        val m = map ?: return@LaunchedEffect
        val point = location ?: return@LaunchedEffect
        if (!centered || recenterSignal != lastSignal) {
            centered = true
            lastSignal = recenterSignal
            m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(point.lat, point.lon), 16.0), 700)
        }
    }
}

private fun installLayers(style: Style) {
    if (style.getSource(LOC_SOURCE) == null) {
        style.addSource(GeoJsonSource(LOC_SOURCE))
        style.addLayer(
            CircleLayer(LOC_LAYER, LOC_SOURCE).withProperties(
                circleRadius(9f),
                circleColor(0xFF0B5FA5.toInt()),
                circleStrokeWidth(3f),
                circleStrokeColor(Color.WHITE)
            )
        )
    }
    if (style.getSource(ZONE_SOURCE) == null) {
        style.addSource(GeoJsonSource(ZONE_SOURCE))
        style.addLayer(
            FillLayer(ZONE_FILL, ZONE_SOURCE).withProperties(
                fillColor(0xFF0B5FA5.toInt()),
                fillOpacity(0.12f)
            )
        )
        style.addLayer(
            LineLayer(ZONE_LINE, ZONE_SOURCE).withProperties(
                lineColor(0xFF0B5FA5.toInt()),
                lineWidth(2f),
                lineOpacity(0.75f)
            )
        )
    }
}

private fun drawLocation(style: Style, location: GeoPoint?) {
    val source = style.getSourceAs<GeoJsonSource>(LOC_SOURCE) ?: return
    val collection = if (location == null) {
        FeatureCollection.fromFeatures(emptyList())
    } else {
        FeatureCollection.fromFeature(
            Feature.fromGeometry(Point.fromLngLat(location.lon, location.lat))
        )
    }
    source.setGeoJson(collection)
}

private fun drawZone(style: Style, zone: ZoneOverlay?) {
    val source = style.getSourceAs<GeoJsonSource>(ZONE_SOURCE) ?: return
    if (zone == null) {
        source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        return
    }
    val steps = 72
    val earth = 6_371_000.0
    val ring = ArrayList<Point>(steps + 1)
    for (i in 0..steps) {
        val angle = 2.0 * Math.PI * i / steps
        val dLat = (zone.radiusM * Math.sin(angle)) / earth * 180.0 / Math.PI
        val dLon = (zone.radiusM * Math.cos(angle)) /
            (earth * Math.cos(Math.toRadians(zone.lat))) * 180.0 / Math.PI
        ring.add(Point.fromLngLat(zone.lon + dLon, zone.lat + dLat))
    }
    val polygon = Polygon.fromLngLats(listOf(ring))
    source.setGeoJson(FeatureCollection.fromFeature(Feature.fromGeometry(polygon)))
}
