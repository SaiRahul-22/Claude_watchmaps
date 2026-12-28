package com.sairahul.watchnmaps

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Bundle
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationAvailability
import okhttp3.OkHttpClient
import okhttp3.Request
import org.osmdroid.config.Configuration
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.Marker
import timber.log.Timber

const val PRIORITY_HIGH_ACCURACY = LocationRequest.PRIORITY_HIGH_ACCURACY
const val UPDATE_INTERVAL_SECONDS = 5
const val FASTEST_INTERVAL_SECONDS = 2
const val LOCATION_PERMISSION_REQUEST_CODE = 1001
const val OSRM_BASE_URL = "http://router.project-osrm.org/route/v1/driving/"

class MainActivity : AppCompatActivity() {

    private var mapView: MapView? = null
    private var locationCallback: LocationCallback? = null
    private var fusedLocationClient: FusedLocationProviderClient? = null
    private var locationRequest: LocationRequest? = null

    private var isNavigating = false
    private var currentLocation: Location? = null
    private var destination: GeoPoint? = null
    private var routePolyline: Polyline? = null
    private var userMarker: Marker? = null
    private var routePoints: List<GeoPoint> = emptyList()

    private var watchDataLayer: AndroidWearableDataLayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        Configuration.getInstance().load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))

        supportActionBar?.title = "Watch n Maps"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        mapView = findViewById(R.id.mapView)
        mapView?.isClickable = true
        mapView?.setBuiltInZoomControls(true)
        mapView?.setMultiTouchControls(true)

        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)

        locationRequest = LocationRequest.create().apply {
            priority = PRIORITY_HIGH_ACCURACY
            interval = (UPDATE_INTERVAL_SECONDS * 1000).toLong()
            fastestInterval = (FASTEST_INTERVAL_SECONDS * 1000).toLong()
        }

        locationCallback = object : LocationCallback() {
            override fun onLocationResult(locationResult: LocationResult) {
                currentLocation = locationResult.lastLocation
                if (currentLocation != null) {
                    updateUserLocationOnMap()
                    checkRouteProgress()
                }
            }

            override fun onLocationAvailability(locationAvailability: LocationAvailability) {
            }
        }

        permissionCheckAndRequest()

        watchDataLayer = AndroidWearableDataLayer(this)

        findViewById<android.view.View>(R.id.btnSearch).setOnClickListener {
            openPlaceSearch()
        }

        findViewById<android.view.View>(R.id.btnConnectWatch).setOnClickListener {
            connectToWatch()
        }

        findViewById<android.view.View>(R.id.btnStartNav).setOnClickListener {
            startNavigation()
        }

        findViewById<android.view.View>(R.id.btnStopNav).setOnClickListener {
            stopNavigation()
        }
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
    }

    override fun onDestroy() {
        super.onDestroy()
        mapView?.onDetach()
        stopLocationUpdates()
    }

    private fun permissionCheckAndRequest() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) {

            ActivityCompat.requestPermissions(this,
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION),
                LOCATION_PERMISSION_REQUEST_CODE)
        } else {
            startLocationUpdates()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int,
                                            permissions: Array<out String>,
                                            grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCATION_PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startLocationUpdates()
            } else {
                Timber.d("Location permission denied")
            }
        }
    }

    private fun startLocationUpdates() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            == PackageManager.PERMISSION_GRANTED &&
            fusedLocationClient != null && locationRequest != null && locationCallback != null) {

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

    private fun updateUserLocationOnMap() {
        currentLocation?.let { location ->
            val geoPoint = GeoPoint(location.latitude, location.longitude)

            if (userMarker == null) {
                userMarker = Marker(mapView)
                userMarker?.title = "Current location"
                mapView?.overlays?.add(userMarker)
            }
            userMarker?.position = geoPoint

            if (!isNavigating) {
                mapView?.controller?.animateTo(geoPoint)
            }
        }
    }

    private fun openPlaceSearch() {
        Timber.d("Opening place search")
    }

    private fun connectToWatch() {
        watchDataLayer?.connectToWatch()
        Timber.d("Connecting to watch")
    }

    private fun startNavigation() {
        if (destination == null) {
            Timber.d("No destination set")
            return
        }

        isNavigating = true
        computeRouteAndNavigate()

        destination?.let { dest ->
            watchDataLayer?.sendNavigationStart(dest.latitude, dest.longitude)
        }
    }

    private fun stopNavigation() {
        isNavigating = false

        routePolyline?.let { polyline ->
            mapView?.overlays?.remove(polyline)
            routePolyline = null
        }

        userMarker?.title = "Current location"
        routePoints = emptyList()

        Timber.d("Navigation stopped")
    }

    private fun computeRouteAndNavigate() {
        val currLoc = currentLocation
        val dest = destination
        if (currLoc == null || dest == null) {
            Timber.d("Missing location or destination for route calculation")
            return
        }

        val origin = "${currLoc.latitude},${currLoc.longitude}"
        val destinationStr = "${dest.latitude},${dest.longitude}"

        val url = "$OSRM_BASE_URL$origin;$destinationStr?overview=true&geometries=geojson"

        val client = OkHttpClient()
        val request = Request.Builder().url(url).build()

        Thread {
            try {
                val response = client.newCall(request).execute()
                response.use {
                    val body = it.body
                    if (it.isSuccessful && body != null) {
                        val routeJson = body.string()
                        parseRouteFromOSRM(routeJson)
                    } else {
                        Timber.d("OSRM request failed: ${it.code}")
                    }
                }
            } catch (e: Exception) {
                Timber.e(e, "Error fetching route from OSRM")
            }
        }.start()
    }

    private fun parseRouteFromOSRM(routeJson: String) {
        try {
            val parser = com.google.gson.JsonParser()
            val route = parser.parse(routeJson).asJsonObject
            val routes = route.getAsJsonArray("routes")
            if (routes.size() > 0) {
                val geometry = routes.get(0).asJsonObject.getAsJsonObject("geometry")
                val coordinates = geometry.getAsJsonArray("coordinates")

                val points = mutableListOf<GeoPoint>()
                for (i in 0 until coordinates.size()) {
                    val coord = coordinates.get(i).asJsonArray
                    val lon = coord.get(0).asDouble
                    val lat = coord.get(1).asDouble
                    points.add(GeoPoint(lat, lon))
                }

                runOnUiThread {
                    routePoints = points
                    drawRouteOnMap()
                    watchDataLayer?.sendRouteToWatch(routePoints)
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Error parsing OSRM route")
        }
    }

    private fun drawRouteOnMap() {
        if (mapView == null) return

        if (routePolyline != null) {
            mapView?.overlays?.remove(routePolyline)
        }

        routePolyline = Polyline(mapView)
        routePolyline?.color = android.graphics.Color.parseColor("#6C5CE7")
        routePolyline?.width = 8f

        routePoints.forEach { point ->
            routePolyline?.addPoint(point)
        }

        mapView?.overlays?.add(routePolyline)
        mapView?.invalidate()
    }

    private fun checkRouteProgress() {
        if (isNavigating && routePoints.isNotEmpty() && currentLocation != null) {
            val userPoint = GeoPoint(currentLocation!!.latitude, currentLocation!!.longitude)
            val firstRoutePoint = routePoints.firstOrNull()

            firstRoutePoint?.let { routePoint ->
                val distance = calculateDistance(userPoint, routePoint)
                if (distance > 100.0) {
                    Timber.d("User off route, re-routing...")
                    reRoute()
                }
            }
        }
    }

    private fun reRoute() {
        computeRouteAndNavigate()
        Timber.d("Re-routing due to deviation")
    }

    private fun calculateDistance(point1: GeoPoint, point2: GeoPoint): Double {
        val r = 6371.0
        val lat1 = point1.latitude * Math.PI / 180
        val lat2 = point2.latitude * Math.PI / 180
        val deltaLat = (point2.latitude - point1.latitude) * Math.PI / 180
        val deltaLon = (point2.longitude - point1.longitude) * Math.PI / 180

        val a = Math.sin(deltaLat / 2) * Math.sin(deltaLat / 2) +
            Math.cos(lat1) * Math.cos(lat2) * Math.sin(deltaLon / 2) * Math.sin(deltaLon / 2)
        val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))

        return r * c * 1000
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                stopNavigation()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
