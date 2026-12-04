package io.github.leerumax.hassclock.ha

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper

/**
 * Discovers local Home Assistant instances via mDNS (_home-assistant._tcp.).
 */
class HaDiscovery(context: Context) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var listener: NsdManager.DiscoveryListener? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    fun start(onFound: (url: String, name: String) -> Unit, onDone: () -> Unit) {
        stop()
        val mgr = nsd ?: run { onDone(); return }
        val discListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                mainHandler.post { onDone() }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                mgr.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(si: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        val host = si.host?.hostAddress ?: return
                        val port = si.port.takeIf { it > 0 } ?: 8123
                        val url = "http://$host:$port"
                        mainHandler.post { onFound(url, si.serviceName) }
                    }
                })
            }
        }
        listener = discListener
        runCatching {
            mgr.discoverServices("_home-assistant._tcp.", NsdManager.PROTOCOL_DNS_SD, discListener)
        }.onFailure {
            onDone()
        }
        mainHandler.postDelayed({
            stop()
            onDone()
        }, 5000L)
    }

    fun stop() {
        val l = listener ?: return
        listener = null
        runCatching { nsd?.stopServiceDiscovery(l) }
    }
}
