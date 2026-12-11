package com.elarbi.omnilive

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import org.json.JSONObject

/**
 * Appairage avec Omni Studio (Mac) : on scanne une fois le QR code affiché par le Mac,
 * puis on le retrouve tout seul sur le Wi-Fi (Bonjour / NSD, service _omnilive._tcp),
 * même si son adresse IP change.
 */
object Pairing {

    /** Applique le contenu du QR code. Renvoie le nom du Mac, ou null si le QR n'est pas un QR Omni. */
    fun applyQr(ctx: Context, text: String): String? {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (o.optInt("omni") != 1) return null
        val p = Prefs(ctx)
        p.host = o.optString("host")
        p.wsPort = o.optInt("ws", 4455)
        p.srtPort = o.optInt("srt", 9000)
        p.rtspPort = o.optInt("rtsp", 8554)
        p.rtspPath = o.optString("path", "jeu")
        p.password = o.optString("pw")
        p.remoteVideo = o.optString("rv")
        p.remoteControl = o.optString("rc")
        p.customUrl = ""
        p.pairedId = o.optString("id")
        p.pairedName = o.optString("name", "Mac")
        return p.pairedName
    }

    /**
     * Cherche le Mac appairé sur le réseau. [onFound] reçoit sa nouvelle adresse si elle a changé.
     * Renvoie une fonction pour arrêter la recherche.
     */
    fun discover(ctx: Context, onFound: (String) -> Unit): () -> Unit {
        val p = Prefs(ctx)
        // Sans appairage par QR, on accepte le premier Omni Studio trouvé sur le Wi-Fi.
        val wanted = p.pairedId
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(s: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(s: NsdServiceInfo) {
                        val id = s.attributes["id"]?.toString(Charsets.UTF_8) ?: return
                        if (wanted.isNotEmpty() && id != wanted) return
                        if (wanted.isEmpty()) Prefs(ctx).pairedId = id
                        val host = if (Build.VERSION.SDK_INT >= 34) s.hostAddresses.firstOrNull { it is java.net.Inet4Address }?.hostAddress
                        else @Suppress("DEPRECATION") s.host?.hostAddress
                        if (host != null && host != Prefs(ctx).host) {
                            Prefs(ctx).host = host
                            onFound(host)
                        }
                    }
                })
            }
        }
        runCatching { nsd.discoverServices("_omnilive._tcp", NsdManager.PROTOCOL_DNS_SD, listener) }
        return { runCatching { nsd.stopServiceDiscovery(listener) } }
    }
}
