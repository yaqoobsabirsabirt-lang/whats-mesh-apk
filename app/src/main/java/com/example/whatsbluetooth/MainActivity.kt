package com.example.whatsbluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import java.nio.charset.StandardCharsets

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var connectionsClient: ConnectionsClient
    private val serviceId = "com.example.whatsbluetooth.SERVICE"
    private val connectedEndpoints = mutableSetOf<String>()
    private var userName = "User"

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        connectionsClient = Nearby.getConnectionsClient(this)
        requestRequiredPermissions()

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            webViewClient = WebViewClient()
            addJavascriptInterface(MeshBridge(), "AndroidMesh")
            loadUrl("file:///android_asset/index.html")
        }

        setContentView(webView)
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            perms.add(Manifest.permission.BLUETOOTH)
            perms.add(Manifest.permission.BLUETOOTH_ADMIN)
        }
        perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
        perms.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }

        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun sendJs(js: String) {
        runOnUiThread {
            webView.evaluateJavascript(js, null)
        }
    }

    private fun escapeJs(text: String): String {
        return text
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", "\\n")
            .replace("\r", "")
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            connectionsClient.acceptConnection(endpointId, payloadCallback)
            sendJs("if(window.onMeshStatus){onMeshStatus('Connecting to ${escapeJs(info.endpointName)}...');}")
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (result.status.isSuccess) {
                connectedEndpoints.add(endpointId)
                sendJs("if(window.onMeshConnected){onMeshConnected('${escapeJs(endpointId)}');}")
            } else {
                sendJs("if(window.onMeshStatus){onMeshStatus('Connection failed');}")
            }
        }

        override fun onDisconnected(endpointId: String) {
            connectedEndpoints.remove(endpointId)
            sendJs("if(window.onMeshDisconnected){onMeshDisconnected('${escapeJs(endpointId)}');}")
        }
    }

    private val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            sendJs("if(window.onPeerFound){onPeerFound('${escapeJs(endpointId)}', '${escapeJs(info.endpointName)}');}")
            connectionsClient.requestConnection(userName, endpointId, connectionLifecycleCallback)
        }

        override fun onEndpointLost(endpointId: String) {
            sendJs("if(window.onMeshStatus){onMeshStatus('Peer out of range');}")
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type == Payload.Type.BYTES) {
                val bytes = payload.asBytes() ?: return
                val msg = String(bytes, StandardCharsets.UTF_8)
                sendJs("if(window.onMeshMessage){onMeshMessage('${escapeJs(endpointId)}', '${escapeJs(msg)}');}")
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {}
    }

    inner class MeshBridge {
        @JavascriptInterface
        fun startMesh(name: String) {
            userName = if (name.isBlank()) "User" else name.trim()
            val options = Strategy.P2P_CLUSTER

            connectionsClient.startAdvertising(
                userName,
                serviceId,
                connectionLifecycleCallback,
                AdvertisingOptions.Builder().setStrategy(options).build()
            )

            connectionsClient.startDiscovery(
                serviceId,
                endpointDiscoveryCallback,
                DiscoveryOptions.Builder().setStrategy(options).build()
            )

            sendJs("if(window.onMeshStatus){onMeshStatus('Mesh active as ${escapeJs(userName)}');}")
        }

        @JavascriptInterface
        fun stopMesh() {
            connectionsClient.stopAdvertising()
            connectionsClient.stopDiscovery()
            connectionsClient.stopAllEndpoints()
            connectedEndpoints.clear()
            sendJs("if(window.onMeshStatus){onMeshStatus('Mesh stopped');}")
        }

        @JavascriptInterface
        fun sendMessage(text: String) {
            if (text.isBlank() || connectedEndpoints.isEmpty()) return
            val payload = Payload.fromBytes(text.toByteArray(StandardCharsets.UTF_8))
            connectionsClient.sendPayload(connectedEndpoints.toList(), payload)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        connectionsClient.stopAdvertising()
        connectionsClient.stopDiscovery()
        connectionsClient.stopAllEndpoints()
    }
}
