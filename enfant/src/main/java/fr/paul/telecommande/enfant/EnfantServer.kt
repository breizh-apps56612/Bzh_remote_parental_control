package fr.paul.telecommande.enfant

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.SystemClock
import fr.paul.telecommande.shared.BoxProtocol
import fr.paul.telecommande.shared.Spake2
import org.json.JSONObject
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.SocketException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * Serveur local (Wi-Fi de la maison uniquement) qui répond aux téléphones des parents : même protocole et mêmes protections
 * que l'appli de la TV (TLS avec certificat des deux côtés, appairage SPAKE2 avec le code affiché, validation par un
 * parent déjà appairé, connexions limitées par appareil). L'appareil s'annonce sur le Wi-Fi ([SERVICE_TYPE]) :
 * l'appli du parent le trouve seule, sans adresse IP à taper.
 */
class EnfantServer(private val ctx: Context, private val host: Host) {

    /** Ce que le serveur demande à la protection (commandes, code à l'écran). */
    interface Host {
        fun command(cmd: String, req: JSONObject, phoneName: String, phoneFp: String): JSONObject
        fun showPairingCode(code: String, durationMs: Long)
        fun hidePairingCode()
        /** Un téléphone est déjà appairé : un parent valide avant que le code s'affiche (sinon l'enfant appaire le sien). */
        fun approvePairing(onOk: () -> Unit, onCancel: () -> Unit)
        fun pendingPin(): Pair<String, String>?
        /** Autre appareil protégé de la famille (TV, appareil d'un autre enfant) : seulement la commande « family_sync ». */
        fun isFamily(fp: String): Boolean
        fun familySync(req: JSONObject, fp: String, ip: String?): JSONObject
    }

    private val store = EnfantStore.get(ctx)
    private val pool = Executors.newCachedThreadPool()
    private val active = AtomicInteger(0)
    private val untrusted = AtomicInteger(0)
    /** Connexions d'autres appareils qui tournent mal : notées au journal (une ligne toutes les 10 s au plus). */
    private val trace = fr.paul.telecommande.shared.ConnTrace({ EnfantLog.log("RÉSEAU", it) })
    private val perIp = ConcurrentHashMap<String, AtomicInteger>()

    private class Pending(val socket: SSLSocket, val ip: String, val since: Long)
    private val handshaking = ConcurrentLinkedQueue<Pending>()

    /** Toutes les places prises : la plus ancienne connexion encore muette laisse la sienne (un vrai téléphone n'est jamais visé). */
    private fun evictStale(ip: String?): Boolean {
        val now = SystemClock.elapsedRealtime()
        val victim = handshaking.filter { (ip == null || it.ip == ip) && now - it.since > STALE_HANDSHAKE_MS }.minByOrNull { it.since } ?: return false
        if (!handshaking.remove(victim)) return false
        runCatching { victim.socket.close() }
        return true
    }

    private var socket: SSLServerSocket? = null
    @Volatile private var running = false
    private val subscribers = CopyOnWriteArrayList<OutputStream>()

    // Appairage : un seul code actif, 2 minutes, 3 essais
    private var pairCode: String? = null
    private var pairExpiry = 0L
    private var pairAttempts = 0
    private var lastPairStart = 0L
    private var awaitingApproval = false
    private var approvalExpiry = 0L

    fun start() {
        if (running) return
        synchronized(EnfantServer::class.java) { current?.takeIf { it !== this }?.stop(); current = this }
        running = true
        Thread {
            while (running) {
                SystemClock.sleep(20_000)
                if (running && subscribers.isNotEmpty()) push(JSONObject().put("event", "ping"))
            }
        }.apply { isDaemon = true; name = "enfant-ping" }.start()
        pool.execute {
            while (running) {
                try {
                    val (key, cert) = store.identity()
                    val ss = BoxProtocol.sslContext(key, cert).serverSocketFactory.createServerSocket() as SSLServerSocket
                    ss.reuseAddress = true
                    ss.bind(InetSocketAddress(BoxProtocol.PORT))
                    ss.needClientAuth = true
                    socket = ss
                    announce()
                    while (running) {
                        val c = ss.accept() as SSLSocket
                        val ip = c.inetAddress?.hostAddress ?: "?"
                        val n = perIp.getOrPut(ip) { AtomicInteger(0) }
                        val ipFull = n.get() >= MAX_PER_IP
                        if ((ipFull || active.get() >= MAX_ACTIVE) && !evictStale(if (ipFull) ip else null)) {
                            trace.note(ip, "refusée : trop de connexions (${n.get()} de cette adresse, ${active.get()} en tout)")
                            runCatching { c.close() }; continue
                        }
                        n.incrementAndGet()
                        val pending = Pending(c, ip, SystemClock.elapsedRealtime())
                        handshaking.add(pending)
                        pool.execute {
                            try { handle(c) { handshaking.remove(pending) } }
                            finally { handshaking.remove(pending); if (n.decrementAndGet() <= 0) perIp.remove(ip, n) }
                        }
                    }
                } catch (e: Throwable) {
                    if (running) SystemClock.sleep(3000)   // port occupé, réseau pas prêt… on réessaie
                } finally {
                    runCatching { socket?.close() }
                }
            }
        }
    }

    fun stop() {
        running = false
        runCatching { pushExec.shutdown() }
        runCatching { socket?.close() }
        subscribers.forEach { runCatching { it.close() } }
        withdraw()
    }

    // ---------- Annonce sur le Wi-Fi (mDNS) : l'appli du parent trouve l'appareil seule ----------

    private var announced: NsdManager.RegistrationListener? = null

    private fun announce() {
        if (announced != null) return
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = "Contrat parental Enfant · ${Build.MODEL ?: "Android"}".take(60)
            serviceType = SERVICE_TYPE
            port = BoxProtocol.PORT
            // Empreinte de cet appareil : le téléphone du parent le retrouve même s'il a changé d'adresse sur le Wi-Fi
            runCatching { setAttribute("fp", BoxProtocol.fingerprint(store.identity().second)) }
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { EnfantLog.log("RÉSEAU", "Annoncé sur le Wi-Fi : ${i.serviceName}") }
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) { EnfantLog.log("RÉSEAU", "Annonce sur le Wi-Fi refusée ($code)"); announced = null }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
        }
        announced = l
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { announced = null }
    }

    private fun withdraw() {
        val l = announced ?: return
        announced = null
        runCatching { (ctx.getSystemService(Context.NSD_SERVICE) as NsdManager).unregisterService(l) }
    }

    /** Attend (au plus [ms]) que les événements en file soient partis, avant une coupure de la protection. */
    fun flush(ms: Long) {
        val done = java.util.concurrent.CountDownLatch(1)
        runCatching { pushExec.execute { done.countDown() } }
        runCatching { done.await(ms, java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    /** Envois aux téléphones abonnés : un seul fil, dans l'ordre, jamais sur le fil principal. */
    private val pushExec = Executors.newSingleThreadExecutor { r -> Thread(r, "enfant-push").apply { isDaemon = true } }

    /** Téléphones abonnés au fil des événements (lien ouvert). */
    fun subscriberCount() = subscribers.size

    fun push(event: JSONObject) {
        val text = event.toString()
        runCatching { pushExec.execute { send(JSONObject(text)) } }
    }

    private fun send(event: JSONObject) {
        val dead = mutableListOf<OutputStream>()
        subscribers.forEach { out -> synchronized(out) { runCatching { BoxProtocol.write(out, event) }.onFailure { dead += out } } }
        subscribers.removeAll(dead.toSet())
    }

    private fun handle(c: SSLSocket, handshakeDone: () -> Unit) {
        active.incrementAndGet()
        var subscribed: OutputStream? = null
        var countedUntrusted = false
        val ip = c.inetAddress?.hostAddress
        var stage = "pendant la poignée de main"
        try {
            c.soTimeout = HANDSHAKE_TIMEOUT_MS
            c.startHandshake()
            handshakeDone()
            stage = "avant toute demande"
            c.soTimeout = 30_000
            val peer = c.session.peerCertificates.firstOrNull() as? X509Certificate ?: return
            val clientFp = BoxProtocol.fingerprint(peer)
            val sibling = !store.phones().containsKey(clientFp) && host.isFamily(clientFp)
            if (!store.phones().containsKey(clientFp) && !sibling) {
                countedUntrusted = true
                if (untrusted.incrementAndGet() > MAX_UNTRUSTED) { trace.note(ip, "refusée : appareil inconnu, déjà $MAX_UNTRUSTED en cours"); return }
                c.soTimeout = 15_000
            }
            var lines = 0
            var spake: Spake2.Session? = null
            val myFp = BoxProtocol.fingerprint(store.identity().second)
            val reader = BoxProtocol.LineReader(c.inputStream)
            val out = c.outputStream
            while (true) {
                val req = reader.next() ?: break
                lines++
                stage = "pendant la demande « ${req.optString("cmd").take(24)} »"
                val t0 = System.currentTimeMillis()
                val id = req.optString("id")
                val cmd = req.optString("cmd")
                val trusted = store.phones().containsKey(clientFp)
                val res = try {
                    when {
                        cmd == "pair_start" -> pairStart()
                        cmd == "pair_spake" -> pairSpake(req, clientFp, myFp).also { spake = it.second }.first
                        cmd == "pair_spake_confirm" -> pairSpakeConfirm(req, spake, clientFp).also { spake = null }
                        cmd == "pair_confirm" -> err("Mettez à jour l'appli Contrat parental du téléphone : l'appairage a été rendu plus sûr.")
                        cmd == "family_sync" && sibling -> host.familySync(req, clientFp, c.inetAddress?.hostAddress)
                        !trusted -> err("Téléphone non appairé")
                        cmd == "subscribe" -> { c.soTimeout = 0; subscribers += out; subscribed = out; JSONObject().put("ok", true) }
                        else -> host.command(cmd, req, store.phones()[clientFp] ?: "téléphone", clientFp)
                    }
                } catch (e: Throwable) {
                    err(e.message ?: "Erreur")   // jamais d'arrêt de l'appli sur une erreur
                }
                synchronized(out) { BoxProtocol.write(out, res.put("id", id)) }
                stage = "après la réponse"
                (System.currentTimeMillis() - t0).let { if (it > SLOW_MS) trace.note(ip, "servie lentement : ${req.optString("cmd").take(24)} en $it ms") }
                // Appareil inconnu : seulement l'appairage ; autre appareil de la famille : un seul échange par connexion
                if (!store.phones().containsKey(clientFp) && (sibling || cmd !in PAIR_CMDS || lines >= 6)) break
                if (cmd == "subscribe" && subscribed != null) host.pendingPin()?.let { (pid, title) ->
                    synchronized(out) { runCatching { BoxProtocol.write(out, JSONObject().put("event", "pin_request").put("id", pid).put("title", title)) } }
                }
            }
        } catch (e: SocketException) {
            if (stage != "après la réponse") trace.note(ip, "fermée $stage : ${e.javaClass.simpleName} ${e.message ?: ""}".trim())
        } catch (e: Throwable) {
            if (stage != "après la réponse") trace.note(ip, "fermée $stage : ${e.javaClass.simpleName} ${e.message ?: ""}".trim())
            // Message piégé (trop imbriqué, trop long, illisible) : on ferme cette connexion, rien d'autre.
        } finally {
            subscribed?.let { subscribers.remove(it) }
            if (countedUntrusted) untrusted.decrementAndGet()
            runCatching { c.close() }
            active.decrementAndGet()
        }
    }

    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg)

    private val deviceName get() = (Build.MANUFACTURER?.replaceFirstChar { it.uppercase() }.orEmpty() + " " + (Build.MODEL ?: "")).trim().ifBlank { "Appareil Android" }

    @Synchronized
    private fun pairStart(): JSONObject {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPairStart < 5_000) return err("Patientez quelques secondes avant une nouvelle demande")
        lastPairStart = now
        val base = JSONObject().put("ok", true).put("box", deviceName).put("kind", KIND).put("spake", true)
        if (store.phones().isNotEmpty()) {
            val how = if (store.hasPin()) "avec le code parent sur l'appareil de l'enfant (ou sur votre téléphone)" else "sur le téléphone du parent déjà appairé"
            pairCode = null
            if (awaitingApproval && now < approvalExpiry) return base.put("approval", true).put("message", "Validez d'abord $how")
            awaitingApproval = true; approvalExpiry = now + 180_000
            host.approvePairing(onOk = { showCode() }, onCancel = { synchronized(this) { awaitingApproval = false } })
            return base.put("approval", true).put("message", "Validez $how, puis saisissez le code affiché")
        }
        showCode()
        return base
    }

    @Synchronized
    private fun showCode() {
        val code = BoxProtocol.newPairingCode()
        awaitingApproval = false
        pairCode = code; pairExpiry = SystemClock.elapsedRealtime() + 120_000; pairAttempts = 0
        host.showPairingCode(code, 120_000)
    }

    /** SPAKE2 : chaque essai ne teste qu'un code, et compte parmi les 3 essais du code affiché. */
    @Synchronized
    private fun pairSpake(req: JSONObject, clientFp: String, myFp: String): Pair<JSONObject, Spake2.Session?> {
        val code = pairCode ?: return err(if (awaitingApproval) "Validez d'abord sur l'appareil de l'enfant ou sur le téléphone du parent, puis saisissez le code affiché" else "Aucun appairage en cours") to null
        if (SystemClock.elapsedRealtime() > pairExpiry) { pairCode = null; host.hidePairingCode(); return err("Code expiré, recommencez") to null }
        pairAttempts++
        if (pairAttempts > 3) { pairCode = null; host.hidePairingCode(); return err("Trop d'essais, recommencez") to null }
        val s = Spake2.box(code)
        return try {
            s.finish(req.optString("x"), clientFp, myFp)
            JSONObject().put("ok", true).put("y", s.message) to s
        } catch (e: Exception) { err("Échange invalide") to null }
    }

    @Synchronized
    private fun pairSpakeConfirm(req: JSONObject, s: Spake2.Session?, clientFp: String): JSONObject {
        if (s == null || pairCode == null) return err("Aucun appairage en cours")
        if (!BoxProtocol.safeEquals(s.phoneConfirm(), req.optString("confirm"))) {
            if (pairAttempts >= 3) { pairCode = null; host.hidePairingCode() }
            return err(if (pairAttempts >= 3) "Trop d'essais, recommencez" else "Code incorrect")
        }
        pairCode = null
        host.hidePairingCode()
        store.addPhone(clientFp, req.optString("name", "Téléphone"))
        EnfantLog.log("APPAIRAGE", "Nouveau téléphone de parent appairé : ${req.optString("name", "Téléphone").take(60)}")
        return JSONObject().put("ok", true).put("confirm", s.boxConfirm()).put("box", deviceName).put("kind", KIND)
    }

    companion object {
        /** Service annoncé sur le Wi-Fi, cherché par l'appli du parent. */
        const val SERVICE_TYPE = "_contratenfant._tcp."
        /** Sorte d'appareil, renvoyée à l'appairage et dans le statut. */
        const val KIND = "enfant"
        @Volatile private var current: EnfantServer? = null
        const val MAX_UNTRUSTED = 3
        /** Demande servie en plus de 3 s : notée (l'autre appareil abandonne à 8 s). */
        const val SLOW_MS = 3_000L
        const val MAX_ACTIVE = 24
        const val MAX_PER_IP = 6
        const val HANDSHAKE_TIMEOUT_MS = 8_000
        const val STALE_HANDSHAKE_MS = 1_500L
        val PAIR_CMDS = setOf("pair_start", "pair_spake", "pair_spake_confirm", "pair_confirm")
    }
}
