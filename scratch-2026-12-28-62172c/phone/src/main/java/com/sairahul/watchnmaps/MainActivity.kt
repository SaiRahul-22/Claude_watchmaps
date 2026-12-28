package com.sairahul.watchnmaps

import android.Manifest
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*
import com.google.android.gms.tasks.CancellationTokenSource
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
    private lateinit var root: View
    private lateinit var searchBar: View
    private lateinit var routePanel: View
    private lateinit var darkButton: Button
    private var destinationMarker: Marker? = null
    private var userMarker: Marker? = null
    private var routePolyline: Polyline? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private var currentLocation: Location? = null
    private var destination: GeoPoint? = null
    private var destinationName = ""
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
    private var isDarkMode = false
    private var firstGpsFix = true
    private val phoneHeartbeat = object : Runnable {
        override fun run() {
            if (watchConnected) watchDataLayer.sendJson("""{"type":"phone_heartbeat"}""")
            mainHandler.postDelayed(this, 3000L)
        }
    }

    private val locationRequest = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2500L)
        .setMinUpdateIntervalMillis(1200L)
        .build()

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val location = result.lastLocation ?: return
            acceptLocation(location)
            if (isNavigating) mapView.controller.animateTo(GeoPoint(location.latitude, location.longitude))
            if (destination != null && routePoints.isEmpty() && !routeRequestInFlight) computeRouteAndDisplay()
            if (watchConnected) watchDataLayer.sendLocation(location)
            if (isNavigating && destination != null && routePoints.isNotEmpty()) {
                val currentPoint = GeoPoint(location.latitude, location.longitude)
                if (distanceMeters(currentPoint, destination!!) < 35.0) {
                    isNavigating = false
                    setNavigationButtons(false)
                    if (watchConnected) watchDataLayer.sendJson("""{"type":"navigation_stop"}""")
                    routeInfo.text = "Arrived at $destinationName"
                    Toast.makeText(this@MainActivity, "You have arrived", Toast.LENGTH_LONG).show()
                } else {
                    updateNavigationProgress()
                    val nearest = routePoints.minOfOrNull { distanceMeters(currentPoint, it) } ?: 0.0
                    val now = System.currentTimeMillis()
                    if (nearest > 70.0 && now - lastRerouteAt > 15000L && !routeRequestInFlight) {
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
        Configuration.getInstance().userAgentValue = "MapsWear/1.6 (https://github.com/SaiRahul-22/Claude_watchmaps)"
        mapView = findViewById(R.id.mapView)
        mapView.setTileSource(XYTileSource(
            "MapsWear-HOT", 1, 20, 256, ".png",
            arrayOf(
                "https://a.tile.openstreetmap.fr/hot/",
                "https://b.tile.openstreetmap.fr/hot/",
                "https://c.tile.openstreetmap.fr/hot/"
            )
        ))
        mapView.setMultiTouchControls(true)
        mapView.setBuiltInZoomControls(false)
        mapView.setMinZoomLevel(3.0)
        mapView.setMaxZoomLevel(20.0)
        mapView.controller.setZoom(5.5)
        mapView.controller.setCenter(GeoPoint(20.5937, 78.9629))

        root = findViewById(R.id.activityMain)
        searchBar = findViewById(R.id.searchBar)
        routePanel = findViewById(R.id.routePanel)
        statusText = findViewById(R.id.connectionStatus)
        routeInfo = findViewById(R.id.routeInfo)
        searchInput = findViewById(R.id.searchInput)
        suggestions = findViewById(R.id.suggestionsContainer)
        darkButton = findViewById(R.id.btnDarkMode)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        watchDataLayer = AndroidWearableDataLayer(this)
        isDarkMode = getSharedPreferences("mapswear", MODE_PRIVATE).getBoolean("dark_mode", false)
        applyTheme()

        findViewById<View>(R.id.btnConnectWatch).setOnClickListener { connectToWatch() }
        findViewById<View>(R.id.btnStartNav).setOnClickListener { startNavigation() }
        findViewById<View>(R.id.btnStopNav).setOnClickListener { stopNavigation() }
        findViewById<View>(R.id.btnMyLocation).setOnClickListener { recenterOnMe() }
        darkButton.setOnClickListener { toggleDarkMode() }
        setupPlaceSearch()
        requestLocationPermission()
    }

    private fun updateMapOverlays() {
        val location = currentLocation
        if (location != null) updateUserMarker(location)

        val destinationPoint = destination
        if (destinationPoint != null) {
            if (destinationMarker == null) {
                destinationMarker = Marker(mapView).apply {
                    title = destinationName
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                }
                mapView.overlays.add(destinationMarker)
            }
            destinationMarker?.position = destinationPoint
            destinationMarker?.title = destinationName
        } else {
            destinationMarker?.let { mapView.overlays.remove(it) }
            destinationMarker = null
        }

        if (routePoints.size >= 2) {
            routePolyline?.let { mapView.overlays.remove(it) }
            routePolyline = Polyline().apply {
                color = android.graphics.Color.rgb(26, 115, 232)
                width = 11f
                setPoints(routePoints)
            }
            mapView.overlays.add(routePolyline)
        } else {
            routePolyline?.let { mapView.overlays.remove(it) }
            routePolyline = null
        }
        mapView.invalidate()
    }

    private fun updateUserMarker(location: Location) {
        val point = GeoPoint(location.latitude, location.longitude)
        if (userMarker == null) {
            userMarker = Marker(mapView).apply {
                title = "Your location"
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            }
            mapView.overlays.add(userMarker)
        }
        userMarker?.position = point
        mapView.invalidate()
    }

    private fun setupPlaceSearch() {
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (suppressSearch) return
                searchSequence++
                searchTask?.let { mainHandler.removeCallbacks(it) }
                val query = s?.toString()?.trim().orEmpty()
                if (query.length < 2) {
                    suggestions.removeAllViews()
                    suggestions.visibility = View.GONE
                    return
                }
                val sequence = searchSequence
                val task = Runnable { fetchPlaceSuggestions(query, sequence) }
                searchTask = task
                mainHandler.postDelayed(task, 550L)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val first = suggestions.getChildAt(0)
                if (first != null) first.performClick() else fetchPlaceSuggestions(searchInput.text.toString(), searchSequence)
                true
            } else false
        }
    }

    private fun fetchPlaceSuggestions(query: String, sequence: Int) {
        Thread {
            try {
                val encoded = URLEncoder.encode(query, "UTF-8")
                val loc = currentLocation
                val bias = if (loc != null) "&lat=${loc.latitude}&lon=${loc.longitude}" else ""
                val url = "https://photon.komoot.io/api/?q=$encoded&limit=8&lang=en$bias"
                val request = Request.Builder().url(url).header("User-Agent", "MapsWear/1.5 (https://github.com/SaiRahul-22/Claude_watchmaps)").build()
                val places = http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IllegalStateException("Search service HTTP ${response.code}")
                    val features = JsonParser.parseString(response.body?.string() ?: "{}").asJsonObject.getAsJsonArray("features")
                    (0 until features.size()).mapNotNull { i ->
                        val feature = features[i].asJsonObject
                        val coords = feature.getAsJsonObject("geometry").getAsJsonArray("coordinates")
                        val props = feature.getAsJsonObject("properties")
                        fun prop(key: String) = props.get(key)?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
                        val title = prop("name") ?: prop("street") ?: prop("city") ?: prop("locality")
                        val subtitle = listOfNotNull(prop("housenumber"), prop("street"), prop("district"), prop("city"), prop("state"), prop("country"))
                            .distinct().joinToString(", ")
                        if (title.isNullOrBlank() || coords.size() < 2) null
                        else PlaceResult(title, subtitle, coords[1].asDouble, coords[0].asDouble)
                    }
                }
                val finalPlaces = if (places.isNotEmpty()) places else geocoderFallback(query)
                runOnUiThread { if (sequence == searchSequence) showSuggestions(finalPlaces) }
            } catch (error: Exception) {
                Timber.e(error, "Photon search failed")
                val fallback = runCatching { geocoderFallback(query) }.getOrDefault(emptyList())
                runOnUiThread {
                    if (sequence == searchSequence) {
                        showSuggestions(fallback)
                        if (fallback.isEmpty()) statusText.text = "Search unavailable. Check internet and try again."
                    }
                }
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun geocoderFallback(query: String): List<PlaceResult> {
        if (!Geocoder.isPresent()) return emptyList()
        val addresses = Geocoder(this, Locale.getDefault()).getFromLocationName(query, 6).orEmpty()
        return addresses.mapNotNull { address ->
            if (!address.hasLatitude() || !address.hasLongitude()) null
            else PlaceResult(
                address.featureName ?: address.getAddressLine(0) ?: query,
                address.getAddressLine(0) ?: "",
                address.latitude, address.longitude
            )
        }
    }

    private fun showSuggestions(results: List<PlaceResult>) {
        suggestions.removeAllViews()
        if (results.isEmpty()) {
            suggestions.visibility = View.GONE
            return
        }
        results.forEach { place ->
            val row = TextView(this).apply {
                text = if (place.subtitle.isBlank()) "⌖  ${place.name}" else "⌖  ${place.name}\n   ${place.subtitle}"
                textSize = 14f
                setTextColor(if (isDarkMode) 0xFFE8EAED.toInt() else 0xFF202124.toInt())
                setPadding(18, 13, 18, 13)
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
            val line = View(this).apply { setBackgroundColor(if (isDarkMode) 0xFF3C4043.toInt() else 0xFFE8EAED.toInt()) }
            suggestions.addView(line, LinearLayout.LayoutParams(-1, 1))
        }
        suggestions.visibility = View.VISIBLE
    }

    private data class PlaceResult(val name: String, val subtitle: String, val lat: Double, val lon: Double)

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun requestLocationPermission() {
        if (!hasLocationPermission()) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1001)
        } else startLocationUpdates()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001 && grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
            startLocationUpdates()
            requestCurrentLocation { }
        } else if (requestCode == 1001) {
            routeInfo.text = "Location permission is required to show your position and calculate routes."
            Toast.makeText(this, "Allow location access to use MapsWear", Toast.LENGTH_LONG).show()
        }
    }

    private fun startLocationUpdates() {
        if (!hasLocationPermission()) return
        try {
            fusedLocationClient.requestLocationUpdates(locationRequest, locationCallback, mainLooper)
                .addOnFailureListener { error ->
                    Timber.e(error, "Location updates could not start")
                    runOnUiThread { routeInfo.text = "Location unavailable. Check Android location settings." }
                }
            fusedLocationClient.lastLocation.addOnSuccessListener { location ->
                if (location != null) acceptLocation(location)
            }
        } catch (error: SecurityException) {
            Timber.e(error, "Location permission changed")
        }
    }

    private fun acceptLocation(location: Location) {
        currentLocation = location
        updateMapOverlays()
        if (destination == null && firstGpsFix) {
            mapView.controller.animateTo(GeoPoint(location.latitude, location.longitude))
            mapView.controller.setZoom(16.5)
        }
        firstGpsFix = false
        if (destination != null && routePoints.isEmpty() && !routeRequestInFlight) computeRouteAndDisplay()
        if (watchConnected) watchDataLayer.sendLocation(location)
    }

    private fun requestCurrentLocation(onReady: (Location) -> Unit) {
        if (!hasLocationPermission()) {
            requestLocationPermission()
            routeInfo.text = "Allow location access to find your current position."
            return
        }
        routeInfo.text = "Getting your current location…"
        try {
            fusedLocationClient.getCurrentLocation(
                Priority.PRIORITY_HIGH_ACCURACY,
                CancellationTokenSource().token
            ).addOnSuccessListener { fresh ->
                if (fresh != null) {
                    acceptLocation(fresh)
                    onReady(fresh)
                } else {
                    fusedLocationClient.lastLocation.addOnSuccessListener { cached ->
                        if (cached != null) {
                            acceptLocation(cached)
                            onReady(cached)
                        } else {
                            startLocationUpdates()
                            routeInfo.text = "Waiting for a GPS fix. Keep location enabled and try again."
                            Toast.makeText(this, "Waiting for GPS. Try again outdoors or near a window.", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }.addOnFailureListener { error ->
                Timber.e(error, "Unable to get current location")
                startLocationUpdates()
                routeInfo.text = "Couldn't get location. Check Android location settings and try again."
            }
        } catch (error: SecurityException) {
            Timber.e(error, "Location permission missing")
            routeInfo.text = "Allow location access to use navigation."
        }
    }

    private fun recenterOnMe() {
        val location = currentLocation
        if (location != null) {
            mapView.controller.animateTo(GeoPoint(location.latitude, location.longitude))
            mapView.controller.setZoom(17.0)
        } else {
            requestCurrentLocation { fresh ->
                mapView.controller.animateTo(GeoPoint(fresh.latitude, fresh.longitude))
                mapView.controller.setZoom(17.0)
            }
        }
    }

    private fun connectToWatch(onConnected: (() -> Unit)? = null) {
        statusText.text = "Connecting to watch…"
        watchDataLayer.connectToWatch { connected, message ->
            runOnUiThread {
                watchConnected = connected
                statusText.text = message
                if (!connected) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                else {
                    watchDataLayer.sendJson("""{"type":"map_theme","dark":$isDarkMode}""")
                    currentLocation?.let { watchDataLayer.sendLocation(it) }
                    if (isNavigating && routePoints.isNotEmpty()) syncNavigationToWatch()
                    onConnected?.invoke()
                }
            }
        }
    }

    private fun selectDestination(place: PlaceResult) {
        destination = GeoPoint(place.lat, place.lon)
        destinationName = listOf(place.name, place.subtitle).filter { it.isNotBlank() }.distinct().joinToString(", ")
        routePoints = emptyList()
        routeRequestInFlight = false
        routeSequence++
        destinationMarker?.let { mapView.overlays.remove(it) }
        destinationMarker = Marker(mapView).apply {
            position = destination!!
            title = destinationName
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        }
        mapView.overlays.add(destinationMarker)
        mapView.controller.animateTo(destination!!)
        mapView.controller.setZoom(15.5)
        updateMapOverlays()
        routeInfo.text = "Finding route from your location…"
        if (currentLocation != null) computeRouteAndDisplay()
        else requestCurrentLocation {
            if (destination != null && !routeRequestInFlight) computeRouteAndDisplay()
        }
    }

    private fun startNavigation() {
        if (destination == null) {
            Toast.makeText(this, "Search and select a destination first", Toast.LENGTH_SHORT).show()
            return
        }
        if (currentLocation == null) {
            requestCurrentLocation {
                if (destination != null) computeRouteAndDisplay { beginNavigation() }
            }
            return
        }
        if (routePoints.isEmpty() || routeRequestInFlight) {
            routeInfo.text = "Calculating route…"
            computeRouteAndDisplay { beginNavigation() }
        } else beginNavigation()
    }

    private fun beginNavigation() {
        if (routePoints.size < 2) {
            routeInfo.text = "No route available for this destination"
            return
        }
        isNavigating = true
        setNavigationButtons(true)
        updateNavigationProgress()
        if (watchConnected) syncNavigationToWatch()
        else connectToWatch { syncNavigationToWatch() }
        if (routePoints.isNotEmpty()) {
            mapView.zoomToBoundingBox(BoundingBox.fromGeoPoints(routePoints), true, 88)
        }
    }

    private fun syncNavigationToWatch() {
        val location = currentLocation ?: return
        val dest = destination ?: return
        if (!watchConnected) return
        watchDataLayer.sendNavigationBundle(
            routePoints.map { it.latitude to it.longitude }, location.latitude, location.longitude,
            dest.latitude, dest.longitude, destinationName,
            routeDistanceMeters, routeDurationSeconds
        )
    }

    private fun updateNavigationProgress() {
        val location = currentLocation ?: return
        if (routePoints.isEmpty()) return
        val current = GeoPoint(location.latitude, location.longitude)
        var nearestIndex = 0
        var nearestDistance = Double.MAX_VALUE
        routePoints.forEachIndexed { index, point ->
            val distance = distanceMeters(current, point)
            if (distance < nearestDistance) { nearestDistance = distance; nearestIndex = index }
        }
        var remaining = nearestDistance
        for (i in nearestIndex until routePoints.lastIndex) remaining += distanceMeters(routePoints[i], routePoints[i + 1])
        val ratio = if (routeDistanceMeters > 0) (remaining / routeDistanceMeters).coerceIn(0.0, 1.0) else 1.0
        val seconds = routeDurationSeconds * ratio
        val eta = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(System.currentTimeMillis() + seconds.toLong() * 1000L))
        routeInfo.text = "${formatDistance(remaining)} remaining  ·  ${formatDuration(seconds)}  ·  ETA $eta"
    }

    private fun stopNavigation() {
        isNavigating = false
        setNavigationButtons(false)
        if (watchConnected) watchDataLayer.sendJson("""{"type":"navigation_stop"}""")
        routeInfo.text = if (routePoints.isNotEmpty()) "${formatDistance(routeDistanceMeters)}  ·  ${formatDuration(routeDurationSeconds)}" else "Search for a place to get directions"
    }

    private fun setNavigationButtons(active: Boolean) {
        findViewById<View>(R.id.btnStartNav).visibility = if (active) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnStopNav).visibility = if (active) View.VISIBLE else View.GONE
    }

    private fun computeRouteAndDisplay(onReady: (() -> Unit)? = null) {
        val origin = currentLocation ?: run { routeInfo.text = "Waiting for GPS location…"; return }
        val dest = destination ?: return
        val requestId = ++routeSequence
        routeRequestInFlight = true
        val url = "https://router.project-osrm.org/route/v1/driving/${origin.longitude},${origin.latitude};${dest.longitude},${dest.latitude}?overview=full&geometries=geojson&steps=true"
        Thread {
            try {
                val request = Request.Builder().url(url).header("User-Agent", "MapsWear/1.5").build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IllegalStateException("Routing service HTTP ${response.code}")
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
                        if (requestId != routeSequence) return@runOnUiThread
                        routeRequestInFlight = false
                        routePoints = points
                        routeDistanceMeters = distance
                        routeDurationSeconds = duration
                        updateMapOverlays()
                        routeInfo.text = "${formatDistance(distance)}  ·  ${formatDuration(duration)}"
                        if (isNavigating) { updateNavigationProgress(); syncNavigationToWatch() }
                        onReady?.invoke()
                    }
                }
            } catch (error: Exception) {
                Timber.e(error, "Route request failed")
                runOnUiThread {
                    if (requestId == routeSequence) {
                        routeRequestInFlight = false
                        routeInfo.text = "Couldn't calculate route. Check connection or choose another place."
                        Toast.makeText(this, error.localizedMessage ?: "Route failed", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }

    private fun toggleDarkMode() {
        isDarkMode = !isDarkMode
        getSharedPreferences("mapswear", MODE_PRIVATE).edit().putBoolean("dark_mode", isDarkMode).apply()
        applyTheme()
        if (watchConnected) watchDataLayer.sendJson("""{"type":"map_theme","dark":$isDarkMode}""")
    }

    private fun applyTheme() {
        val background = if (isDarkMode) 0xFF202124.toInt() else 0xFFFFFFFF.toInt()
        val foreground = if (isDarkMode) 0xFFE8EAED.toInt() else 0xFF202124.toInt()
        val secondary = if (isDarkMode) 0xFFBDC1C6.toInt() else 0xFF5F6368.toInt()
        root.setBackgroundColor(background)
        searchBar.backgroundTintList = android.content.res.ColorStateList.valueOf(background)
        routePanel.backgroundTintList = android.content.res.ColorStateList.valueOf(background)
        suggestions.backgroundTintList = android.content.res.ColorStateList.valueOf(background)
        findViewById<Button>(R.id.btnMyLocation).backgroundTintList = android.content.res.ColorStateList.valueOf(background)
        searchInput.setTextColor(foreground)
        searchInput.setHintTextColor(secondary)
        routeInfo.setTextColor(foreground)
        statusText.setTextColor(secondary)
        findViewById<TextView>(R.id.mapAttribution).setTextColor(secondary)
        findViewById<TextView>(R.id.mapAttribution).setBackgroundColor(if (isDarkMode) 0xCC202124.toInt() else 0xCCFFFFFF.toInt())
        darkButton.text = if (isDarkMode) "☀" else "☾"
        darkButton.setTextColor(foreground)
        darkButton.backgroundTintList = android.content.res.ColorStateList.valueOf(background)
        findViewById<Button>(R.id.btnConnectWatch).backgroundTintList = android.content.res.ColorStateList.valueOf(if (isDarkMode) 0xFF3C4043.toInt() else 0xFFE8EAED.toInt())
        findViewById<Button>(R.id.btnConnectWatch).setTextColor(foreground)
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
        mainHandler.removeCallbacks(phoneHeartbeat)
        mainHandler.post(phoneHeartbeat)
        if (hasLocationPermission()) startLocationUpdates()
    }

    override fun onPause() {
        mainHandler.removeCallbacks(phoneHeartbeat)
        super.onPause()
        mapView.onPause()
        fusedLocationClient.removeLocationUpdates(locationCallback)
    }

    override fun onDestroy() {
        super.onDestroy()
        searchTask?.let { mainHandler.removeCallbacks(it) }
        fusedLocationClient.removeLocationUpdates(locationCallback)
        mapView.onDetach()
    }
}