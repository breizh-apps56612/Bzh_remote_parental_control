package fr.paul.telecommande.box

import android.os.SystemClock
import fr.paul.telecommande.shared.BoxProtocol
import org.json.JSONObject
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.SocketException
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * Serveur local (réseau de la maison uniquement) qui répond aux téléphones appairés.
 * TLS avec certificat client obligatoire ; seuls les téléphones appairés ont accès aux commandes.
 */
class Server(private val guard: GuardService) {
    private val store = BoxStore.get(guard)
    private val pool = Executors.newCachedThreadPool()
    private val active = AtomicInteger(0)
    /** Connexions de téléphones non appairés : peu nombreuses et courtes, pour qu'elles ne bloquent jamais celui du parent. */
    private val untrusted = AtomicInteger(0)
    /** Connexions d'autres appareils qui tournent mal : notées au journal (une ligne toutes les 10 s au plus). */
    private val trace = fr.paul.telecommande.shared.ConnTrace({ BoxLog.log("RÉSEAU", it) })
    /** Connexions ouvertes par adresse : un seul appareil du Wi-Fi ne peut pas occuper toutes les places. */
    private val perIp = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()

    /** Connexions acceptées dont la poignée de main TLS n'est pas finie (une connexion muette y reste). */
    private class Pending(val socket: SSLSocket, val ip: String, val since: Long)
    private val handshaking = java.util.concurrent.ConcurrentLinkedQueue<Pending>()

    /**
     * Toutes les places sont prises : on ferme la plus ancienne connexion encore muette (poignée de main
     * commencée depuis plus de [STALE_HANDSHAKE_MS]) pour faire de la place. Un téléphone qui se connecte
     * vraiment finit sa poignée de main en une fraction de seconde : il n'est jamais visé.
     * Avant : 40 connexions muettes (stress test du 27/11) suffisaient à refuser le téléphone du parent.
     */
    private fun evictStale(ip: String?): Boolean {
        val now = SystemClock.elapsedRealtime()
        val victim = handshaking.filter { (ip == null || it.ip == ip) && now - it.since > STALE_HANDSHAKE_MS }
            .minByOrNull { it.since } ?: return false
        if (!handshaking.remove(victim)) return false
        runCatching { victim.socket.close() }
        return true
    }
    private var socket: SSLServerSocket? = null
    @Volatile private var running = false

    /** Connexions « subscribe » ouvertes : on y pousse les événements (demandes de temps…). */
    private val subscribers = CopyOnWriteArrayList<OutputStream>()

    // Appairage : un seul code actif, 2 minutes, 3 essais
    private var pairCode: String? = null
    private var pairExpiry = 0L
    private var pairAttempts = 0
    private var lastPairStart = 0L
    /** Un téléphone est déjà appairé et un code parent existe : le code ne s'affiche qu'après validation du parent. */
    private var awaitingApproval = false
    private var approvalExpiry = 0L

    fun start() {
        if (running) return
        // Un seul serveur par processus : si le service d'accessibilité est reconnecté sans être détruit,
        // l'ancien serveur (et son fil « box-ping ») est arrêté au lieu de s'empiler.
        synchronized(Server::class.java) {
            current?.takeIf { it !== this }?.stop()
            current = this
        }
        running = true
        // Signal de vie toutes les 20 s : le téléphone repère tout de suite un lien mort et se reconnecte.
        Thread {
            while (running) {
                SystemClock.sleep(20_000)
                if (running && subscribers.isNotEmpty()) push(JSONObject().put("event", "ping"))
            }
        }.apply { isDaemon = true; name = "box-ping" }.start()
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

    // ---------- Annonce sur le Wi-Fi (mDNS) : le téléphone du parent retrouve la TV quand son adresse change ----------

    @Volatile private var announced: android.net.nsd.NsdManager.RegistrationListener? = null

    private fun announce() {
        if (announced != null) return
        val nsd = guard.getSystemService(android.content.Context.NSD_SERVICE) as? android.net.nsd.NsdManager ?: return
        val info = android.net.nsd.NsdServiceInfo().apply {
            serviceName = "Contrat parental TV · ${android.os.Build.MODEL ?: "TV"}".take(60)
            serviceType = SERVICE_TYPE
            port = BoxProtocol.PORT
            // Empreinte de la TV : retrouvée par le téléphone (et les appareils des enfants) même à une nouvelle adresse
            runCatching { setAttribute("fp", BoxProtocol.fingerprint(store.identity().second)) }
        }
        val l = object : android.net.nsd.NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: android.net.nsd.NsdServiceInfo) { BoxLog.log("RÉSEAU", "Annoncée sur le Wi-Fi : ${i.serviceName}") }
            override fun onRegistrationFailed(i: android.net.nsd.NsdServiceInfo, code: Int) { BoxLog.log("RÉSEAU", "Annonce sur le Wi-Fi refusée ($code)"); announced = null }
            override fun onServiceUnregistered(i: android.net.nsd.NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: android.net.nsd.NsdServiceInfo, code: Int) {}
        }
        announced = l
        runCatching { nsd.registerService(info, android.net.nsd.NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { announced = null }
    }

    private fun withdraw() {
        val l = announced ?: return
        announced = null
        runCatching { (guard.getSystemService(android.content.Context.NSD_SERVICE) as android.net.nsd.NsdManager).unregisterService(l) }
    }

    /** Attend (au plus [ms]) que les événements en file soient partis, avant une coupure de la protection. */
    fun flush(ms: Long) {
        val done = java.util.concurrent.CountDownLatch(1)
        runCatching { pushExec.execute { done.countDown() } }
        runCatching { done.await(ms, java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    /** Envois aux téléphones abonnés : un seul fil, dans l'ordre, jamais sur le fil principal. */
    private val pushExec = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "box-push").apply { isDaemon = true } }

    /**
     * Prévient les téléphones (appli à l'écran, demande de temps, code parent…).
     * Avant : appelé depuis le fil principal, l'écriture réseau était refusée par Android
     * (NetworkOnMainThreadException) et le téléphone était retiré des abonnés sans rien recevoir.
     */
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

    private fun handle(c: SSLSocket, handshakeDone: () -> Unit = {}) {
        active.incrementAndGet()
        var subscribed: OutputStream? = null
        var countedUntrusted = false
        val ip = c.inetAddress?.hostAddress
        var stage = "pendant la poignée de main"
        try {
            // Poignée de main TLS courte : une connexion muette est fermée vite et ne bloque pas le parent.
            c.soTimeout = HANDSHAKE_TIMEOUT_MS
            c.startHandshake()
            handshakeDone()
            stage = "avant toute demande"
            c.soTimeout = 30_000
            val peer = c.session.peerCertificates.firstOrNull() as? X509Certificate ?: return
            val clientFp = BoxProtocol.fingerprint(peer)
            // Appareil d'un enfant de la famille (donné par le téléphone du parent) : seulement « family_sync »
            val sibling = !store.phones().containsKey(clientFp) && guard.isFamily(clientFp)
            if (!store.phones().containsKey(clientFp) && !sibling) {
                countedUntrusted = true
                if (untrusted.incrementAndGet() > MAX_UNTRUSTED) { trace.note(ip, "refusée : appareil inconnu, déjà $MAX_UNTRUSTED en cours"); return }
                c.soTimeout = 15_000
            }
            var lines = 0
            var spake: fr.paul.telecommande.shared.Spake2.Session? = null
            val boxFp = BoxProtocol.fingerprint(store.identity().second)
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
                        cmd == "pair_spake" -> pairSpake(req, clientFp, boxFp).also { spake = it.second }.first
                        cmd == "pair_spake_confirm" -> pairSpakeConfirm(req, spake, clientFp).also { spake = null }
                        // Ancien appairage (preuve HMAC) : le code pouvait être retrouvé hors ligne par une fausse box.
                        cmd == "pair_confirm" -> err("Mettez à jour l'appli Contrat parental du téléphone : l'appairage a été rendu plus sûr.")
                        cmd == "family_sync" && sibling -> guard.familySync(req, clientFp, c.inetAddress?.hostAddress)
                        !trusted -> err("Téléphone non appairé")
                        cmd == "subscribe" -> {
                            c.soTimeout = 0
                            subscribers += out; subscribed = out
                            JSONObject().put("ok", true)
                        }
                        else -> guard.command(cmd, req, store.phones()[clientFp] ?: "téléphone", clientFp)
                    }
                } catch (e: Throwable) {
                    // Throwable et pas seulement Exception : une erreur (pile, mémoire) ne doit jamais tuer l'appli Box
                    err(e.message ?: "Erreur")
                }
                synchronized(out) { BoxProtocol.write(out, res.put("id", id)) }
                stage = "après la réponse"
                (System.currentTimeMillis() - t0).let { if (it > SLOW_MS) trace.note(ip, "servie lentement : ${req.optString("cmd").take(24)} en $it ms") }
                // Téléphone inconnu : seulement l'appairage, quelques messages, puis on ferme ; appareil de la famille : un échange
                if (!store.phones().containsKey(clientFp) && (sibling || cmd !in PAIR_CMDS || lines >= 6)) break
                // Téléphone qui vient de se (re)connecter : on lui renvoie la demande de code en cours.
                if (cmd == "subscribe" && subscribed != null) guard.overlays.pendingPin?.let { (pid, title) ->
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

    companion object {
        @Volatile private var current: Server? = null
        /** Service annoncé par la TV sur le Wi-Fi (même valeur que Discovery.BOX_SERVICE dans l'appli du parent). */
        const val SERVICE_TYPE = "_contrattv._tcp."
        const val MAX_UNTRUSTED = 3
        /** Demande servie en plus de 3 s : notée (l'autre appareil abandonne à 8 s). */
        const val SLOW_MS = 3_000L
        const val MAX_ACTIVE = 24
        const val MAX_PER_IP = 6
        const val HANDSHAKE_TIMEOUT_MS = 8_000
        const val STALE_HANDSHAKE_MS = 1_500L
        val PAIR_CMDS = setOf("pair_start", "pair_spake", "pair_spake_confirm", "pair_confirm")
    }

    @Synchronized
    private fun pairStart(): JSONObject {
        val now = SystemClock.elapsedRealtime()
        if (now - lastPairStart < 5_000) return err("Patientez quelques secondes avant une nouvelle demande")
        lastPairStart = now
        val box = android.os.Build.MODEL ?: "Android TV"
        // Déjà un téléphone de parent + un code parent : un enfant ne doit pas pouvoir appairer son propre téléphone
        // simplement en lisant le code affiché sur la TV. Le parent valide d'abord (code sur la TV ou empreinte sur son téléphone).
        // Même sans code parent : un téléphone déjà appairé doit valider (sinon l'enfant appaire le sien en lisant la TV).
        if (store.phones().isNotEmpty()) {
            val how = if (store.hasPin()) "avec le code parent sur la TV (ou sur votre téléphone)" else "sur le téléphone du parent déjà appairé"
            pairCode = null
            if (awaitingApproval && now < approvalExpiry) return JSONObject().put("ok", true).put("box", box).put("approval", true)
                .put("message", "Validez d'abord $how").put("spake", true)
            awaitingApproval = true; approvalExpiry = now + 180_000
            guard.approvePairing(onOk = { showCode() }, onCancel = { synchronized(this) { awaitingApproval = false } })
            return JSONObject().put("ok", true).put("box", box).put("approval", true)
                .put("message", "Validez $how, puis saisissez le code affiché").put("spake", true)
        }
        showCode()
        return JSONObject().put("ok", true).put("box", box).put("spake", true)
    }

    @Synchronized
    private fun showCode() {
        val code = BoxProtocol.newPairingCode()
        awaitingApproval = false
        pairCode = code; pairExpiry = SystemClock.elapsedRealtime() + 120_000; pairAttempts = 0
        guard.overlays.showPairingCode(code, 120_000)
    }

    /** Étape 2 (SPAKE2) : chaque essai ne teste qu'un code, et compte parmi les 3 essais du code affiché. */
    @Synchronized
    private fun pairSpake(req: JSONObject, clientFp: String, boxFp: String): Pair<JSONObject, fr.paul.telecommande.shared.Spake2.Session?> {
        val code = pairCode ?: return err(if (awaitingApproval) "Validez d'abord sur la TV ou sur le téléphone du parent, puis saisissez le code affiché" else "Aucun appairage en cours") to null
        if (SystemClock.elapsedRealtime() > pairExpiry) { pairCode = null; guard.overlays.hidePairingCode(); return err("Code expiré, recommencez") to null }
        pairAttempts++
        if (pairAttempts > 3) { pairCode = null; guard.overlays.hidePairingCode(); return err("Trop d'essais, recommencez") to null }
        val s = fr.paul.telecommande.shared.Spake2.box(code)
        return try {
            s.finish(req.optString("x"), clientFp, boxFp)
            JSONObject().put("ok", true).put("y", s.message) to s
        } catch (e: Exception) { err("Échange invalide") to null }
    }

    @Synchronized
    private fun pairSpakeConfirm(req: JSONObject, s: fr.paul.telecommande.shared.Spake2.Session?, clientFp: String): JSONObject {
        if (s == null || pairCode == null) return err("Aucun appairage en cours")
        if (!BoxProtocol.safeEquals(s.phoneConfirm(), req.optString("confirm"))) {
            if (pairAttempts >= 3) { pairCode = null; guard.overlays.hidePairingCode() }
            return err(if (pairAttempts >= 3) "Trop d'essais, recommencez" else "Code incorrect")
        }
        pairCode = null
        guard.overlays.hidePairingCode()
        store.addPhone(clientFp, req.optString("name", "Téléphone"))
        return JSONObject().put("ok", true).put("confirm", s.boxConfirm()).put("box", android.os.Build.MODEL ?: "Android TV")
    }
}
