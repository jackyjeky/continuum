package com.continuum.android.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.continuum.android.protocol.ContinuumProtocol
import com.continuum.android.protocol.DiscoveredPC
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Discovers `_continuum._tcp.` Windows peers over LAN using Android NsdManager + MulticastLock.
 */
class NsdDiscoveryManager(context: Context) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val callbackExecutor = Executors.newSingleThreadExecutor()
    private val activeCallbacks = ConcurrentHashMap<String, NsdManager.ServiceInfoCallback>()

    private val _discoveredPCs = MutableStateFlow<List<DiscoveredPC>>(emptyList())
    val discoveredPCs: StateFlow<List<DiscoveredPC>> = _discoveredPCs.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    fun start() {
        stop()
        // Drop stale entries from previous Wi-Fi networks before scanning again.
        _discoveredPCs.value = emptyList()
        try {
            multicastLock = wifiManager.createMulticastLock("continuum_mdns").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Throwable) {
            // Some emulators/ROMs restrict multicast locks; continue best-effort.
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                _isSearching.value = true
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.contains("_continuum._tcp")) return
                resolve(serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val name = serviceInfo.serviceName
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    activeCallbacks.remove(name)?.let { cb ->
                        runCatching { nsdManager.unregisterServiceInfoCallback(cb) }
                    }
                }
                _discoveredPCs.value = _discoveredPCs.value.filterNot { it.id == name }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                _isSearching.value = false
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                _isSearching.value = false
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                _isSearching.value = false
            }
        }

        discoveryListener = listener
        runCatching {
            nsdManager.discoverServices(ContinuumProtocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            _isSearching.value = false
        }
    }

    fun stop() {
        discoveryListener?.let { listener ->
            runCatching { nsdManager.stopServiceDiscovery(listener) }
        }
        discoveryListener = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            activeCallbacks.values.forEach { cb ->
                runCatching { nsdManager.unregisterServiceInfoCallback(cb) }
            }
            activeCallbacks.clear()
        }
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
        _isSearching.value = false
    }

    private fun resolve(info: NsdServiceInfo) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val key = info.serviceName
            if (activeCallbacks.containsKey(key)) return
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {}
                override fun onServiceUpdated(updated: NsdServiceInfo) {
                    val host = updated.hostAddresses.firstOrNull { it is Inet4Address }?.hostAddress
                        ?: updated.hostAddresses.firstOrNull()?.hostAddress
                        ?: return
                    publishService(updated, host)
                }
                override fun onServiceLost() {
                    _discoveredPCs.value = _discoveredPCs.value.filterNot { it.id == key }
                }
                override fun onServiceInfoCallbackUnregistered() {}
            }
            activeCallbacks[key] = cb
            runCatching {
                nsdManager.registerServiceInfoCallback(info, callbackExecutor, cb)
            }
        } else {
            @Suppress("DEPRECATION")
            nsdManager.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val host = resolved.host?.hostAddress ?: return
                    publishService(resolved, host)
                }
            })
        }
    }

    private fun publishService(info: NsdServiceInfo, host: String) {
        val attrs = info.attributes ?: emptyMap()
        val displayName = attrs["name"]?.let { String(it, Charsets.UTF_8) }?.takeIf { it.isNotBlank() }
            ?: info.serviceName
        val pcId = attrs["id"]?.let { String(it, Charsets.UTF_8) }
        val port = attrs["port"]?.let { String(it, Charsets.UTF_8).toIntOrNull() } ?: info.port
        val ver = attrs["ver"]?.let { String(it, Charsets.UTF_8).toIntOrNull() } ?: 1
        val entry = DiscoveredPC(
            id = info.serviceName,
            name = displayName,
            host = host,
            port = port,
            pcId = pcId,
            protocolVersion = ver
        )
        val current = _discoveredPCs.value.toMutableList()
        val idx = current.indexOfFirst { it.id == entry.id }
        if (idx >= 0) current[idx] = entry else current.add(entry)
        _discoveredPCs.value = current
    }
}
