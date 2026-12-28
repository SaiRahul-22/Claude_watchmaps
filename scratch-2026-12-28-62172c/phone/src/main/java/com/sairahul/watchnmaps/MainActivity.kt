package com.sairahul.watchnmaps

import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import timber.log.Timber
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {
    private lateinit var mapView: MapView
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var watchDataLayer: AndroidWearableDataLayer
    private lateinit var statusText: TextView
    private lateinit var routeInfo: TextView
    private lateinit var searchInput: EditText
    private lateinit var suggestions: LinearLayout
    private val mainHandler = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private var currentLocation: Location? = null
    private var destination: GeoPoint? = null
    private var destinationName = ""
    private var destinationMarker: Marker? = null
    private var userMarker: Marker? = null
    private var routePolyline: Polyline? = null
    private var routePoints: List<GeoPoint> = emptyList()
    private var routeDistanceMeters = 0.0
    private var routeDurationSeconds = 0.0
    private var isNavigating = false
    private var watchConnected = false
    private var lastRerouteAt = 0L
    private var searchTask: Runnable? = null
    private var searchSequence = 0
    private var suppressSearch = false
    private var routeSequence = 0
    private var routeRequestInFlight = false

    private val locationRequest = LocationRequest.create().apply {
        priority = LocationRequest.PRIORITY_HIGH_ACCURACY
        interval = 3000
        fastestInterval = 1500
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val location = result.lastLocation ?: return
            currentLocation = location
            updateUserMarker(location, firstFix = userMarker == null)
            if (destination != null && routePoints.isEmpty() && !routeRequestInFlight) computeRouteAndDisplay()
            if (watchConnected) watchDataLayer.sendLocation(location)
            if (isNavigating && destination != null && routePoints.isNotEmpty()) {
                val currentPoint = GeoPoint(location.latitude, location.longitude)
                if (distanceMeters(currentPoint, destination!!) < 35) {
                    isNavigating = false
                    setNavigationButtons(false)
                    if (watchConnected) watchDataLayer.sendJson("""{"type":"navigation_stop"}""")
                    routeInfo.text = "Arrived at $destinationName"
                    Toast.makeText(this@MainActivity, "You have arrived", Toast.LENGTH_LONG).show()
                } else {
                    val nearest = routePoints.minOfOrNull { distanceMeters(currentPoint, it) } ?: 0.0
                    val now = System.currentTimeMillis()
                    if (nearest > 70.0 && now - lastRerouteAt > 15000L) {
                        lastRerouteAt = now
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
        Configuration.getInstance().userAgentValue = "MapsWear/1.2 (free personal navigation app; https://github.com/SaiRahul-22/Claude_watchmaps)"
        mapView = findViewById(R.id.mapView)
        mapView.setTileSource(XYTileSource("MapsWear-HOT", 1, 20, 256, ".png", arrayOf("https://a.tile.openstreetmap.fr/hot/", "https://b.tile.openstreetmap.fr/hot/", "https://c.tile.openstreetmap.fr/hot/")))
        mapView.setMultiTouchControls(true)
        mapView.setBuiltInZoomControls(false)
        mapView.setMinZoomLevel(3.0)
        mapView.setMaxZoomLevel(20.0)
        mapView.controller.setZoom(5.5)
        mapView.controller.setCenter(GeoPoint(20.5937, 78.9629))

        statusText = findViewById(R.id.connectionStatus)
        routeInfo = findViewById(R.id.routeInfo)
        searchInput = findViewById(R.id.searchInput)
        suggestions = findViewById(R.id.suggestionsContainer)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        watchDataLayer = AndroidWearableDataLayer(this)

        findViewById<View>(R.id.btnConnectWatch).setOnClickListener { connectToWatch() }
        findViewById<View>(R.id.btnStartNav).setOnClickListener { startNavigation() }
        findViewById<View>(R.id.btnStopNav).setOnClickListener { stopNavigation() }
        findViewById<View>(R.id.btnMyLocation).setOnClickListener { recenterOnMe() }
        setupPlaceSearch()
        requestLocationPermission()
    }

    private fun setupPlaceSearch() {
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (suppressSearch) return
                searchSequence++
                searchTask?.let { mainHandler.removeCallbacks(it) }
                val query = s?.toString()?.trim().orEmpty()
                if (query.length < 3) {
                    suggestions.removeAllViews()
                    suggestions.visibility = View.GONE
                    return
                }
                val sequence = searchSequence
                val task = Runnable { fetchPlaceSuggestions(query, sequence) }
                searchTask = task
                // Photon is a community demo endpoint: debounce and limit requests to about one per second.
                mainHandler.postDelayed(task, 1000L)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun fetchPlaceSuggestions(query: String, sequence: Int) {
        Thread {
            try {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val loc = currentLocation
                val bias = if (loc != null) "&lat=${loc.latitude}&lon=${loc.longitude}" else ""
                val url = "https://photon.komoot.io/api/?q=$encoded&limit=6$bias"
                val request = Request.Builder().url(url).header("User-Agent", "MapsWear/1.2 (personal navigation app)").build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IllegalStateException("Place search returned HTTP ${response.code}")
                    val features = JsonParser.parseString(response.body?.string() ?: "{}").asJsonObject.getAsJsonArray("features")
                    val results = (0 until features.size()).mapNotNull { i ->
                        val feature = features[i].asJsonObject
                        val coords = feature.getAsJsonObject("geometry").getAsJsonArray("coordinates")
                        val props = feature.getAsJsonObject("properties")
                        val name = listOf("name", "street", "housenumber", "city", "state", "country")
                            .mapNotNull { key -> props.get(key)?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() } }
                            .distinct().joinToString(", ")
                        if (name.isBlank() || coords.size() < 2) null
                        else PlaceResult(name, coords[1].asDouble, coords[0].asDouble)
                    }
                    runOnUiThread {
                        if (sequence == searchSequence) showSuggestions(results)
                    }
                }
            } catch (error: Exception) {
                Timber.e(error, "Place suggestions failed")
                runOnUiThread {
                    if (sequence == searchSequence) {
                        suggestions.removeAllViews()
                        suggestions.visibility = View.GONE
                        statusText.text = "Search unavailable. Check internet and try again."
                    }
                }
            }
        }.start()
    }

    private fun showSuggestions(results: List<PlaceResult>) {
        suggestions.removeAllViews()
        if (results.isEmpty()) {
            suggestions.visibility = View.GONE
            return
        }
        results.forEach { place ->
            val row = TextView(this).apply {
                text = "⌖   ${place.name}"
                textSize = 14f
                setTextColor(android.graphics.Color.rgb(32, 33, 36))
                setPadding(18, 14, 18, 14)
                isClickable = true
                setOnClickListener {
                    suppressSearch = true
                    searchInput.setText(place.name)
                    suppressSearch = false
                    suggestions.visibility = View.GONE
                    selectDestination(place)
                }
            }
            suggestions.addView(row)
            val line = View(this).apply { setBackgroundColor(0xFFE8EAED.toInt()) }
            suggestions.addView(line, LinearLayout.LayoutParams(-1, 1))
        }
        suggestions.visibility = View.VISIBLE
    }

    private data class PlaceResult(val name: String, val lat: Double, val lon: Double)

    private fun requestLocationPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1001)
        } else startLocationUpdates()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startLocationUpdates()
        else if (requestCode == 1001) Toast.makeText(this, "Allow location permission to use navigation", Toast.LENGTH_LONG).show()
    }

    private fun startLocationUpdates() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        fusedLocationClient.requestLocationUpdates(locationRequest, locationCallback, mainLooper)
        fusedLocationClient.lastLocation.addOnSuccessListener { location ->
            location?.let {
                currentLocation = it
                updateUserMarker(it, firstFix = userMarker == null)
            }
        }
    }

    private fun updateUserMarker(location: Location, firstFix: Boolean = false) {
        val point = GeoPoint(location.latitude, location.longitude)
        if (userMarker == null) {
            userMarker = Marker(mapView).apply {
                title = "Your location"
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            }
            mapView.overlays.add(userMarker)
        }
        userMarker?.position = point
        if (firstFix && destination == null) mapView.controller.animateTo(point)
        mapView.invalidate()
    }

    private fun recenterOnMe() {
        val location = currentLocation
        if (location == null) {
            Toast.makeText(this, "Waiting for your GPS location…", Toast.LENGTH_SHORT).show()
            startLocationUpdates()
            return
        }
        mapView.controller.animateTo(GeoPoint(location.latitude, location.longitude))
        mapView.controller.setZoom(17.0)
    }

    private fun connectToWatch(onConnected: (() -> Unit)? = null) {
        statusText.text = "Connecting to watch…"
        watchDataLayer.connectToWatch { connected, message ->
            runOnUiThread {
                watchConnected = connected
                statusText.text = message
                if (!connected) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                else {
                    currentLocation?.let { watchDataLayer.sendLocation(it) }
                    if (isNavigating && routePoints.isNotEmpty()) syncNavigationToWatch()
                    onConnected?.invoke()
                }
            }
        }
    }

    private fun selectDestination(place: PlaceResult) {
        destination = GeoPoint(place.lat, place.lon)
        destinationName = place.name
        destinationMarker?.let { mapView.overlays.remove(it) }
        destinationMarker = Marker(mapView).apply {
            position = destination!!
            title = place.name
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        }
        mapView.overlays.add(destinationMarker)
        mapView.controller.animateTo(destination)
        mapView.invalidate()
        routePoints = emptyList()
        if (currentLocation != null) computeRouteAndDisplay()
        else routeInfo.text = "Getting your location to calculate a route…"
    }

    private fun startNavigation() {
        if (destination == null) {
            Toast.makeText(this, "Search and choose a destination first", Toast.LENGTH_SHORT).show()
            return
        }
        if (currentLocation == null) {
            Toast.makeText(this, "Waiting for GPS location…", Toast.LENGTH_SHORT).show()
            startLocationUpdates()
            return
        }
        if (routePoints.isEmpty()) {
            routeInfo.text = "Calculating route…"
            computeRouteAndDisplay { beginNavigation() }
        } else beginNavigation()
    }

    private fun beginNavigation() {
        isNavigating = true
        setNavigationButtons(true)
        syncNavigationToWatch()
        val eta = System.currentTimeMillis() + routeDurationSeconds.toLong() * 1000L
        val etaText = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(eta))
        routeInfo.text = "${formatDistance(routeDistanceMeters)}  •  ${formatDuration(routeDurationSeconds)}  •  Arrive $etaText"
        mapView.zoomToBoundingBox(BoundingBox.fromGeoPoints(routePoints), true, 90)
        if (!watchConnected) connectToWatch()
    }

    private fun syncNavigationToWatch() {
        val location = currentLocation ?: return
        val dest = destination ?: return
        if (!watchConnected) return
        watchDataLayer.sendNavigationBundle(
            routePoints, location.latitude, location.longitude,
            dest.latitude, dest.longitude, destinationName,
            routeDistanceMeters, routeDurationSeconds
        )
    }

    private fun stopNavigation() {
        isNavigating = false
        setNavigationButtons(false)
        if (watchConnected) watchDataLayer.sendJson("""{"type":"navigation_stop"}""")
        routeInfo.text = if (destinationName.isNotBlank()) destinationName else "Choose a destination to see the route"
        mapView.invalidate()
    }

    private fun setNavigationButtons(active: Boolean) {
        findViewById<View>(R.id.btnStartNav).visibility = if (active) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnStopNav).visibility = if (active) View.VISIBLE else View.GONE
    }

    private fun computeRouteAndDisplay(onReady: (() -> Unit)? = null) {
        val origin = currentLocation ?: run {
            routeInfo.text = "Waiting for GPS location…"
            return
        }
        val dest = destination ?: return
        val requestId = ++routeSequence
        routeRequestInFlight = true
        val url = "https://router.project-osrm.org/route/v1/driving/${origin.longitude},${origin.latitude};${dest.longitude},${dest.latitude}?overview=full&geometries=geojson&steps=true"
        Thread {
            try {
                val request = Request.Builder().url(url).header("User-Agent", "MapsWear/1.2").build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IllegalStateException("Routing returned HTTP ${response.code}")
                    val json = JsonParser.parseString(response.body?.string() ?: "{}").asJsonObject
                    val routes = json.getAsJsonArray("routes")
                    if (routes.size() == 0) throw IllegalStateException("No drivable route found")
                    val route = routes[0].asJsonObject
                    val coords = route.getAsJsonObject("geometry").getAsJsonArray("coordinates")
                    val points = (0 until coords.size()).map { i ->
                        val pair = coords[i].asJsonArray
                        GeoPoint(pair[1].asDouble, pair[0].asDouble)
                    }
                    val distance = route.get("distance").asDouble
                    val duration = route.get("duration").asDouble
                    runOnUiThread {
                        routeRequestInFlight = false
                        if (requestId != routeSequence) return@runOnUiThread
                        routePoints = points
                        routeDistanceMeters = distance
                        routeDurationSeconds = duration
                        drawRoute()
                        routeInfo.text = "${formatDistance(distance)}  •  ${formatDuration(duration)}"
                        if (isNavigating) syncNavigationToWatch()
                        onReady?.invoke()
                    }
                }
            } catch (error: Exception) {
                Timber.e(error, "Route request failed")
                runOnUiThread {
                    routeRequestInFlight = false
                    if (requestId == routeSequence) {
                        routeInfo.text = "Couldn't calculate route. Try another destination."
                        Toast.makeText(this, error.localizedMessage ?: "Route failed", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }

    private fun drawRoute() {
        routePolyline?.let { mapView.overlays.remove(it) }
        routePolyline = Polyline().apply {
            color = android.graphics.Color.rgb(26, 115, 232)
            width = 11f
            setPoints(routePoints)
        }
        mapView.overlays.add(routePolyline)
        if (routePoints.isNotEmpty()) mapView.zoomToBoundingBox(BoundingBox.fromGeoPoints(routePoints), true, 80)
        mapView.invalidate()
    }

    private fun formatDistance(meters: Double): String =
        if (meters >= 1000) String.format(Locale.getDefault(), "%.1f km", meters / 1000.0)
        else String.format(Locale.getDefault(), "%.0f m", meters)

    private fun formatDuration(seconds: Double): String {
        val mins = (seconds / 60.0).toInt().coerceAtLeast(1)
        return if (mins >= 60) "${mins / 60} hr ${mins % 60} min" else "$mins min"
    }

    private fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val results = FloatArray(1)
        Location.distanceBetween(a.latitude, a.longitude, b.latitude, b.longitude, results)
        return results[0].toDouble()
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) startLocationUpdates()
    }

    override fun onPause() {
        super.onPause()
        mapView.onPause()
        fusedLocationClient.removeLocationUpdates(locationCallback)
    }

    override fun onDestroy() {
        super.onDestroy()
        searchTask?.let { mainHandler.removeCallbacks(it) }
        mapView.onDetach()
        fusedLocationClient.removeLocationUpdates(locationCallback)
    }
}