package com.sairahul.watchnmaps

import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import com.google.gson.JsonParser
import org.osmdroid.config.Configuration
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import timber.log.Timber

class WatchMainActivity : AppCompatActivity() {
    private lateinit var mapView: MapView
    private var routePolyline: Polyline? = null
    private var userMarker: Marker? = null
    private var destinationMarker: Marker? = null
    private var routePoints: List<GeoPoint> = emptyList()
    private var messageListener: MessageClient.OnMessageReceivedListener? = null
    private var hasPhoneData = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Configuration.getInstance().load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
        Configuration.getInstance().userAgentValue = packageName
        mapView = findViewById(R.id.mapView)
        mapView.setMultiTouchControls(true)
        mapView.setBuiltInZoomControls(true)
        mapView.controller.setZoom(15.0)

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
                val connected = nodes.isNotEmpty()
                if (!hasPhoneData) updateConnectionUI(connected)
            }
            .addOnFailureListener { updateConnectionUI(false) }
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
                        val lat = json.get("lat").asDouble
                        val lon = json.get("lon").asDouble
                        updateUserLocation(GeoPoint(lat, lon))
                        hasPhoneData = true
                        updateConnectionUI(false)
                    }
                    "route" -> {
                        val array = json.getAsJsonArray("points")
                        val points = mutableListOf<GeoPoint>()
                        for (i in 0 until array.size()) {
                            val pair = array[i].asJsonArray
                            if (pair.size() >= 2) points.add(GeoPoint(pair[1].asDouble, pair[0].asDouble))
                        }
                        routePoints = points
                        drawRoute()
                        hasPhoneData = true
                        updateConnectionUI(false)
                    }
                    "navigation_start" -> {
                        val point = GeoPoint(json.get("lat").asDouble, json.get("lon").asDouble)
                        destinationMarker?.let { mapView.overlays.remove(it) }
                        destinationMarker = Marker(mapView).apply {
                            position = point
                            title = "Destination"
                            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                        }
                        mapView.overlays.add(destinationMarker)
                        mapView.invalidate()
                        hasPhoneData = true
                        updateConnectionUI(false)
                    }
                    "navigation_stop" -> {
                        routePolyline?.let { mapView.overlays.remove(it) }
                        routePolyline = null
                        routePoints = emptyList()
                        mapView.invalidate()
                    }
                }
            }
        } catch (error: Exception) {
            Timber.e(error, "Invalid phone message on path $path")
        }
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
        mapView.invalidate()
    }

    private fun drawRoute() {
        routePolyline?.let { mapView.overlays.remove(it) }
        if (routePoints.isEmpty()) return
        routePolyline = Polyline().apply {
            color = android.graphics.Color.rgb(108, 92, 231)
            width = 5f
            setPoints(routePoints)
        }
        mapView.overlays.add(routePolyline)
        mapView.invalidate()
    }

    private fun updateConnectionUI(showDisconnected: Boolean) {
        findViewById<LinearLayout>(R.id.connectionOverlay)?.visibility =
            if (showDisconnected) View.VISIBLE else View.GONE
    }

    fun onReCenter(view: View) {
        userMarker?.position?.let { mapView.controller.animateTo(it) }
    }
}
