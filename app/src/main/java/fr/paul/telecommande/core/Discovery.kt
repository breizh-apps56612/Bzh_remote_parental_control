package fr.paul.telecommande.core

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Appareil trouvé ; [fp] : empreinte annoncée par l'appli Contrat parental Enfant (vide pour les TV). */
data class Found(val host: String, val type: DeviceType, val name: String, val fp: String = "")

/** Recherche des appareils du réseau local par mDNS : TV Android TV (télécommande Android TV), appli Contrat parental Enfant. */
class Discovery(private val context: Context) {
    companion object {
        /** Service annoncé par l'appli Contrat parental Enfant (même valeur que EnfantServer.SERVICE_TYPE). */
        val CHILD_SERVICE = fr.paul.telecommande.shared.BoxProtocol.CHILD_SERVICE
        /** Service annoncé par l'appli de la TV (même valeur que Server.SERVICE_TYPE de l'appli Box). */
        val BOX_SERVICE = fr.paul.telecommande.shared.BoxProtocol.BOX_SERVICE
    }


    /** TV Android TV du Wi-Fi (service de la télécommande Android TV), triées par nom. */
    suspend fun scan(durationMs: Long = 4000): List<Found> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifi?.createMulticastLock("telecommande-scan")?.apply { setReferenceCounted(false); runCatching { acquire() } }
        return try {
            runCatching { mdns(durationMs) }.getOrDefault(emptyList()).distinctBy { it.host }.sortedBy { it.name }
        } finally {
            runCatching { lock?.release() }
        }
    }

    /** Préfère l'adresse IPv4 (les adresses IPv6 locales posent problème à certaines box). */
    private fun ipv4Of(info: NsdServiceInfo): String? {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            info.hostAddresses.firstOrNull { it is java.net.Inet4Address }?.hostAddress?.let { return it }
        }
        val h = info.host ?: return null
        return if (h is java.net.Inet4Address) h.hostAddress else null
    }

    /** Recherche uniquement les box Android TV (mDNS), pour retrouver une box dont l'IP a changé. */
    suspend fun androidTvs(durationMs: Long = 3500): List<Found> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifi?.createMulticastLock("telecommande-atv")?.apply { setReferenceCounted(false); runCatching { acquire() } }
        return try { runCatching { mdns(durationMs) }.getOrDefault(emptyList()) } finally { runCatching { lock?.release() } }
    }

    /**
     * Téléphones et tablettes des enfants : l'appli « Contrat parental Enfant » s'annonce sur le Wi-Fi
     * ([CHILD_SERVICE]), on la trouve sans adresse IP à taper. Nom affiché : le modèle de l'appareil.
     */
    suspend fun children(durationMs: Long = 6000): List<Found> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifi?.createMulticastLock("telecommande-enfant")?.apply { setReferenceCounted(false); runCatching { acquire() } }
        return try {
            runCatching { mdns(durationMs, CHILD_SERVICE) }.getOrDefault(emptyList())
                .map { it.copy(type = DeviceType.ENFANT, name = it.name.removeSuffix(" (Android TV)").substringAfter(" · ").ifBlank { "Appareil d'enfant" }) }
        } finally { runCatching { lock?.release() } }
    }

    /** TV avec l'appli de protection, annoncées sur le Wi-Fi avec leur empreinte (appli TV 1.5.0 et plus). */
    suspend fun boxes(durationMs: Long = 4000): List<Found> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifi?.createMulticastLock("telecommande-tv")?.apply { setReferenceCounted(false); runCatching { acquire() } }
        return try {
            runCatching { mdns(durationMs, BOX_SERVICE) }.getOrDefault(emptyList())
                .map { it.copy(name = it.name.removeSuffix(" (Android TV)").substringAfter(" · ").ifBlank { "TV" }) }
        } finally { runCatching { lock?.release() } }
    }

    private suspend fun mdns(durationMs: Long, type: String = "_androidtvremote2._tcp."): List<Found> {
        val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return emptyList()
        val services = mutableListOf<NsdServiceInfo>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) { synchronized(services) { services += info } }
            override fun onServiceLost(info: NsdServiceInfo) {}
        }
        withContext(Dispatchers.Main) {
            runCatching { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }
        }
        delay(durationMs)
        withContext(Dispatchers.Main) { runCatching { nsd.stopServiceDiscovery(listener) } }
        val found = mutableListOf<Found>()
        val snapshot = synchronized(services) { services.toList() }
        for (s in snapshot.distinctBy { it.serviceName }) {
            // NsdManager ne résout qu'un service à la fois : résolution séquentielle
            val resolved = withTimeoutOrNull(3000) {
                suspendCancellableCoroutine<NsdServiceInfo?> { cont ->
                    runCatching {
                        nsd.resolveService(s, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) { if (cont.isActive) cont.resume(null) }
                            override fun onServiceResolved(info: NsdServiceInfo) { if (cont.isActive) cont.resume(info) }
                        })
                    }.onFailure { if (cont.isActive) cont.resume(null) }
                }
            }
            val host = resolved?.let { ipv4Of(it) ?: it.host?.hostAddress } ?: continue
            val fp = runCatching { resolved.attributes["fp"]?.let { String(it) }?.lowercase() }.getOrNull().orEmpty()
            found += Found(host, DeviceType.ANDROID_TV, "${s.serviceName} (Android TV)", fp)
        }
        return found
    }
}
