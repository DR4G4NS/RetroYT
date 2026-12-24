package code.name.monkey.retromusic.streaming.jam

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ext.SdkExtensions
import java.net.Inet4Address

@Suppress("DEPRECATION")
internal fun jamWifiLink(context: Context): Pair<Network, Inet4Address>? {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    return manager.allNetworks.firstNotNullOfOrNull { network ->
        val capabilities = manager.getNetworkCapabilities(network)
        if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) null
        else manager.getLinkProperties(network)?.linkAddresses?.map { it.address }
            ?.filterIsInstance<Inet4Address>()?.firstOrNull { isPrivateIpv4(it.hostAddress.orEmpty()) }
            ?.let { network to it }
    }
}

/** Modern NSD owns multicast reception; older platforms need a lock only for the active operation. */
internal fun jamMulticastLock(context: Context): WifiManager.MulticastLock? {
    if (Build.VERSION.SDK_INT >= 33 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) >= 7) return null
    return runCatching {
        context.applicationContext.getSystemService(WifiManager::class.java)
            .createMulticastLock("RetroYT:Jam").apply { setReferenceCounted(false); acquire() }
    }.getOrNull()
}

internal const val JAM_SERVICE_TYPE = "_retroyt-jam._tcp."
