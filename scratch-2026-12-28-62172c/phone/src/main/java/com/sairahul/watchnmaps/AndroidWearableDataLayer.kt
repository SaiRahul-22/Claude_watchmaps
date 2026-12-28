package com.sairahul.watchnmaps

import android.content.Context
import android.location.Location
import com.google.android.gms.wearable.Wearable
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.osmdroid.util.GeoPoint
import timber.log.Timber

class AndroidWearableDataLayer(private val context: Context) {
    private val nodeClient = Wearable.getNodeClient(context)
    private val messageClient = Wearable.getMessageClient(context)
    @Volatile private var connectedNodeId: String? = null

    fun connectToWatch(onResult: (Boolean, String) -> Unit) {
        nodeClient.connectedNodes
            .addOnSuccessListener { nodes ->
                val node = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
                connectedNodeId = node?.id
                if (node == null) {
                    onResult(false, "No connected watch found. Open MapsWear on the watch and keep Bluetooth enabled.")
                } else {
                    onResult(true, "Connected to ${node.displayName}")
                    sendJson("""{"type":"connection_status","connected":true}""")
                }
            }
            .addOnFailureListener { error ->
                connectedNodeId = null
                Timber.e(error, "Unable to discover watch")
                onResult(false, "Could not connect to watch: ${error.localizedMessage ?: "connection error"}")
            }
    }

    fun sendLocation(location: Location) {
        sendJson("""{"type":"location_update","lat":${location.latitude},"lon":${location.longitude}}""")
    }

    fun sendNavigationBundle(
        routePoints: List<GeoPoint>,
        currentLat: Double,
        currentLon: Double,
        destinationLat: Double,
        destinationLon: Double,
        destinationName: String,
        distanceMeters: Double,
        durationSeconds: Double
    ) {
        // Keep the Wear OS message comfortably below the Data Layer message-size limit.
        val stride = (routePoints.size / 150).coerceAtLeast(1)
        val sampled = routePoints.filterIndexed { index, _ -> index % stride == 0 }.toMutableList()
        if (routePoints.isNotEmpty() && sampled.last() != routePoints.last()) sampled.add(routePoints.last())
        val points = JsonArray()
        sampled.forEach { point ->
            val pair = JsonArray()
            pair.add(point.longitude)
            pair.add(point.latitude)
            points.add(pair)
        }
        val payload = JsonObject().apply {
            addProperty("type", "navigation_bundle")
            addProperty("lat", currentLat)
            addProperty("lon", currentLon)
            addProperty("destinationLat", destinationLat)
            addProperty("destinationLon", destinationLon)
            addProperty("destinationName", destinationName)
            addProperty("distanceMeters", distanceMeters)
            addProperty("durationSeconds", durationSeconds)
            add("points", points)
        }
        sendJson(payload.toString())
    }

    fun sendJson(payload: String) {
        val nodeId = connectedNodeId
        if (nodeId == null) {
            connectToWatch { connected, _ -> if (connected) sendJson(payload) }
            return
        }
        messageClient.sendMessage(nodeId, "/watch/data", payload.toByteArray(Charsets.UTF_8))
            .addOnFailureListener { error ->
                Timber.e(error, "Failed sending watch data")
                connectedNodeId = null
            }
    }
}