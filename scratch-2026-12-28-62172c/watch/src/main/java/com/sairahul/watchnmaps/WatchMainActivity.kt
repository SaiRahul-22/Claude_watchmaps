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
import org.maplibre.android.MapLibre
import org.maplibre.android.RenderingEngine
import org.maplibre.android.WellKnownTileServer
import okhttp3.OkHttpClient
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val WATCH_STYLE_BRIGHT = "https://tiles.openfreemap.org/styles/bright"
private const val WATCH_STYLE_DARK = "https://tiles.openfreemap.org/styles/dark"
private const val WATCH_ROUTE_SOURCE = "mapswear-watch-route"
private const val WATCH_USER_SOURCE = "mapswear-watch-user"
private const val WATCH_DEST_SOURCE = "mapswear-watch-destination"
private const val WATCH_ROUTE_LAYER = "mapswear-watch-route-line"
private const val WATCH_USER_LAYER = "mapswear-watch-user-dot"
private const val WATCH_DEST_LAYER = "mapswear-watch-destination-dot"

class WatchMainActivity : AppCompatActivity() {
    private lateinit var mapView: MapView
    private lateinit var distanceText: TextView
    private lateinit var timeText: TextView
    private lateinit var nextTurnText: TextView
    private lateinit var connectionDot: View
    private var map: MapLibreMap? = null
    private var mapStyle: Style? = null
    private var mapReady = false
    private var isDarkMode = false
    private var routePoints: List<GeoPoint> = emptyList()
    private var userPoint: GeoPoint? = null
    private var destinationPoint: GeoPoint? = null
    private var navigationDistanceMeters = 0.0
    private var navigationDurationSeconds = 0.0
    private var navigating = false
    private var hasPhoneData = false
    private var lastPhoneHeartbeatAt = 0L
    private var messageListener: MessageClient.OnMessageReceivedListener? = null
    private val handler = Handler(Looper.getMainLooper())
    private val connectionPoll = object : Runnable {
        override fun run() {
            refreshPhoneConnectionState()
            handler.postDelayed(this, 2500L)
        }
    }

    private data class GeoPoint(val latitude: Double, val longitude: Double)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("User-Agent", "MapsWear/1.5 (https://github.com/SaiRahul-22/Claude_watchmaps)").build())
        }.build())
        MapLibre.getInstance(this, null, WellKnownTileServer.MapLibre, RenderingEngine.Type.OPENGL)
        setContentView(R.layout.activity_main)
        mapView = findViewById(R.id.mapView)
        mapView.onCreate(savedInstanceState)
        distanceText = findViewById(R.id.distanceText)
        timeText = findViewById(R.id.timeText)
        nextTurnText = findViewById(R.id.nextTurnText)
        connectionDot = findViewById(R.id.connectionDot)
        mapView.getMapAsync { mapInstance ->
            map = mapInstance
            mapInstance.uiSettings.isCompassEnabled = false
            mapInstance.uiSettings.isRotateGesturesEnabled = true
            mapInstance.cameraPosition = CameraPosition.Builder().target(LatLng(20.5937,78.9629)).zoom(4.5).build()
            loadMapStyle()
        }
        messageListener = MessageClient.OnMessageReceivedListener { event ->
            handlePhoneMessage(event.path, event.data)
        }
        Wearable.getMessageClient(this).addListener(messageListener!!)
        setConnectionDot(false)
    }

    private fun loadMapStyle() {
        val uri = if (isDarkMode) WATCH_STYLE_DARK else WATCH_STYLE_BRIGHT
        map?.setStyle(Style.Builder().fromUri(uri)) { style ->
            mapStyle = style
            mapReady = true
            addMapLayers(style)
            updateMapOverlays()
            if (routePoints.size >= 2 && !navigating) fitRoute()
            else if (navigating) userPoint?.let { map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(it.latitude,it.longitude),15.5)) }
            else userPoint?.let { point -> map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(point.latitude,point.longitude),15.5)) }
        }
    }

    private fun addMapLayers(style: Style) {
        if (style.getSource(WATCH_USER_SOURCE) == null) style.addSource(GeoJsonSource(WATCH_USER_SOURCE, "{\"type\":\"FeatureCollection\",\"features\":[]}"))
        if (style.getSource(WATCH_DEST_SOURCE) == null) style.addSource(GeoJsonSource(WATCH_DEST_SOURCE, "{\"type\":\"FeatureCollection\",\"features\":[]}"))
        if (style.getSource(WATCH_ROUTE_SOURCE) == null) {
            val line = LineString.fromLngLats(listOf(Point.fromLngLat(78.9627,20.5937),Point.fromLngLat(78.9628,20.5938)))
            style.addSource(GeoJsonSource(WATCH_ROUTE_SOURCE, "{\"type\":\"FeatureCollection\",\"features\":[]}"))
        }
        if (style.getLayer(WATCH_ROUTE_LAYER) == null) style.addLayer(
            LineLayer(WATCH_ROUTE_LAYER,WATCH_ROUTE_SOURCE).withProperties(
                lineColor("#1A73E8"),lineWidth(4.5f),lineCap(Property.LINE_CAP_ROUND),lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
        if (style.getLayer(WATCH_USER_LAYER) == null) style.addLayer(
            CircleLayer(WATCH_USER_LAYER,WATCH_USER_SOURCE).withProperties(
                circleRadius(6f),circleColor("#4285F4"),circleStrokeColor("#FFFFFF"),circleStrokeWidth(2f)
            )
        )
        if (style.getLayer(WATCH_DEST_LAYER) == null) style.addLayer(
            CircleLayer(WATCH_DEST_LAYER,WATCH_DEST_SOURCE).withProperties(
                circleRadius(7f),circleColor("#EA4335"),circleStrokeColor("#FFFFFF"),circleStrokeWidth(2f)
            )
        )
    }

    private fun updateMapOverlays() {
        if (!mapReady) return
        val style = mapStyle ?: return
        userPoint?.let { point ->
            style.getSourceAs<GeoJsonSource>(WATCH_USER_SOURCE)?.setGeoJson(
                Feature.fromGeometry(Point.fromLngLat(point.longitude,point.latitude))
            )
        }
        destinationPoint?.let { point ->
            style.getSourceAs<GeoJsonSource>(WATCH_DEST_SOURCE)?.setGeoJson(
                Feature.fromGeometry(Point.fromLngLat(point.longitude,point.latitude))
            )
        } ?: run {
            style.getSourceAs<GeoJsonSource>(WATCH_DEST_SOURCE)?.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[]}")
        }
        if (routePoints.size >= 2) {
            val line = LineString.fromLngLats(routePoints.map { Point.fromLngLat(it.longitude,it.latitude) })
            style.getSourceAs<GeoJsonSource>(WATCH_ROUTE_SOURCE)?.setGeoJson(Feature.fromGeometry(line))
        } else {
            style.getSourceAs<GeoJsonSource>(WATCH_ROUTE_SOURCE)?.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[]}")
        }
    }

    private fun handlePhoneMessage(path: String, data: ByteArray) {
        try {
            val json = JsonParser.parseString(String(data, Charsets.UTF_8)).asJsonObject
            val type = json.get("type")?.asString ?: return
            runOnUiThread {
                when (type) {
                    "connection_status" -> {
                        val connected = json.get("connected")?.asBoolean ?: false
                        lastPhoneHeartbeatAt = if (connected) System.currentTimeMillis() else 0L
                        setConnectionDot(connected)
                    }
                    "phone_heartbeat" -> {
                        lastPhoneHeartbeatAt = System.currentTimeMillis()
                        hasPhoneData = true
                        setConnectionDot(true)
                    }
                    "map_theme" -> {
                        val requestedDark = json.get("dark")?.asBoolean ?: false
                        if (requestedDark != isDarkMode) { isDarkMode = requestedDark; loadMapStyle() }
                    }
                    "location_update" -> {
                        userPoint = GeoPoint(json.get("lat").asDouble,json.get("lon").asDouble)
                        hasPhoneData = true
                        lastPhoneHeartbeatAt = System.currentTimeMillis()
                        setConnectionDot(true)
                        updateMapOverlays()
                        if (navigating) {
                            map?.animateCamera(CameraUpdateFactory.newLatLng(LatLng(userPoint!!.latitude,userPoint!!.longitude)))
                            updateNavigationMetrics()
                        } else if (routePoints.isEmpty()) {
                            map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(userPoint!!.latitude,userPoint!!.longitude),15.5))
                        }
                    }
                    "navigation_bundle" -> {
                        routePoints = parseRoutePoints(json)
                        navigationDistanceMeters = json.get("distanceMeters")?.asDouble ?: 0.0
                        navigationDurationSeconds = json.get("durationSeconds")?.asDouble ?: 0.0
                        destinationPoint = GeoPoint(json.get("destinationLat").asDouble,json.get("destinationLon").asDouble)
                        userPoint = GeoPoint(json.get("lat").asDouble,json.get("lon").asDouble)
                        navigating = true
                        hasPhoneData = true
                        lastPhoneHeartbeatAt = System.currentTimeMillis()
                        setConnectionDot(true)
                        nextTurnText.text = json.get("destinationName")?.asString ?: "Navigation active"
                        updateMapOverlays()
                        updateNavigationMetrics()
                        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(userPoint!!.latitude,userPoint!!.longitude),15.5))
                    }
                    "navigation_stop" -> {
                        navigating = false
                        routePoints = emptyList()
                        nextTurnText.text = "Navigation ended"
                        distanceText.text = "-- km remaining"
                        timeText.text = "-- min · ETA --"
                        updateMapOverlays()
                    }
                }
            }
        } catch (error: Exception) {
            Timber.e(error,"Invalid phone message on path $path")
        }
    }

    private fun parseRoutePoints(json: com.google.gson.JsonObject): List<GeoPoint> {
        val array = json.getAsJsonArray("points") ?: return emptyList()
        return (0 until array.size()).mapNotNull { index ->
            val pair = array[index].asJsonArray
            if (pair.size() < 2) null else GeoPoint(pair[1].asDouble,pair[0].asDouble)
        }
    }

    private fun fitRoute() {
        if (routePoints.size < 2) return
        val bounds = LatLngBounds.Builder().apply {
            routePoints.forEach { include(LatLng(it.latitude,it.longitude)) }
        }.build()
        map?.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds,45))
    }

    private fun updateNavigationMetrics() {
        val current = userPoint ?: return
        if (routePoints.isEmpty()) return
        var nearestIndex = 0
        var nearestDistance = Double.MAX_VALUE
        routePoints.forEachIndexed { index, point ->
            val distance = distanceMeters(current,point)
            if (distance < nearestDistance) { nearestDistance = distance; nearestIndex = index }
        }
        var remaining = nearestDistance
        for (index in nearestIndex until routePoints.lastIndex) remaining += distanceMeters(routePoints[index],routePoints[index+1])
        val fraction = if (navigationDistanceMeters > 0.0) (remaining/navigationDistanceMeters).coerceIn(0.0,1.0) else 1.0
        val seconds = navigationDurationSeconds*fraction
        val minutes = (seconds/60.0).toInt().coerceAtLeast(1)
        val eta = SimpleDateFormat("h:mm a",Locale.getDefault()).format(Date(System.currentTimeMillis()+seconds.toLong()*1000L))
        distanceText.text = if (remaining >= 1000) String.format(Locale.getDefault(),"%.1f km remaining",remaining/1000.0) else String.format(Locale.getDefault(),"%.0f m remaining",remaining)
        timeText.text = if (minutes >= 60) "${minutes/60}h ${minutes%60}m · ETA $eta" else "$minutes min · ETA $eta"
        if (navigating && nextTurnText.text.isNullOrBlank()) nextTurnText.text = "Follow the blue route"
    }

    private fun distanceMeters(a: GeoPoint,b: GeoPoint): Double {
        val result = FloatArray(1)
        android.location.Location.distanceBetween(a.latitude,a.longitude,b.latitude,b.longitude,result)
        return result[0].toDouble()
    }

    private fun setConnectionDot(connected: Boolean) {
        connectionDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (connected) Color.rgb(52,168,83) else Color.rgb(154,160,166))
        }
    }

    private fun refreshPhoneConnectionState() {
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                val nodeConnected = nodes.isNotEmpty()
                val appAlive = System.currentTimeMillis() - lastPhoneHeartbeatAt < 10000L
                val connected = nodeConnected && appAlive
                setConnectionDot(connected)
                if (!connected) hasPhoneData = false
            }
            .addOnFailureListener { setConnectionDot(false); hasPhoneData = false }
    }

    fun onReCenter(view: View) {
        userPoint?.let { map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(it.latitude,it.longitude),16.0)) }
    }

    override fun onStart() { super.onStart(); mapView.onStart() }
    override fun onResume() {
        super.onResume()
        mapView.onResume()
        handler.post(connectionPoll)
        refreshPhoneConnectionState()
    }
    override fun onPause() { super.onPause(); handler.removeCallbacks(connectionPoll); mapView.onPause() }
    override fun onStop() { super.onStop(); mapView.onStop() }
    override fun onLowMemory() { super.onLowMemory(); mapView.onLowMemory() }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); mapView.onSaveInstanceState(outState) }
    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(connectionPoll)
        messageListener?.let { Wearable.getMessageClient(this).removeListener(it) }
        mapView.onDestroy()
    }
}