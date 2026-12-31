package com.conreo.couchytv.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

data class NetStatus(
    val wifi: Boolean = false,
    val ethernet: Boolean = false,
    val vpn: Boolean = false,
    val internetValidated: Boolean = false,
) {
    val connected get() = wifi || ethernet
}

/** Emits the current network status and updates on every connectivity change. */
fun networkStatusFlow(context: Context): Flow<NetStatus> = callbackFlow {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val networks = mutableMapOf<Network, NetworkCapabilities>()

    fun emitStatus() {
        val capabilities = networks.values
        trySend(NetStatus(
            wifi = capabilities.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) },
            ethernet = capabilities.any { it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) },
            vpn = capabilities.any { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) },
            internetValidated = capabilities.any { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) },
        ))
    }

    // Android delivers these capabilities in callback order, including for existing networks.
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) {
            networks.remove(network)
            emitStatus()
        }
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            networks[network] = networkCapabilities
            emitStatus()
        }
    }
    emitStatus()
    val request = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
    cm.registerNetworkCallback(request, callback)
    awaitClose { cm.unregisterNetworkCallback(callback) }
}.distinctUntilChanged()

internal data class DefaultNetworkState(val handle: Long, val internetValidated: Boolean)

internal fun defaultNetworkState(context: Context): DefaultNetworkState? {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val network = cm.activeNetwork ?: return null
    val validated = cm.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    return DefaultNetworkState(network.networkHandle, validated)
}

/** Emits for changes to the app's default route and when that route gains internet access. */
internal fun defaultNetworkFlow(context: Context): Flow<DefaultNetworkState?> = callbackFlow {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            trySend(DefaultNetworkState(
                network.networkHandle,
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            ))
        }

        override fun onLost(network: Network) {
            trySend(null)
        }
    }
    cm.registerDefaultNetworkCallback(callback)
    awaitClose { cm.unregisterNetworkCallback(callback) }
}.distinctUntilChanged()

internal fun networkDiagnosticSnapshot(context: Context): String = runCatching {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    @Suppress("DEPRECATION")
    val transports = cm.allNetworks.mapNotNull(cm::getNetworkCapabilities)
    val active = cm.activeNetwork?.let(cm::getNetworkCapabilities)
    "wifiConnected=${transports.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }} " +
        "activeWifi=${active?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true} " +
        "activeValidated=${active?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true}"
}.getOrDefault("networkStatus=unavailable")
