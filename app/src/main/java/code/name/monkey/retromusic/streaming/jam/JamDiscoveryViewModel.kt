package code.name.monkey.retromusic.streaming.jam

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class JamDiscoveryState(val wifiAvailable: Boolean = false, val searching: Boolean = false,
                             val failed: Boolean = false, val sessions: List<JamNearbySession> = emptyList())

/** Browse only while the Jam picker is visible. Stale callbacks cannot re-populate a closed picker. */
class JamDiscoveryViewModel(context: Context) : ViewModel() {
    private val app = context.applicationContext
    private val manager = app.getSystemService(NsdManager::class.java)
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val executor = ContextCompat.getMainExecutor(app)
    private val mutableState = MutableStateFlow(JamDiscoveryState())
    val state = mutableState.asStateFlow()
    private var active = false
    private var callbackRegistered = false
    private var network: Network? = null
    private var generation = 0L
    private var listener: NsdManager.DiscoveryListener? = null
    private var resolving: NsdManager.ResolveListener? = null
    private var multicast: WifiManager.MulticastLock? = null
    private var warmup: Job? = null
    private val found = LinkedHashSet<String>()
    private val pending = ArrayDeque<NsdServiceInfo>()
    private val resolved = LinkedHashMap<String, JamNearbySession>()
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshLater()
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = refreshLater()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = refreshLater()
        override fun onLost(network: Network) {
            main.post {
                if (active && this@JamDiscoveryViewModel.network == network) {
                    stopScan()
                    this@JamDiscoveryViewModel.network = null
                    mutableState.value = JamDiscoveryState()
                }
            }
        }
    }

    fun start() {
        if (active) return
        active = true
        runCatching {
            connectivity.registerNetworkCallback(NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), networkCallback)
            callbackRegistered = true
        }.onFailure { mutableState.value = JamDiscoveryState(failed = true) }
        refreshNetwork()
    }

    fun retry() { stop(); start() }

    fun stop() {
        active = false
        stopScan()
        if (callbackRegistered) runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        callbackRegistered = false
        network = null
        mutableState.value = JamDiscoveryState()
    }

    private fun refreshLater() { main.post { if (active) refreshNetwork() } }

    private fun refreshNetwork() {
        val available = jamWifiLink(app)?.first
        if (available == network && listener != null) return
        stopScan()
        network = available
        if (available == null) { mutableState.value = JamDiscoveryState(); return }
        val epoch = generation
        val discovery = object : NsdManager.DiscoveryListener {
            private var retriedStop = false
            private fun current(action: () -> Unit) { main.post { if (active && epoch == generation) action() } }
            override fun onDiscoveryStarted(serviceType: String) {
                main.post { if (!active || epoch != generation) runCatching { manager.stopServiceDiscovery(this) } }
            }
            override fun onServiceFound(info: NsdServiceInfo) = current {
                if (info.serviceType.trimEnd('.') != JAM_SERVICE_TYPE.trimEnd('.') || found.size >= MAX_SESSIONS ||
                    !found.add(info.serviceName)) return@current
                pending.addLast(info)
                resolveNext(epoch)
            }
            override fun onServiceLost(info: NsdServiceInfo) = current {
                found.remove(info.serviceName)
                pending.removeAll { it.serviceName == info.serviceName }
                resolved.remove(info.serviceName)
                publish()
            }
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = current {
                stopScan()
                mutableState.value = JamDiscoveryState(wifiAvailable = true, failed = true)
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                main.post {
                    if (!retriedStop) {
                        retriedStop = true
                        runCatching { manager.stopServiceDiscovery(this) }
                    }
                }
            }
        }
        listener = discovery
        multicast = jamMulticastLock(app)
        mutableState.value = JamDiscoveryState(wifiAvailable = true, searching = true)
        warmup = viewModelScope.launch {
            delay(4_000)
            if (active && epoch == generation) mutableState.value = state.value.copy(searching = false)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) manager.discoverServices(JAM_SERVICE_TYPE,
                NsdManager.PROTOCOL_DNS_SD, available, executor, discovery)
            else manager.discoverServices(JAM_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
        }.onFailure {
            stopScan()
            mutableState.value = JamDiscoveryState(wifiAvailable = true, failed = true)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveNext(epoch: Long) {
        if (!active || epoch != generation || resolving != null || pending.isEmpty()) return
        val service = pending.removeFirst()
        val resolver = object : NsdManager.ResolveListener {
            private fun complete(info: NsdServiceInfo?) {
                main.post {
                    if (resolving !== this) return@post
                    resolving = null
                    if (active && epoch == generation && info != null && service.serviceName in found &&
                        (Build.VERSION.SDK_INT < 33 || info.network == null || info.network == network)) {
                        val address = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses
                            .firstOrNull { isPrivateIpv4(it.hostAddress.orEmpty()) }?.hostAddress
                        else info.host?.hostAddress
                        JamNearbySession.parse(address.orEmpty(), info.port, info.attributes)?.let {
                            resolved[service.serviceName] = it
                        }
                        publish()
                    }
                    // Android 7–13 cannot cancel a resolve. Its callback may finish after the
                    // picker reopens; release the old slot, then resolve the new scan's queue.
                    resolveNext(generation)
                }
            }
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = complete(null)
            override fun onServiceResolved(serviceInfo: NsdServiceInfo) = complete(serviceInfo)
        }
        resolving = resolver
        runCatching { manager.resolveService(service, resolver) }.onFailure {
            resolving = null
            resolveNext(epoch)
        }
    }

    private fun publish() {
        mutableState.value = state.value.copy(sessions = resolved.values.distinctBy { it.id }
            .sortedBy { it.name.lowercase() }, searching = if (resolved.isEmpty()) state.value.searching else false)
    }

    private fun stopScan() {
        generation++
        warmup?.cancel()
        warmup = null
        listener?.let { runCatching { manager.stopServiceDiscovery(it) } }
        listener = null
        if (Build.VERSION.SDK_INT >= 34) {
            resolving?.let { runCatching { manager.stopServiceResolution(it) } }
            resolving = null
        }
        // Before API 34 there can only be one native resolve in flight. Keep ownership until
        // its callback arrives, even when discovery stops, so reopening cannot race it.
        if (multicast?.isHeld == true) runCatching { multicast?.release() }
        multicast = null
        pending.clear()
        found.clear()
        resolved.clear()
    }

    override fun onCleared() { stop(); super.onCleared() }
    companion object { private const val MAX_SESSIONS = 16 }
}
