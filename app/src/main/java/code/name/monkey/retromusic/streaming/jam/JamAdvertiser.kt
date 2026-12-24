package code.name.monkey.retromusic.streaming.jam

import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper

/** Public discovery metadata only. The control secret is issued by CONNECT after a guest taps Join. */
internal class JamAdvertiser(context: Context, network: Network, port: Int, sessionId: String,
                             name: String, private val onFailure: () -> Unit) : AutoCloseable {
    private val manager = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val multicast = jamMulticastLock(context)
    @Volatile private var closed = false
    private val listener = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) {
            // A registration that completed after its owner stopped must not remain advertised.
            if (closed) runCatching { manager.unregisterService(this) }
        }
        override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
            main.post { if (!closed) { releaseLock(); onFailure() } }
        }
        override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
    }

    init {
        val info = NsdServiceInfo().apply {
            serviceName = "RetroYT ${sessionId.take(8)}"
            serviceType = JAM_SERVICE_TYPE
            this.port = port
            if (Build.VERSION.SDK_INT >= 33) this.network = network
            setAttribute("v", JamProtocol.VERSION)
            setAttribute("sid", sessionId)
            setAttribute("name", name.take(40))
        }
        runCatching { manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { releaseLock(); main.post { if (!closed) onFailure() } }
    }

    private fun releaseLock() { if (multicast?.isHeld == true) runCatching { multicast?.release() } }
    override fun close() {
        closed = true
        runCatching { manager.unregisterService(listener) }
        releaseLock()
    }
}
