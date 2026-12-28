package com.sairahul.watchnmaps

import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.os.Bundle
import android.view.MenuItem
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import org.osmdroid.config.Configuration
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import timber.log.Timber
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {
    private lateinit var mapView: MapView
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var watchDataLayer: AndroidWearableDataLayer
    private lateinit var statusText: TextView
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private var currentLocation: Location? = null
    private var destination: GeoPoint? = null
    private var destinationMarker: Marker? = null
    private var userMarker: Marker? = null
    private var routePolyline: Polyline? = null
    private var routePoints: List<GeoPoint> = emptyList()
    private var isNavigating = false
    private var watchConnected = false
    private var lastRerouteAt = 0L

    private val locationRequest = LocationRequest.create().apply {
        priority = LocationRequest.PRIORITY_HIGH_ACCURACY
        interval = 5000
        fastestInterval = 2000
    }
    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val location = result.lastLocation ?: return
            currentLocation = location
            updateUserMarker(location)
            if (watchConnected) watchDataLayer.sendLocation(location)
            if (isNavigating && destination != null && routePoints.isNotEmpty()) {
                val currentPoint = GeoPoint(location.latitude, location.longitude)
                if (distanceMeters(currentPoint, destination!!) < 35) {
                    isNavigating = false
                    Toast.makeText(this@MainActivity, "You have arrived", Toast.LENGTH_LONG).show()
                } else {
                    val nearestRouteDistance = routePoints.minOfOrNull { distanceMeters(currentPoint, it) } ?: 0.0
                    val now = System.currentTimeMillis()
                    if (nearestRouteDistance > 70.0 && now - lastRerouteAt > 15000L) {
                        lastRerouteAt = now
                        Toast.makeText(this@MainActivity, "Off route — recalculating…", Toast.LENGTH_SHORT).show()
                        computeRouteAndDisplay()
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Configuration.getInstance().load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
        Configuration.getInstance().userAgentValue = packageName
        supportActionBar?.title = "Watch n Maps"
        mapView = findViewById(R.id.mapView)
        mapView.setMultiTouchControls(true)
        mapView.setBuiltInZoomControls(true)
        mapView.controller.setZoom(16.0)
        statusText = findViewById(R.id.connectionStatus)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        watchDataLayer = AndroidWearableDataLayer(this)

        findViewById<android.view.View>(R.id.btnSearch).setOnClickListener { showSearchDialog() }
        findViewById<android.view.View>(R.id.btnConnectWatch).setOnClickListener { connectToWatch() }
        findViewById<android.view.View>(R.id.btnStartNav).setOnClickListener { startNavigation() }
        findViewById<android.view.View>(R.id.btnStopNav).setOnClickListener { stopNavigation() }
        requestLocationPermission()
    }

    private fun requestLocationPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1001)
        } else startLocationUpdates()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startLocationUpdates()
        else if (requestCode == 1001) Toast.makeText(this, "Location permission is required to show your map position", Toast.LENGTH_LONG).show()
    }

    private fun startLocationUpdates() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        fusedLocationClient.requestLocationUpdates(locationRequest, locationCallback, mainLooper)
        fusedLocationClient.lastLocation.addOnSuccessListener { it?.let { loc -> currentLocation = loc; updateUserMarker(loc) } }
    }

    private fun updateUserMarker(location: Location) {
        val point = GeoPoint(location.latitude, location.longitude)
        if (userMarker == null) {
            userMarker = Marker(mapView).apply { title = "Your location"; setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM) }
            mapView.overlays.add(userMarker)
        }
        userMarker?.position = point
        if (destination == null) mapView.controller.setCenter(point)
        mapView.invalidate()
    }

    private fun connectToWatch() {
        statusText.text = "Connecting to watch…"
        watchDataLayer.connectToWatch { connected, message ->
            runOnUiThread {
                watchConnected = connected
                statusText.text = if (connected) message else message
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                if (connected) {
                    currentLocation?.let { watchDataLayer.sendLocation(it) }
                    if (routePoints.isNotEmpty()) watchDataLayer.sendRouteToWatch(routePoints)
                    destination?.let { watchDataLayer.sendNavigationStart(it.latitude, it.longitude) }
                }
            }
        }
    }

    private fun showSearchDialog() {
        val input = EditText(this).apply { hint = "Search place or address" }
        AlertDialog.Builder(this)
            .setTitle("Find a destination")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Search") { _, _ ->
                val query = input.text.toString().trim()
                if (query.isNotEmpty()) searchPlaces(query)
            }.show()
    }

    private fun searchPlaces(query: String) {
        Toast.makeText(this, "Searching…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val request = Request.Builder()
                    .url("https://nominatim.openstreetmap.org/search?q=$encoded&format=jsonv2&limit=6")
                    .header("User-Agent", "WatchNMaps/1.0 (Android)")
                    .build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IllegalStateException("Search service returned ${response.code}")
                    val array = JsonParser.parseString(response.body?.string() ?: "[]").asJsonArray
                    val results = (0 until array.size()).map { i ->
                        val item = array[i].asJsonObject
                        PlaceResult(item.get("display_name").asString, item.get("lat").asDouble, item.get("lon").asDouble)
                    }
                    runOnUiThread {
                        if (results.isEmpty()) Toast.makeText(this, "No places found. Try a more specific search.", Toast.LENGTH_LONG).show()
                        else AlertDialog.Builder(this).setTitle("Choose destination")
                            .setItems(results.map { it.name }.toTypedArray()) { _, which -> selectDestination(results[which]) }
                            .setNegativeButton("Cancel", null).show()
                    }
                }
            } catch (error: Exception) {
                Timber.e(error, "Place search failed")
                runOnUiThread { Toast.makeText(this, "Search failed: ${error.localizedMessage}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private data class PlaceResult(val name: String, val lat: Double, val lon: Double)

    private fun selectDestination(place: PlaceResult) {
        destination = GeoPoint(place.lat, place.lon)
        destinationMarker?.let { mapView.overlays.remove(it) }
        destinationMarker = Marker(mapView).apply {
            position = destination!!
            title = place.name
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        }
        mapView.overlays.add(destinationMarker)
        mapView.controller.animateTo(destination)
        mapView.invalidate()
        if (currentLocation != null) computeRouteAndDisplay()
        Toast.makeText(this, "Destination selected", Toast.LENGTH_SHORT).show()
    }

    private fun startNavigation() {
        if (destination == null) {
            Toast.makeText(this, "Search and select a destination first", Toast.LENGTH_SHORT).show()
            return
        }
        isNavigating = true
        if (routePoints.isEmpty()) computeRouteAndDisplay()
        destination?.let { watchDataLayer.sendNavigationStart(it.latitude, it.longitude) }
        Toast.makeText(this, "Navigation started", Toast.LENGTH_SHORT).show()
    }

    private fun stopNavigation() {
        isNavigating = false
        routePolyline?.let { mapView.overlays.remove(it) }
        routePolyline = null
        routePoints = emptyList()
        if (watchConnected) watchDataLayer.sendJson("""{"type":"navigation_stop"}""")
        mapView.invalidate()
    }

    private fun computeRouteAndDisplay() {
        val origin = currentLocation ?: run { Toast.makeText(this, "Waiting for GPS location", Toast.LENGTH_SHORT).show(); return }
        val dest = destination ?: return
        // OSRM expects longitude,latitude (not latitude,longitude).
        val url = "https://router.project-osrm.org/route/v1/driving/${origin.longitude},${origin.latitude};${dest.longitude},${dest.latitude}?overview=full&geometries=geojson"
        Thread {
            try {
                val request = Request.Builder().url(url).header("User-Agent", "WatchNMaps/1.0").build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IllegalStateException("Routing service returned ${response.code}")
                    val json = JsonParser.parseString(response.body?.string() ?: "{}").asJsonObject
                    val routes = json.getAsJsonArray("routes")
                    if (routes.size() == 0) throw IllegalStateException("No driving route found")
                    val coordinates = routes[0].asJsonObject.getAsJsonObject("geometry").getAsJsonArray("coordinates")
                    val points = (0 until coordinates.size()).map { i ->
                        val pair = coordinates[i].asJsonArray
                        GeoPoint(pair[1].asDouble, pair[0].asDouble)
                    }
                    runOnUiThread {
                        routePoints = points
                        drawRoute()
                        if (watchConnected) watchDataLayer.sendRouteToWatch(points)
                        if (isNavigating) destination?.let { watchDataLayer.sendNavigationStart(it.latitude, it.longitude) }
                    }
                }
            } catch (error: Exception) {
                Timber.e(error, "Route request failed")
                runOnUiThread { Toast.makeText(this, "Could not build route: ${error.localizedMessage}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun drawRoute() {
        routePolyline?.let { mapView.overlays.remove(it) }
        routePolyline = Polyline().apply {
            color = android.graphics.Color.rgb(108, 92, 231)
            width = 8f
            setPoints(routePoints)
        }
        mapView.overlays.add(routePolyline)
        mapView.invalidate()
    }

    private fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val results = FloatArray(1)
        Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, results)
        return results[0].toDouble()
    }

    override fun onResume() { super.onResume(); mapView.onResume(); if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) startLocationUpdates() }
    override fun onPause() { super.onPause(); mapView.onPause(); fusedLocationClient.removeLocationUpdates(locationCallback) }
    override fun onDestroy() { super.onDestroy(); mapView.onDetach(); fusedLocationClient.removeLocationUpdates(locationCallback) }
    override fun onOptionsItemSelected(item: MenuItem): Boolean = if (item.itemId == android.R.id.home) { stopNavigation(); true } else super.onOptionsItemSelected(item)
}
