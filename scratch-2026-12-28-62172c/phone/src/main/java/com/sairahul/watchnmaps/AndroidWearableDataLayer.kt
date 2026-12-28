package com.sairahul.watchnmaps

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Node
import org.osmdroid.util.GeoPoint
import timber.log.Timber

class AndroidWearableDataLayer(private val context: Context) {

    private val messageClient: MessageClient = Wearable.getMessageClient(context)
    private var connectedNodeId: String? = null

    init {
        updateConnectedNodes()
    }

    private fun updateConnectedNodes() {
        Wearable.getNodeClient(context).connectedNodes.addOnSuccessListener { nodes ->
            connectedNodeId = nodes.firstOrNull { it.isNearby }?.id ?: nodes.firstOrNull()?.id
            Timber.d("Connected node ID: $connectedNodeId")
        }
    }

    fun connectToWatch() {
        updateConnectedNodes()
    }

    fun disconnectFromWatch() {
        connectedNodeId = null
    }

    fun sendNavigationStart(lat: Double, lon: Double) {
        val payload = """{"type":"navigation_start","lat":$lat,"lon":$lon}"""
        sendMessage("/watch/navigation_start", payload)
    }

    fun sendRouteToWatch(routePoints: List<GeoPoint>) {
        val pointsStr = routePoints.joinToString("|") { "${it.longitude},${it.latitude}" }
        sendMessage("/watch/route", pointsStr)
    }

    fun sendConnectionStatus(connected: Boolean) {
        sendMessage("/watch/connection_status", connected.toString())
    }

    private fun sendMessage(path: String, payload: String) {
        val nodeId = connectedNodeId ?: run {
            updateConnectedNodes()
            return
        }
        messageClient.sendMessage(nodeId, path, payload.toByteArray())
            .addOnSuccessListener { Timber.d("Message sent: $path") }
            .addOnFailureListener { e -> Timber.e(e, "Failed to send message: $path") }
    }
}
