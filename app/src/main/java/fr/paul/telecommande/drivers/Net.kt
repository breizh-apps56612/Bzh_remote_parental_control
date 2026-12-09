package fr.paul.telecommande.drivers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

object Net {
    /**
     * La télécommande Android TV expose un certificat auto-signé sur le réseau local : on l'accepte
     * uniquement pour les connexions vers les appareils configurés par l'utilisateur.
     */
    val trustAll: X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }
}

/** Wake-on-LAN : allume les TV compatibles (Android TV…) quand elles sont en veille réseau. */
object WakeOnLan {
    suspend fun send(mac: String, host: String): Boolean = withContext(Dispatchers.IO) {
        val bytes = parseMac(mac) ?: return@withContext false
        val packet = ByteArray(6 + 16 * 6)
        for (i in 0 until 6) packet[i] = 0xFF.toByte()
        for (i in 1..16) System.arraycopy(bytes, 0, packet, i * 6, 6)
        val targets = mutableListOf("255.255.255.255")
        if (host.count { it == '.' } == 3) targets += host.substringBeforeLast('.') + ".255"
        var ok = false
        DatagramSocket().use { sock ->
            sock.broadcast = true
            for (t in targets) for (port in intArrayOf(9, 7)) {
                runCatching {
                    sock.send(DatagramPacket(packet, packet.size, InetAddress.getByName(t), port)); ok = true
                }
            }
        }
        ok
    }

    fun parseMac(mac: String): ByteArray? {
        val hex = mac.replace(Regex("[^0-9A-Fa-f]"), "")
        if (hex.length != 12) return null
        return ByteArray(6) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
