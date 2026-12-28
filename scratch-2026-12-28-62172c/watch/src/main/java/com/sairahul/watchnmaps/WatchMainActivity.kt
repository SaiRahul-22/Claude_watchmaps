package com.sairahul.watchnmaps

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import com.google.gson.JsonParser
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import timber.log.Timber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val HOT_TILE_SOURCE = "MapsWear-HOT"
private const val DARK_TILE_SOURCE = "MapsWear-Dark"

class WatchMainActivity : AppCompatActivity() {
    private lateinit var mapView: MapView
    private lateinit var distanceText: TextView
    private lateinit var timeText: TextView
    private lateinit var nextTurnText: TextView
    private lateinit var connectionDot: View
    private lateinit var attributionText: TextView

    private var routePolyline: Polyline? = null
    private var userMarker: Marker? = null
    private var destinationMarker: Marker? = null
    private var routePoints: List<GeoPoint> = emptyList()
    private var messageListener: MessageClient.OnMessageReceivedListener? = null
    private var navigationDistanceMeters = 0.0
    private var navigationDurationSeconds = 0.0
    private var navigating = false
    private var isDarkMode = false
    private var lastPhoneHeartbeatAt = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val connectionPoll = object : Runnable {
        override fun run() {
            refreshPhoneConnectionState()
            handler.postDelayed(this, 2500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
        Configuration.getInstance().userAgentValue =
            "MapsWear/1.7 (https://github.com/SaiRahul-22/Claude_watchmaps)"
        setContentView(R.layout.activity_main)

        mapView = findViewById(R.id.mapView)
        distanceText = findViewById(R.id.distanceText)
        timeText = findViewById(R.id.timeText)
        nextTurnText = findViewById(R.id.nextTurnText)
        connectionDot = findViewById(R.id.connectionDot)
        attributionText = findViewById(R.id.mapAttribution)

        mapView.setTileSource(tileSource(false))
        mapView.setMultiTouchControls(true)
        mapView.setBuiltInZoomControls(false)
        mapView.setMinZoomLevel(3.0)
        mapView.setMaxZoomLevel(20.0)
        mapView.controller.setZoom(5.0)
        mapView.controller.setCenter(GeoPoint(20.5937, 78.9629))
        setConnectionDot(false)

        messageListener = MessageClient.OnMessageReceivedListener { event ->
            handlePhoneMessage(event.path, event.data)
        }
        Wearable.getMessageClient(this).addListener(messageListener!!)
    }

    private fun tileSource(dark: Boolean): XYTileSource {
        return if (dark) {
            XYTileSource(
                DARK_TILE_SOURCE, 1, 20, 256, ".png",
                arrayOf(
                    "https://a.basemaps.cartocdn.com/dark_all/",
                    "https://b.basemaps.cartocdn.com/dark_all/",
                    "https://c.basemaps.cartocdn.com/dark_all/",
                    "https://d.basemaps.cartocdn.com/dark_all/"
                )
            )
        } else {
            XYTileSource(
                HOT_TILE_SOURCE, 1, 20, 256, ".png",
                arrayOf(
                    "https://a.tile.openstreetmap.fr/hot/",
                    "https://b.tile.openstreetmap.fr/hot/",
                    "https://c.tile.openstreetmap.fr/hot/"
                )
            )
        }
    }

    private fun applyMapTheme(dark: Boolean) {
        if (dark == isDarkMode) return
        isDarkMode = dark
        mapView.setTileSource(tileSource(dark))
        mapView.invalidate()
        attributionText.setBackgroundColor(if (dark) 0xCC202124.toInt() else 0xAAFFFFFF.toInt())
        attributionText.setTextColor(if (dark) 0xFFE8EAED.toInt() else 0xFF444444.toInt())
    }

    private fun handlePhoneMessage(path: String, data: ByteArray) {
        try {
            val json = JsonParser.parseString(String(data, Charsets.UTF_8)).asJsonObject
            val type = json.get("type")?.asString ?: return
            runOnUiThread {
                when (type) {
                    "connection_status" -> {
                        val connected = json.get("connected")?.asBoolean ?: false
                        if (connected) lastPhoneHeartbeatAt = System.currentTimeMillis()
                        else lastPhoneHeartbeatAt = 0L
                        setConnectionDot(connected)
                    }
                    "phone_heartbeat" -> {
                        lastPhoneHeartbeatAt = System.currentTimeMillis()
                        setConnectionDot(true)
                    }
                    "map_theme" -> {
                        applyMapTheme(json.get("dark")?.asBoolean ?: false)
                    }
                    "location_update" -> {
                        val point = GeoPoint(json.get("lat").asDouble, json.get("lon").asDouble)
                        updateUserLocation(point)
                        lastPhoneHeartbeatAt = System.currentTimeMillis()
                        setConnectionDot(true)
                    }
                    "route" -> {
                        routePoints = parseRoutePoints(json)
                        drawRoute()
                        lastPhoneHeartbeatAt = System.currentTimeMillis()
                        setConnectionDot(true)
                    }
                    "navigation_start" -> {
                        setDestination(
                            GeoPoint(json.get("lat").asDouble, json.get("lon").asDouble),
                            "Destination"
                        )
                        navigating = true
                        lastPhoneHeartbeatAt = System.currentTimeMillis()
                        setConnectionDot(true)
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
                        val current = GeoPoint(json.get("lat").asDouble, json.get("lon").asDouble)
                        updateUserLocation(current)
                        navigating = true
                        drawRoute()
                        mapView.controller.animateTo(current)
                        mapView.controller.setZoom(15.5)
                        nextTurnText.text = name
                        updateNavigationMetrics()
                        lastPhoneHeartbeatAt = System.currentTimeMillis()
                        setConnectionDot(true)
                    }
                    "navigation_stop" -> {
                        navigating = false
                        routePolyline?.let { mapView.overlays.remove(it) }
                        routePolyline = null
                        routePoints = emptyList()
                        nextTurnText.text = "Navigation ended"
                        distanceText.text = "-- km remaining"
                        timeText.text = "-- min · ETA --"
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
        return (0 until array.size()).mapNotNull { index ->
            val pair = array[index].asJsonArray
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
        if (navigating) {
            mapView.controller.animateTo(point)
            updateNavigationMetrics()
        } else if (routePoints.isEmpty()) {
            mapView.controller.animateTo(point)
            if (mapView.zoomLevelDouble < 12.0) mapView.controller.setZoom(15.5)
        }
        mapView.invalidate()
    }

    private fun drawRoute() {
        routePolyline?.let { mapView.overlays.remove(it) }
        routePolyline = null
        if (routePoints.size >= 2) {
            routePolyline = Polyline().apply {
                color = Color.rgb(26, 115, 232)
                width = 5.5f
                setPoints(routePoints)
            }
            mapView.overlays.add(routePolyline)
        }
        mapView.invalidate()
    }

    private fun updateNavigationMetrics() {
        val current = userMarker?.position ?: return
        if (routePoints.size < 2) return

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
        for (index in nearestIndex until routePoints.lastIndex) {
            remaining += distanceMeters(routePoints[index], routePoints[index + 1])
        }

        val fraction = if (navigationDistanceMeters > 0.0) {
            (remaining / navigationDistanceMeters).coerceIn(0.0, 1.0)
        } else 1.0
        val seconds = navigationDurationSeconds * fraction
        val minutes = (seconds / 60.0).toInt().coerceAtLeast(1)
        val eta = SimpleDateFormat("h:mm a", Locale.getDefault())
            .format(Date(System.currentTimeMillis() + seconds.toLong() * 1000L))

        distanceText.text = if (remaining >= 1000.0) {
            String.format(Locale.getDefault(), "%.1f km remaining", remaining / 1000.0)
        } else {
            String.format(Locale.getDefault(), "%.0f m remaining", remaining)
        }
        timeText.text = if (minutes >= 60) {
            "${minutes / 60}h ${minutes % 60}m · ETA $eta"
        } else {
            "$minutes min · ETA $eta"
        }
        if (nextTurnText.text.isNullOrBlank()) nextTurnText.text = "Follow the blue route"
    }

    private fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val result = FloatArray(1)
        android.location.Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, result)
        return result[0].toDouble()
    }

    private fun setConnectionDot(connected: Boolean) {
        connectionDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (connected) Color.rgb(52, 168, 83) else Color.rgb(154, 160, 166))
        }
    }

    private fun refreshPhoneConnectionState() {
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                val nodeConnected = nodes.isNotEmpty()
                val heartbeatRecent = System.currentTimeMillis() - lastPhoneHeartbeatAt < 10000L
                setConnectionDot(nodeConnected && heartbeatRecent)
            }
            .addOnFailureListener { setConnectionDot(false) }
    }

    fun onReCenter(view: View) {
        userMarker?.position?.let {
            mapView.controller.animateTo(it)
            mapView.controller.setZoom(16.0)
        }
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        handler.removeCallbacks(connectionPoll)
        handler.post(connectionPoll)
        refreshPhoneConnectionState()
    }

    override fun onPause() {
        handler.removeCallbacks(connectionPoll)
        super.onPause()
        mapView.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(connectionPoll)
        messageListener?.let { Wearable.getMessageClient(this).removeListener(it) }
        mapView.onDetach()
        super.onDestroy()
    }
}
