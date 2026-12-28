package com.sairahul.watchnmaps

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Node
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
            Timber.d("Connected phone node ID: $connectedNodeId")
        }
    }

    fun connectToWatch() {
        updateConnectedNodes()
    }

    fun disconnectFromPhone() {
        connectedNodeId = null
    }

    fun sendConnectionStatus(connected: Boolean) {
        sendMessage("/phone/connection_status", connected.toString())
    }

    fun sendLocationRequest() {
        sendMessage("/phone/location_request", "ping")
    }

    fun sendConnectionRequest() {
        sendMessage("/phone/connection_request", "ping")
    }

    private fun sendMessage(path: String, payload: String) {
        val nodeId = connectedNodeId ?: run {
            updateConnectedNodes()
            return
        }
        messageClient.sendMessage(nodeId, path, payload.toByteArray())
            .addOnSuccessListener { Timber.d("Message sent to phone: $path") }
            .addOnFailureListener { e -> Timber.e(e, "Failed to send message to phone: $path") }
    }
}
