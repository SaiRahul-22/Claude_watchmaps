package com.sairahul.watchnmaps

import android.content.Context
import com.google.android.gms.wearable.Wearable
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
                if (node == null) onResult(false, "No paired watch found. Open the watch app and keep Bluetooth enabled.")
                else {
                    onResult(true, "Connected to ${node.displayName}")
                    sendJson("""{"type":"connection_status","connected":true}""")
                }
            }
            .addOnFailureListener { error ->
                connectedNodeId = null
                Timber.e(error, "Unable to discover watch")
                onResult(false, "Could not find watch: ${error.localizedMessage ?: "connection error"}")
            }
    }

    fun sendLocation(location: android.location.Location) {
        sendJson("""{"type":"location_update","lat":${location.latitude},"lon":${location.longitude}}""")
    }

    fun sendNavigationStart(lat: Double, lon: Double) {
        sendJson("""{"type":"navigation_start","lat":$lat,"lon":$lon}""")
    }

    fun sendRouteToWatch(routePoints: List<GeoPoint>) {
        val points = routePoints.joinToString(",") { """["${it.longitude}","${it.latitude}"]""" }
        sendJson("""{"type":"route","points":[$points]}""")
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
