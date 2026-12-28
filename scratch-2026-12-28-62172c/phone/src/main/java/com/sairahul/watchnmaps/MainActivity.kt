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
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import org.maplibre.android.MapLibre
import org.maplibre.android.RenderingEngine
import org.maplibre.android.WellKnownTileServer
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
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
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import timber.log.Timber
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

private const val MAP_STYLE_BRIGHT = "https://tiles.openfreemap.org/styles/bright"
private const val MAP_STYLE_DARK = "https://tiles.openfreemap.org/styles/dark"
private const val ROUTE_SOURCE = "mapswear-route"
private const val USER_SOURCE = "mapswear-user"
private const val DEST_SOURCE = "mapswear-destination"
private const val ROUTE_LAYER = "mapswear-route-line"
private const val USER_LAYER = "mapswear-user-dot"
private const val DEST_LAYER = "mapswear-destination-dot"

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
    private var map: MapLibreMap? = null
    private var mapStyle: Style? = null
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
    private var mapReady = false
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
            currentLocation = location
            if (firstGpsFix && destination == null) {
                map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(location.latitude, location.longitude), 16.5))
                firstGpsFix = false
            }
            updateMapOverlays()
            if (isNavigating) map?.animateCamera(CameraUpdateFactory.newLatLng(LatLng(location.latitude, location.longitude)))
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
        HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", "MapsWear/1.5 (https://github.com/SaiRahul-22/Claude_watchmaps)").build())
        }.build())
        MapLibre.getInstance(this, null, WellKnownTileServer.MapLibre, RenderingEngine.Type.OPENGL)
        setContentView(R.layout.activity_main)
        root = findViewById(R.id.activityMain)
        searchBar = findViewById(R.id.searchBar)
        routePanel = findViewById(R.id.routePanel)
        mapView = findViewById(R.id.mapView)
        mapView.onCreate(savedInstanceState)
        mapView.getMapAsync { mapInstance ->
            map = mapInstance
            mapInstance.uiSettings.isCompassEnabled = true
            mapInstance.uiSettings.isRotateGesturesEnabled = true
            mapInstance.uiSettings.isTiltGesturesEnabled = true
            mapInstance.cameraPosition = CameraPosition.Builder()
                .target(LatLng(20.5937, 78.9629)).zoom(5.5).build()
            loadMapStyle()
        }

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

    private fun loadMapStyle() {
        val styleUrl = if (isDarkMode) MAP_STYLE_DARK else MAP_STYLE_BRIGHT
        map?.setStyle(Style.Builder().fromUri(styleUrl)) { style ->
            mapStyle = style
            mapReady = true
            addMapLayers(style)
            updateMapOverlays()
            if (destination == null) currentLocation?.let { location ->
                map?.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(location.latitude, location.longitude), 16.5))
            }
        }
    }

    private fun addMapLayers(style: Style) {
        if (style.getSource(USER_SOURCE) == null) style.addSource(GeoJsonSource(USER_SOURCE, "{\"type\":\"FeatureCollection\",\"features\":[]}"))
        if (style.getSource(DEST_SOURCE) == null) style.addSource(GeoJsonSource(DEST_SOURCE, "{\"type\":\"FeatureCollection\",\"features\":[]}"))
        if (style.getSource(ROUTE_SOURCE) == null) {
            style.addSource(GeoJsonSource(ROUTE_SOURCE, "{\"type\":\"FeatureCollection\",\"features\":[]}"))
        }
        if (style.getLayer(ROUTE_LAYER) == null) {
            style.addLayer(LineLayer(ROUTE_LAYER, ROUTE_SOURCE).withProperties(
                lineColor("#1A73E8"), lineWidth(5.5f),
                lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)
            ))
        }
        if (style.getLayer(USER_LAYER) == null) {
            style.addLayer(CircleLayer(USER_LAYER, USER_SOURCE).withProperties(
                circleRadius(7f), circleColor("#4285F4"), circleStrokeColor("#FFFFFF"), circleStrokeWidth(2.5f)
            ))
        }
        if (style.getLayer(DEST_LAYER) == null) {
            style.addLayer(CircleLayer(DEST_LAYER, DEST_SOURCE).withProperties(
                circleRadius(8f), circleColor("#EA4335"), circleStrokeColor("#FFFFFF"), circleStrokeWidth(2.5f)
            ))
        }
    }

    private fun updateMapOverlays() {
        if (!mapReady) return
        val style = mapStyle ?: return
        currentLocation?.let { location ->
            style.getSourceAs<GeoJsonSource>(USER_SOURCE)?.setGeoJson(
                Feature.fromGeometry(Point.fromLngLat(location.longitude, location.latitude))
            )
        }
        destination?.let { point ->
            style.getSourceAs<GeoJsonSource>(DEST_SOURCE)?.setGeoJson(
                Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude))
            )
        } ?: run {
            style.getSourceAs<GeoJsonSource>(DEST_SOURCE)?.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[]}")
        }
        if (routePoints.size >= 2) {
            val line = LineString.fromLngLats(routePoints.map { Point.fromLngLat(it.longitude, it.latitude) })
            style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)?.setGeoJson(Feature.fromGeometry(line))
        } else {
            style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)?.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[]}")
        }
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
    private data class GeoPoint(val latitude: Double, val longitude: Double)

    private fun requestLocationPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1001)
        } else startLocationUpdates()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startLocationUpdates()
        else if (requestCode == 1001) Toast.makeText(this, "Allow precise location to use navigation", Toast.LENGTH_LONG).show()
    }

    private fun startLocationUpdates() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        fusedLocationClient.requestLocationUpdates(locationRequest, locationCallback, mainLooper)
        fusedLocationClient.lastLocation.addOnSuccessListener { location ->
            location?.let {
                currentLocation = it
                updateMapOverlays()
                if (destination == null) map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(it.latitude, it.longitude), 16.5))
                firstGpsFix = false
            }
        }
    }

    private fun recenterOnMe() {
        val location = currentLocation
        if (location == null) {
            Toast.makeText(this, "Waiting for GPS location…", Toast.LENGTH_SHORT).show()
            startLocationUpdates()
            return
        }
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(location.latitude, location.longitude), 17.0))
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
        updateMapOverlays()
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(place.lat, place.lon), 15.5))
        routeInfo.text = "Finding route from your location…"
        if (currentLocation != null) computeRouteAndDisplay()
        else routeInfo.text = "Getting your location to calculate a route…"
    }

    private fun startNavigation() {
        if (destination == null) {
            Toast.makeText(this, "Search and select a destination first", Toast.LENGTH_SHORT).show()
            return
        }
        if (currentLocation == null) {
            Toast.makeText(this, "Waiting for GPS location…", Toast.LENGTH_SHORT).show()
            startLocationUpdates()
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
        if (watchConnected) syncNavigationToWatch() else connectToWatch()
        val bounds = LatLngBounds.Builder().apply {
            routePoints.forEach { include(LatLng(it.latitude, it.longitude)) }
        }.build()
        val here = currentLocation
        if (here != null) map?.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(here.latitude, here.longitude)).zoom(16.5).tilt(42.0).build()))
        else map?.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, 88))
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
        loadMapStyle()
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

    override fun onStart() { super.onStart(); mapView.onStart() }
    override fun onResume() {
        super.onResume()
        mapView.onResume()
        mainHandler.removeCallbacks(phoneHeartbeat)
        mainHandler.post(phoneHeartbeat)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) startLocationUpdates()
    }
    override fun onPause() { mainHandler.removeCallbacks(phoneHeartbeat); super.onPause(); mapView.onPause(); fusedLocationClient.removeLocationUpdates(locationCallback) }
    override fun onStop() { super.onStop(); mapView.onStop() }
    override fun onLowMemory() { super.onLowMemory(); mapView.onLowMemory() }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); mapView.onSaveInstanceState(outState) }
    override fun onDestroy() {
        super.onDestroy()
        searchTask?.let { mainHandler.removeCallbacks(it) }
        fusedLocationClient.removeLocationUpdates(locationCallback)
        mapView.onDestroy()
    }
}