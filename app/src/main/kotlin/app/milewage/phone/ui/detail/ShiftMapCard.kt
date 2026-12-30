package app.milewage.phone.ui.detail

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.milewage.core.shift.RoutePoint
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.sources.GeoJsonSource

private const val OPEN_FREE_MAP_DARK = "https://tiles.openfreemap.org/styles/dark"
private const val OPEN_FREE_MAP_LIGHT = "https://tiles.openfreemap.org/styles/positron"

/**
 * Interactive de-Googled vector street map (MapLibre Native + OpenFreeMap) showing the shift's
 * route in Asphalt casing + Lane Yellow centre line, with automatic fallback to [RouteSketch]
 * when offline, in Compose previews/Robolectric tests, or if native OpenGL map init fails.
 */
@Composable
fun ShiftMapView(
    route: List<RoutePoint>,
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
) {
    if (route.size < 2) return
    val context = LocalContext.current
    val inspection = LocalInspectionMode.current
    val isRobolectric = remember { Build.FINGERPRINT.equals("robolectric", ignoreCase = true) }
    val hasNetwork = remember(context) { isOnline(context) }

    var fallbackToSketch by remember(route) {
        mutableStateOf(inspection || isRobolectric || !hasNetwork)
    }

    if (fallbackToSketch) {
        RouteSketch(route = route, modifier = modifier)
        return
    }

    val laneArgb = MaterialTheme.colorScheme.primaryContainer.toArgb()
    val casingArgb = MaterialTheme.colorScheme.inverseSurface.toArgb()
    val markerArgb = MaterialTheme.colorScheme.onSurface.toArgb()
    val haloArgb = MaterialTheme.colorScheme.surface.toArgb()
    val styleUrl = if (darkTheme) OPEN_FREE_MAP_DARK else OPEN_FREE_MAP_LIGHT

    val mapView = remember(context) {
        runCatching {
            MapLibre.getInstance(context.applicationContext)
            MapView(context).apply { onCreate(null) }
        }.onFailure {
            fallbackToSketch = true
        }.getOrNull()
    }

    if (mapView == null) {
        RouteSketch(route = route, modifier = modifier)
        return
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            runCatching { mapView.onDestroy() }
        }
    }

    Box(modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(12.dp))) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.matchParentSize(),
            update = { view ->
                view.addOnDidFailLoadingMapListener { fallbackToSketch = true }
                view.getMapAsync { map ->
                    map.uiSettings.isLogoEnabled = false
                    map.uiSettings.isAttributionEnabled = true
                    map.uiSettings.isCompassEnabled = false
                    map.uiSettings.isRotateGesturesEnabled = false
                    map.setStyle(Style.Builder().fromUri(styleUrl)) { style ->
                        val coords = route.joinToString(",") { p ->
                            "[${p.lonE7 / 1e7},${p.latE7 / 1e7}]"
                        }
                        val lineGeoJson = """{"type":"Feature","geometry":{"type":"LineString","coordinates":[$coords]}}"""
                        val first = route.first()
                        val last = route.last()
                        val startGeoJson = """{"type":"Feature","geometry":{"type":"Point","coordinates":[${first.lonE7 / 1e7},${first.latE7 / 1e7}]}}"""
                        val endGeoJson = """{"type":"Feature","geometry":{"type":"Point","coordinates":[${last.lonE7 / 1e7},${last.latE7 / 1e7}]}}"""

                        style.addSource(GeoJsonSource("mw-route-src", lineGeoJson))
                        style.addSource(GeoJsonSource("mw-start-src", startGeoJson))
                        style.addSource(GeoJsonSource("mw-end-src", endGeoJson))

                        style.addLayer(
                            LineLayer("mw-route-casing", "mw-route-src").withProperties(
                                lineColor(casingArgb),
                                lineWidth(7f),
                                lineCap(Property.LINE_CAP_ROUND),
                                lineJoin(Property.LINE_JOIN_ROUND),
                            ),
                        )
                        style.addLayer(
                            LineLayer("mw-route-lane", "mw-route-src").withProperties(
                                lineColor(laneArgb),
                                lineWidth(3.5f),
                                lineCap(Property.LINE_CAP_ROUND),
                                lineJoin(Property.LINE_JOIN_ROUND),
                            ),
                        )
                        style.addLayer(
                            CircleLayer("mw-start-pt", "mw-start-src").withProperties(
                                circleRadius(6f),
                                circleColor(haloArgb),
                                circleStrokeColor(markerArgb),
                                circleStrokeWidth(2.5f),
                            ),
                        )
                        style.addLayer(
                            CircleLayer("mw-end-pt", "mw-end-src").withProperties(
                                circleRadius(6.5f),
                                circleColor(markerArgb),
                                circleStrokeColor(haloArgb),
                                circleStrokeWidth(2f),
                            ),
                        )

                        val latLngs = route.map { LatLng(it.latE7 / 1e7, it.lonE7 / 1e7) }
                        val minLat = latLngs.minOf { it.latitude }
                        val maxLat = latLngs.maxOf { it.latitude }
                        val minLon = latLngs.minOf { it.longitude }
                        val maxLon = latLngs.maxOf { it.longitude }
                        if (maxLat - minLat > 1e-5 || maxLon - minLon > 1e-5) {
                            val bounds = LatLngBounds.Builder().includes(latLngs).build()
                            runCatching { map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, 48)) }
                        } else {
                            runCatching { map.moveCamera(CameraUpdateFactory.newLatLngZoom(latLngs.first(), 14.5)) }
                        }
                    }
                }
            },
        )
    }
}

private fun isOnline(context: Context): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
    val net = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(net) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}
