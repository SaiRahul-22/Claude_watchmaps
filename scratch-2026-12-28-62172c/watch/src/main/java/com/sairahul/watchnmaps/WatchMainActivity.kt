package com.sairahul.watchnmaps

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationAvailability
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.MessageClient
import org.osmdroid.api.IMapController
import org.osmdroid.config.Configuration
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.Marker
import timber.log.Timber

class WatchMainActivity : AppCompatActivity() {

    private var mapView: MapView? = null
    private var fusedLocationClient: FusedLocationProviderClient? = null
    private var locationCallback: LocationCallback? = null
    private var locationRequest: LocationRequest? = null

    private var routePoints: List<GeoPoint> = emptyList()
    private var routePolyline: Polyline? = null
    private var userMarker: Marker? = null
    private var currentDestination: GeoPoint? = null

    private var isConnected = false

    private var powerManager: android.os.PowerManager? = null
    private var wakeLock: android.os.PowerManager.WakeLock? = null

    private lateinit var wearableDataLayer: AndroidWearableDataLayer
    private var messageListener: MessageClient.OnMessageReceivedListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        Configuration.getInstance().load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))

        powerManager = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager

        mapView = findViewById(R.id.mapView)
        mapView?.isClickable = true
        mapView?.setBuiltInZoomControls(true)
        mapView?.setMultiTouchControls(true)

        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)

        locationRequest = LocationRequest.create().apply {
            priority = LocationRequest.PRIORITY_HIGH_ACCURACY
            interval = 5000
            fastestInterval = 2000
        }

        locationCallback = object : LocationCallback() {
            override fun onLocationResult(locationResult: LocationResult) {
                val location = locationResult.lastLocation
                if (location != null) {
                    updateUserLocation(location)
                    updateFromPhoneData()
                }
            }

            override fun onLocationAvailability(locationAvailability: LocationAvailability) {
            }
        }

        wearablesSetupListeners()
    }

    private fun wearablesSetupListeners() {
        wearableDataLayer = AndroidWearableDataLayer(this)
        messageListener = object : MessageClient.OnMessageReceivedListener {
            override fun onMessageReceived(message: com.google.android.gms.wearable.MessageEvent) {
                handlePhoneMessage(message.path, message.data)
            }
        }
        Wearable.getMessageClient(this).addListener(messageListener!!)
    }

    override fun onResume() {
        super.onResume()
        mapView?.onResume()
        startLocationUpdates()
    }

    override fun onPause() {
        super.onPause()
        mapView?.onPause()
        stopLocationUpdates()
        wakeLock?.release()
        wakeLock = null
    }

    override fun onDestroy() {
        super.onDestroy()
        mapView?.onDetach()
        stopLocationUpdates()
        messageListener?.let { Wearable.getMessageClient(this).removeListener(it) }
    }

    private fun startLocationUpdates() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            == PackageManager.PERMISSION_GRANTED && fusedLocationClient != null && locationRequest != null && locationCallback != null) {
            fusedLocationClient!!.requestLocationUpdates(
                locationRequest!!,
                locationCallback!!,
                null
            )
        }
    }

    private fun stopLocationUpdates() {
        locationCallback?.let {
            fusedLocationClient?.removeLocationUpdates(it)
        }
    }

    private fun updateUserLocation(location: Location) {
        val geoPoint = GeoPoint(location.latitude, location.longitude)

        if (userMarker == null) {
            userMarker = Marker(mapView)
            userMarker?.title = "Current location"
            mapView?.overlays?.add(userMarker)
        }
        userMarker?.position = geoPoint

        mapView?.controller?.animateTo(geoPoint)
    }

    private fun updateFromPhoneData() {
        // placeholder for handling updates from phone UI
    }

    private fun handlePhoneMessage(path: String, data: ByteArray) {
        val payload = String(data)
        val json = com.google.gson.JsonParser.parseString(payload).asJsonObject
        when (json.get("type").asString) {
            "route" -> {
                val pointsArr = json.get("points").asJsonArray
                val points: MutableList<GeoPoint> = mutableListOf()
                for (i in 0 until pointsArr.size()) {
                    val coords = pointsArr.get(i).asString.split(",")
                    if (coords.size == 2) {
                        points.add(GeoPoint(coords[1].toDouble(), coords[0].toDouble()))
                    }
                }
                routePoints = points
                drawRouteOnMap()
            }
            "navigation_start" -> {
                val lat = json.get("lat").asDouble
                val lon = json.get("lon").asDouble
                currentDestination = GeoPoint(lat, lon)
                Timber.d("Received navigation start: $lat,$lon")
            }
            "connection_status" -> {
                isConnected = json.get("connected").asBoolean
                updateConnectionUI()
            }
            else -> Timber.d("Unhandled phone message: $path")
        }
    }

    private fun drawRouteOnMap() {
        if (mapView == null) return
        if (routePolyline != null) {
            mapView?.overlays?.remove(routePolyline)
        }
        routePolyline = Polyline(mapView)
        routePolyline?.color = android.graphics.Color.parseColor("#6C5CE7")
        routePolyline?.width = 4f
        for (pt in routePoints) {
            routePolyline?.addPoint(pt)
        }
        mapView?.overlays?.add(routePolyline)
        mapView?.invalidate()
    }

    private fun updateConnectionUI() {
        val overlay = findViewById<LinearLayout>(R.id.connectionOverlay)
        overlay?.visibility = if (isConnected) android.view.View.GONE else android.view.View.VISIBLE
    }

    // UI click handlers
    fun onReCenter(view: android.view.View) {
        userMarker?.position?.let { pos ->
            mapView?.controller?.animateTo(pos)
        }
    }

    // ... other UI actions omitted for brevity
}
