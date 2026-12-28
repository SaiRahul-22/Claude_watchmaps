package com.sairahul.watchnmaps

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import com.google.gson.JsonParser
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import timber.log.Timber
import java.util.Locale

class WatchMainActivity : AppCompatActivity() {
    private lateinit var mapView: MapView
    private lateinit var distanceText: TextView
    private lateinit var timeText: TextView
    private lateinit var nextTurnText: TextView
    private var routePolyline: Polyline? = null
    private var userMarker: Marker? = null
    private var destinationMarker: Marker? = null
    private var routePoints: List<GeoPoint> = emptyList()
    private var messageListener: MessageClient.OnMessageReceivedListener? = null
    private var hasPhoneData = false
    private var navigationDistanceMeters = 0.0
    private var navigationDurationSeconds = 0.0
    private var navigating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Configuration.getInstance().load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
        Configuration.getInstance().userAgentValue = "MapsWear/1.2 (free personal navigation app; https://github.com/SaiRahul-22/Claude_watchmaps)"
        mapView = findViewById(R.id.mapView)
        mapView.setTileSource(XYTileSource("MapsWear-HOT", 1, 20, 256, ".png", arrayOf("https://a.tile.openstreetmap.fr/hot/", "https://b.tile.openstreetmap.fr/hot/", "https://c.tile.openstreetmap.fr/hot/")))
        mapView.setMultiTouchControls(true)
        mapView.setBuiltInZoomControls(false)
        mapView.setMinZoomLevel(3.0)
        mapView.setMaxZoomLevel(20.0)
        mapView.controller.setZoom(5.0)
        // Never leave the watch map centred on 0,0 while waiting for the phone.
        mapView.controller.setCenter(GeoPoint(20.5937, 78.9629))
        distanceText = findViewById(R.id.distanceText)
        timeText = findViewById(R.id.timeText)
        nextTurnText = findViewById(R.id.nextTurnText)

        messageListener = MessageClient.OnMessageReceivedListener { event ->
            handlePhoneMessage(event.path, event.data)
        }
        Wearable.getMessageClient(this).addListener(messageListener!!)
        refreshPhoneConnectionState()
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        refreshPhoneConnectionState()
    }

    override fun onPause() {
        super.onPause()
        mapView.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        mapView.onDetach()
        messageListener?.let { Wearable.getMessageClient(this).removeListener(it) }
    }

    private fun refreshPhoneConnectionState() {
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                if (!hasPhoneData) updateConnectionUI(nodes.isEmpty())
            }
            .addOnFailureListener { updateConnectionUI(true) }
    }

    private fun handlePhoneMessage(path: String, data: ByteArray) {
        try {
            val json = JsonParser.parseString(String(data, Charsets.UTF_8)).asJsonObject
            val type = json.get("type")?.asString ?: return
            runOnUiThread {
                when (type) {
                    "connection_status" -> {
                        hasPhoneData = json.get("connected")?.asBoolean ?: false
                        updateConnectionUI(!hasPhoneData)
                    }
                    "location_update" -> {
                        updateUserLocation(GeoPoint(json.get("lat").asDouble, json.get("lon").asDouble))
                        hasPhoneData = true
                        updateConnectionUI(false)
                    }
                    "route" -> {
                        routePoints = parseRoutePoints(json)
                        drawRoute()
                        hasPhoneData = true
                        updateConnectionUI(false)
                    }
                    "navigation_start" -> {
                        setDestination(GeoPoint(json.get("lat").asDouble, json.get("lon").asDouble), "Destination")
                        navigating = true
                        hasPhoneData = true
                        updateConnectionUI(false)
                    }
                    "navigation_bundle" -> {
                        routePoints = parseRoutePoints(json)
                        navigationDistanceMeters = json.get("distanceMeters")?.asDouble ?: 0.0
                        navigationDurationSeconds = json.get("durationSeconds")?.asDouble ?: 0.0
                        val name = json.get("destinationName")?.asString ?: "Destination"
                        setDestination(
                            GeoPoint(json.get("destinationLat").asDouble, json.get("destinationLon").asDouble),
                            name
                        )
                        updateUserLocation(GeoPoint(json.get("lat").asDouble, json.get("lon").asDouble))
                        navigating = true
                        drawRoute()
                        updateNavigationMetrics()
                        hasPhoneData = true
                        updateConnectionUI(false)
                    }
                    "navigation_stop" -> {
                        navigating = false
                        routePolyline?.let { mapView.overlays.remove(it) }
                        routePolyline = null
                        routePoints = emptyList()
                        distanceText.text = "Distance: --"
                        timeText.text = "Time: --"
                        nextTurnText.text = "Navigation ended"
                        mapView.invalidate()
                    }
                }
            }
        } catch (error: Exception) {
            Timber.e(error, "Invalid phone message on path $path")
        }
    }

    private fun parseRoutePoints(json: com.google.gson.JsonObject): List<GeoPoint> {
        val array = json.getAsJsonArray("points") ?: return emptyList()
        return (0 until array.size()).mapNotNull { i ->
            val pair = array[i].asJsonArray
            if (pair.size() < 2) null else GeoPoint(pair[1].asDouble, pair[0].asDouble)
        }
    }

    private fun setDestination(point: GeoPoint, name: String) {
        destinationMarker?.let { mapView.overlays.remove(it) }
        destinationMarker = Marker(mapView).apply {
            position = point
            title = name
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        }
        mapView.overlays.add(destinationMarker)
        mapView.invalidate()
    }

    private fun updateUserLocation(point: GeoPoint) {
        if (userMarker == null) {
            userMarker = Marker(mapView).apply {
                title = "Your location"
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            }
            mapView.overlays.add(userMarker)
        }
        userMarker?.position = point
        if (routePoints.isEmpty()) mapView.controller.animateTo(point)
        if (navigating) updateNavigationMetrics()
        mapView.invalidate()
    }

    private fun drawRoute() {
        routePolyline?.let { mapView.overlays.remove(it) }
        if (routePoints.isEmpty()) return
        routePolyline = Polyline().apply {
            color = android.graphics.Color.rgb(26, 115, 232)
            width = 6f
            setPoints(routePoints)
        }
        mapView.overlays.add(routePolyline)
        mapView.controller.zoomToBoundingBox(BoundingBox.fromGeoPoints(routePoints), true, 48)
        mapView.invalidate()
    }

    private fun updateNavigationMetrics() {
        val current = userMarker?.position ?: return
        if (routePoints.isEmpty()) return
        var nearestIndex = 0
        var nearestDistance = Double.MAX_VALUE
        routePoints.forEachIndexed { index, point ->
            val distance = distanceMeters(current, point)
            if (distance < nearestDistance) {
                nearestDistance = distance
                nearestIndex = index
            }
        }
        var remaining = nearestDistance
        for (i in nearestIndex until routePoints.lastIndex) {
            remaining += distanceMeters(routePoints[i], routePoints[i + 1])
        }
        val fraction = if (navigationDistanceMeters > 0) (remaining / navigationDistanceMeters).coerceIn(0.0, 1.0) else 1.0
        val seconds = navigationDurationSeconds * fraction
        distanceText.text = "Distance: " + if (remaining >= 1000) String.format(Locale.getDefault(), "%.1f km", remaining / 1000) else String.format(Locale.getDefault(), "%.0f m", remaining)
        val minutes = (seconds / 60).toInt().coerceAtLeast(1)
        timeText.text = "Time: " + if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes} min"
        nextTurnText.text = if (navigating) "Route active · follow the blue line" else "Route preview"
    }

    private fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val result = FloatArray(1)
        android.location.Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, result)
        return result[0].toDouble()
    }

    private fun updateConnectionUI(showDisconnected: Boolean) {
        findViewById<LinearLayout>(R.id.connectionOverlay)?.visibility =
            if (showDisconnected) View.VISIBLE else View.GONE
    }

    fun onReCenter(view: View) {
        userMarker?.position?.let {
            mapView.controller.animateTo(it)
            mapView.controller.setZoom(16.0)
        }
    }
}