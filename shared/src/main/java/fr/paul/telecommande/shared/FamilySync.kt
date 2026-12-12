package fr.paul.telecommande.shared

import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Calendar
import javax.net.ssl.SSLSocket

/*
 * La famille : la TV (appli Box) et les téléphones et tablettes des enfants (appli Contrat parental Enfant) se
 * synchronisent directement entre eux sur le Wi-Fi de la maison, même téléphone du parent éteint ou absent :
 *  - le temps du jour de chaque enfant (utilisé et bonus) : un seul temps d'écran, tous écrans confondus ;
 *  - son profil (contrat, temps par jour, extinction du soir…) et les horaires de la famille : le plus récent gagne.
 * Le téléphone du parent donne à chaque appareil la liste des autres (empreinte de leur certificat, adresse) : un
 * appareil n'échange qu'avec ceux-là, en TLS des deux côtés, et vérifie l'empreinte de celui qui lui répond.
 */

/** Un autre appareil protégé de la famille (donné par le téléphone du parent, commande « set_family »). */
data class FamilyMember(val fp: String, val name: String, val host: String, val port: Int = BoxProtocol.PORT) {
    fun toJson(): JSONObject = JSONObject().put("fp", fp).put("name", name).put("host", host).put("port", port)

    companion object {
        private val FP = Regex("[0-9a-f]{64}")
        fun fromJson(o: JSONObject?): FamilyMember? {
            o ?: return null
            val fp = o.optString("fp").lowercase().takeIf { FP.matches(it) } ?: return null
            val host = o.optString("host").trim().take(64).takeIf { it.isNotEmpty() } ?: return null
            val port = o.optInt("port", BoxProtocol.PORT).takeIf { it in 1..65535 } ?: BoxProtocol.PORT
            return FamilyMember(fp, o.optString("name").take(60), host, port)
        }

        fun listFrom(a: JSONArray?): List<FamilyMember> =
            if (a == null) emptyList() else (0 until a.length()).mapNotNull { fromJson(a.optJSONObject(it)) }.distinctBy { it.fp }.take(FamilySync.MAX_MEMBERS)
    }
}

object FamilySync {
    const val MAX_MEMBERS = 12
    const val DAY_MS = 24 * 3_600_000L
    /** Champs des horaires de la famille, partagés entre la TV et les appareils des enfants. */
    private val SCHEDULE_KEYS = listOf("dailyTotalMin", "bedtimeEnabled", "bedtimeStart", "bedtimeEnd", "activeFrom", "activeTo", "activeDays", "requestMinutes")

    /** Jour local (AAAAMMJJ) : le même sur tous les appareils de la maison. */
    fun dayKey(now: Long): Int {
        val c = Calendar.getInstance().apply { timeInMillis = now }
        return c.get(Calendar.YEAR) * 10_000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH)
    }

    private fun schedule(r: BoxRules): JSONObject {
        val all = r.toJson()
        return JSONObject().apply { SCHEDULE_KEYS.forEach { put(it, all.get(it)) } }
    }

    private fun sameSchedule(a: BoxRules, b: BoxRules) = schedule(a).toString() == schedule(b).toString()
    private fun content(p: Profile) = p.copy(rev = 0).toJson().toString()

    /** Ce qu'un appareil partage avec les autres : ses profils (avec leur révision) et les horaires de la famille. */
    fun shared(r: BoxRules): JSONObject = JSONObject()
        .put("profiles", JSONArray().apply { r.profiles.forEach { put(it.toJson()) } })
        .put("schedule", schedule(r).put("rev", r.scheduleRev))
        .put("removed", JSONObject().apply { r.removedProfiles.forEach { (k, v) -> put(k, v) } })

    /** Écran de la famille (TV, tablette partagée) : il porte tous les enfants. Le téléphone d'un enfant ne porte que lui. */
    fun isFamilyScreen(r: BoxRules) = r.defaultProfile.isBlank() || r.profiles.count { !it.unlimited } > 1

    /** Retraits gardés : les 64 plus récents, 90 jours au plus. */
    private fun prune(m: MutableMap<String, Long>, now: Long) {
        m.entries.removeAll { now > 0 && it.value in 1 until now - 90 * DAY_MS }
        if (m.size > 64) m.entries.sortedBy { it.value }.take(m.size - 64).forEach { m.remove(it.key) }
    }

    /**
     * Côté téléphone du parent, juste avant d'enregistrer des règles modifiées : chaque profil changé (et les horaires
     * s'ils ont changé) reçoit l'heure du changement, pour être repris par les autres appareils de la famille.
     * Un profil nouveau sur cet appareil garde sa révision (copie fidèle de celui d'un autre appareil, ou 0).
     */
    fun stamp(before: BoxRules, after: BoxRules, now: Long) {
        after.profiles.forEach { p ->
            val old = before.profiles.firstOrNull { it.id == p.id } ?: return@forEach
            p.rev = if (content(old) == content(p)) maxOf(old.rev, p.rev) else maxOf(now, old.rev + 1, p.rev + 1)
        }
        after.scheduleRev = if (sameSchedule(before, after)) maxOf(before.scheduleRev, after.scheduleRev)
            else maxOf(now, before.scheduleRev + 1, after.scheduleRev + 1)
        // Enfant retiré : daté, pour que les autres écrans le retirent aussi (et ne le rendent pas à celui-ci)
        before.removedProfiles.forEach { (k, v) -> if ((after.removedProfiles[k] ?: 0L) < v) after.removedProfiles[k] = v }
        before.profiles.filter { b -> after.profiles.none { it.id == b.id } && b.id.isNotBlank() }
            .forEach { after.removedProfiles[it.id] = maxOf(now, it.rev + 1) }
        // Enfant ajouté (ou rajouté) : il l'emporte sur un ancien retrait du même id
        after.profiles.forEach { p -> after.removedProfiles[p.id]?.let { t -> if (before.profiles.none { it.id == p.id }) { p.rev = maxOf(p.rev, t + 1, now) } } }
        after.removedProfiles.keys.removeAll { k -> after.profiles.any { it.id == k && it.rev > (after.removedProfiles[k] ?: 0L) } }
        prune(after.removedProfiles, now)
    }

    /**
     * Côté appareil : profils et horaires reçus d'un autre appareil de la famille. Un enfant déjà présent ici est mis à
     * jour si la version reçue est plus récente et différente. Sur un écran de la famille ([isFamilyScreen] : TV, tablette
     * partagée), un enfant nouveau est ajouté et un enfant retiré par le parent est retiré ; le téléphone d'un enfant ne
     * porte que lui. Renvoie les nouvelles règles (numéro de version à poser par l'appelant), ou null si rien ne change.
     */
    fun adopt(local: BoxRules, shared: JSONObject?): BoxRules? {
        shared ?: return null
        val a = shared.optJSONArray("profiles")
        val incoming = if (a == null) emptyList() else (0 until minOf(a.length(), 32)).mapNotNull { a.optJSONObject(it)?.let(Profile::fromJson) }
        var changed = false
        val family = isFamilyScreen(local)
        // Retraits reçus : gardés ici aussi (pour les relayer), le plus récent gagne
        val removed = HashMap(local.removedProfiles)
        shared.optJSONObject("removed")?.let { m ->
            m.keys().asSequence().take(64).forEach { k -> val t = m.optLong(k); if (k.isNotBlank() && k.length <= 64 && t > (removed[k] ?: 0L)) removed[k] = t }
        }
        val profiles = local.profiles.map { p ->
            val r = incoming.firstOrNull { it.id.isNotBlank() && it.id == p.id }
            if (r != null && r.rev > p.rev && content(r) != content(p)) { changed = true; r } else p
        }.filter { p ->
            // Retiré par le parent après sa dernière modification ; jamais l'enfant fixé sur cet appareil
            val gone = family && p.id != local.defaultProfile && (removed[p.id] ?: 0L) > p.rev
            if (gone) changed = true
            !gone
        }.toMutableList()
        if (family) incoming.forEach { r ->
            if (r.id.isNotBlank() && profiles.none { it.id == r.id } && r.rev >= (removed[r.id] ?: -1L) + 1 && profiles.size < 32) {
                profiles += r; changed = true
            }
        }
        if (removed != local.removedProfiles) changed = true
        var out = local.copy(profiles = profiles, removedProfiles = removed.toMutableMap())
        val s = shared.optJSONObject("schedule")
        val sRev = s?.optLong("rev") ?: 0L
        if (s != null && sRev > local.scheduleRev) {
            // Valeurs relues comme des règles complètes : bornes vérifiées, rien d'illisible n'entre
            val o = BoxRules.fromJson(local.toJson().apply { SCHEDULE_KEYS.forEach { k -> if (s.has(k)) put(k, s.get(k)) } })
            if (!sameSchedule(o, local)) {
                changed = true
                out = out.copy(dailyTotalMin = o.dailyTotalMin, bedtimeEnabled = o.bedtimeEnabled, bedtimeStart = o.bedtimeStart,
                    bedtimeEnd = o.bedtimeEnd, activeFrom = o.activeFrom, activeTo = o.activeTo, activeDays = o.activeDays,
                    requestMinutes = o.requestMinutes, scheduleRev = sRev)
            }
        }
        return if (changed) out else null
    }
}

/**
 * Temps du jour de chaque enfant sur chaque appareil de la famille : utilisé et bonus (ms). Les deux ne font que monter
 * dans la journée : fusionner deux états revient à garder le plus grand (aucun conflit, aucun double compte, et un
 * appareil peut relayer ce qu'il sait d'un troisième). Appareil (empreinte) → profil → [utilisé, bonus], pour [day].
 */
class FamilyCounters {
    var day = 0
        private set
    private val data = HashMap<String, HashMap<String, LongArray>>()

    private fun roll(d: Int) { if (d != day) { data.clear(); day = d } }
    private fun clamp(v: Long) = v.coerceIn(0, FamilySync.DAY_MS)

    @Synchronized
    fun setOwn(fp: String, today: Int, values: Map<String, LongArray>) {
        roll(today)
        data[fp] = HashMap(values.mapValues { (_, v) -> longArrayOf(clamp(v[0]), clamp(v[1])) })
    }

    /** Ajoute ce qu'un autre appareil sait (de lui et des autres) ; jamais pour soi-même : son propre compte fait foi. */
    @Synchronized
    fun merge(o: JSONObject?, ownFp: String, members: Set<String>, today: Int): Boolean {
        if (o == null || o.optInt("day") != today) return false
        roll(today)
        val devices = o.optJSONObject("devices") ?: return false
        var changed = false
        devices.keys().forEach { fp ->
            if (fp == ownFp || fp !in members) return@forEach
            val profs = devices.optJSONObject(fp) ?: return@forEach
            val cur = data.getOrPut(fp) { HashMap() }
            profs.keys().asSequence().take(32).forEach { pid ->
                val a = profs.optJSONArray(pid)
                if (a != null && pid.length <= 64) {
                    val used = clamp(a.optLong(0)); val bonus = clamp(a.optLong(1))
                    val c = cur[pid]
                    if (c == null) { cur[pid] = longArrayOf(used, bonus); changed = true }
                    else {
                        if (used > c[0]) { c[0] = used; changed = true }
                        if (bonus > c[1]) { c[1] = bonus; changed = true }
                    }
                }
            }
        }
        return changed
    }

    /** Temps des autres appareils pour un profil : [utilisé, bonus]. */
    @Synchronized
    fun others(ownFp: String, today: Int, pid: String): LongArray {
        if (today != day) return longArrayOf(0, 0)
        var u = 0L; var b = 0L
        data.forEach { (fp, m) -> if (fp != ownFp) m[pid]?.let { u += it[0]; b += it[1] } }
        return longArrayOf(u, b)
    }

    /** Temps d'un profil appareil par appareil (hors celui-ci), pour le détail montré au parent. */
    @Synchronized
    fun perDevice(ownFp: String, today: Int, pid: String): Map<String, Long> =
        if (today != day) emptyMap() else data.filterKeys { it != ownFp }.mapNotNull { (fp, m) -> m[pid]?.let { fp to it[0] } }.toMap()

    /** Appareils retirés de la famille : leur temps ne compte plus. */
    @Synchronized
    fun keepOnly(fps: Set<String>, ownFp: String) { data.keys.retainAll(fps + ownFp) }

    @Synchronized
    fun toJson(): JSONObject {
        val d = JSONObject()
        data.forEach { (fp, m) -> d.put(fp, JSONObject().apply { m.forEach { (pid, v) -> put(pid, JSONArray().put(v[0]).put(v[1])) } }) }
        return JSONObject().put("day", day).put("devices", d)
    }

    @Synchronized
    fun load(o: JSONObject?, ownFp: String, members: Set<String>) {
        if (o == null) return
        val d = o.optInt("day")
        data.clear(); day = d
        merge(o, ownFp, members, d)
    }
}

/**
 * Lien de la famille pour un appareil protégé (appli Box ou appli enfant) : liste des autres appareils, compteurs du
 * jour, échanges directs avec chacun (client), réponses aux autres (serveur, commande « family_sync »).
 */
class FamilyHub(private val port: Port) {
    interface Port {
        fun identity(): Pair<PrivateKey, X509Certificate>
        /** Persistance (préférences de l'appli). */
        fun load(key: String): String?
        fun save(key: String, value: String)
        /** Heure de confiance (horloge protégée contre les changements d'heure). */
        fun now(): Long
        /** Profil → ms passés aujourd'hui sur cet appareil. */
        fun ownUsage(now: Long): Map<String, Long>
        fun rules(): BoxRules
        /** Profils ou horaires plus récents reçus : [transform] donne les nouvelles règles (ou null) à partir des règles actuelles. */
        fun updateRules(from: String, transform: (BoxRules) -> BoxRules?)
        /** Temps d'un autre appareil reçu : réévaluer. */
        fun countersChanged()
        fun log(msg: String)
    }

    private val ownFp: String by lazy { BoxProtocol.fingerprint(port.identity().second) }
    @Volatile private var members: List<FamilyMember> = FamilyMember.listFrom(runCatching { JSONArray(port.load(K_MEMBERS) ?: "[]") }.getOrNull())
    private val counters = FamilyCounters().apply {
        runCatching { load(JSONObject(port.load(K_COUNTERS) ?: "{}"), ownFp, members.map { it.fp }.toSet()) }
    }
    private var bonusDay = 0
    private val bonus = HashMap<String, Long>().apply {
        runCatching {
            val o = JSONObject(port.load(K_BONUS) ?: "{}")
            bonusDay = o.optInt("day")
            o.optJSONObject("ms")?.let { m -> m.keys().forEach { put(it, m.optLong(it)) } }
        }
    }
    /** Dernier échange réussi avec chaque appareil (ms), et dernière réussite ou échec annoncée au journal. */
    private val lastOk = HashMap<String, Long>()
    private val reachable = HashMap<String, Boolean>()
    /** Dernier échange réussi **lancé par cet appareil** (lastOk compte aussi ceux que l'autre a lancés). */
    private val lastOut = HashMap<String, Long>()
    /** Dernier échec lancé d'ici : étape (connexion, poignée de main, envoi, réponse), erreur et durée. */
    private val lastError = HashMap<String, String>()
    @Volatile private var lastSync = 0L
    /** Échange demandé tout de suite (règles, bonus, réveil…) : gardé tant qu'un échange ne l'a pas pris en charge. */
    private val soon = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Échange raté : nouvel essai à [retryAt] (3 s, 6 s, 12 s, 24 s, 48 s), puis au rythme normal. */
    @Volatile private var retryAt = 0L
    @Volatile private var failures = 0

    @Synchronized fun members(): List<FamilyMember> = members
    @Synchronized fun isMember(fp: String) = members.any { it.fp == fp }
    @Synchronized fun lastOk(fp: String): Long = lastOk[fp] ?: 0L
    @Synchronized fun lastOut(fp: String): Long = lastOut[fp] ?: 0L
    @Synchronized fun lastError(fp: String): String = lastError[fp] ?: ""

    /** Liste donnée par le téléphone du parent : les autres appareils protégés de la famille. */
    fun setMembers(list: List<FamilyMember>) {
        val clean = list.filter { it.fp != ownFp }.distinctBy { it.fp }.take(FamilySync.MAX_MEMBERS)
        synchronized(this) {
            members = clean
            counters.keepOnly(clean.map { it.fp }.toSet(), ownFp)
            port.save(K_MEMBERS, JSONArray().apply { clean.forEach { put(it.toJson()) } }.toString())
            port.save(K_COUNTERS, counters.toJson().toString())
        }
        port.log(if (clean.isEmpty()) "Famille : aucun autre appareil" else "Famille : " + clean.joinToString { it.name.ifBlank { it.host } })
        failures = 0; retryAt = 0L
        soon.set(true)
    }

    private fun rollBonus(today: Int) { if (today != bonusDay) { bonus.clear(); bonusDay = today } }

    /** Bonus accordé ici à un enfant (demande acceptée, code parent, bonus du parent) : compté aussi sur ses autres appareils. */
    fun addBonus(profileId: String, ms: Long) {
        if (profileId.isBlank() || ms <= 0) return
        synchronized(this) {
            rollBonus(FamilySync.dayKey(port.now()))
            bonus[profileId] = ((bonus[profileId] ?: 0L) + ms).coerceAtMost(FamilySync.DAY_MS)
            port.save(K_BONUS, JSONObject().put("day", bonusDay).put("ms", JSONObject().apply { bonus.forEach { (k, v) -> put(k, v) } }).toString())
        }
        soon.set(true)
    }

    /** Temps des autres appareils de la famille pour un enfant aujourd'hui : [utilisé, bonus] (ms). */
    fun others(profileId: String?, now: Long): LongArray =
        if (profileId.isNullOrBlank() || members.isEmpty()) longArrayOf(0, 0) else counters.others(ownFp, FamilySync.dayKey(now), profileId)

    /** Détail par appareil (nom → ms utilisés aujourd'hui) pour le tableau de bord du parent. */
    fun detail(profileId: String, now: Long): Map<String, Long> {
        val names = synchronized(this) { members.associate { it.fp to it.name } }
        return counters.perDevice(ownFp, FamilySync.dayKey(now), profileId).mapKeys { (fp, _) -> names[fp] ?: "Autre appareil" }
    }

    /** État envoyé aux autres : compteurs du jour (les siens à jour, ceux des autres tels que connus), profils et horaires. */
    fun state(): JSONObject {
        val now = port.now()
        val today = FamilySync.dayKey(now)
        val own = port.ownUsage(now)
        synchronized(this) {
            rollBonus(today)
            counters.setOwn(ownFp, today, (own.keys + bonus.keys).associateWith { longArrayOf(own[it] ?: 0L, bonus[it] ?: 0L) })
        }
        return JSONObject().put("v", 1).put("counters", counters.toJson()).put("shared", FamilySync.shared(port.rules()))
    }

    /** Ce qu'un autre appareil sait : temps fusionnés (le plus grand gagne), profils et horaires plus récents repris. */
    fun receive(from: String, ip: String?, state: JSONObject?) {
        state ?: return
        val member = synchronized(this) { members.firstOrNull { it.fp == from } } ?: return
        val known = synchronized(this) { members.map { it.fp }.toSet() }
        if (counters.merge(state.optJSONObject("counters"), ownFp, known, FamilySync.dayKey(port.now()))) {
            port.save(K_COUNTERS, counters.toJson().toString())
            port.countersChanged()
        }
        val shared = state.optJSONObject("shared")
        if (FamilySync.adopt(port.rules(), shared) != null) port.updateRules(member.name.ifBlank { "un autre appareil" }) { FamilySync.adopt(it, shared) }
        // Adresse vue sur une connexion vérifiée (empreinte de la famille) : l'appareil a peut-être changé d'adresse
        if (ip != null && ip != member.host) synchronized(this) {
            members = members.map { if (it.fp == from) it.copy(host = ip) else it }
            port.save(K_MEMBERS, JSONArray().apply { members.forEach { put(it.toJson()) } }.toString())
        }
    }

    /** Côté serveur : commande « family_sync » d'un autre appareil de la famille. */
    fun handle(req: JSONObject, from: String, ip: String?): JSONObject {
        receive(from, ip, req.optJSONObject("state"))
        synchronized(this) { lastOk[from] = System.currentTimeMillis() }
        return JSONObject().put("ok", true).put("state", state())
    }

    /** À relancer dès que possible (règles reçues, bonus accordé, appareil déverrouillé…). */
    fun soon() { soon.set(true) }

    /**
     * À appeler régulièrement sur un fil de fond : échange avec chaque autre appareil, au plus toutes les minutes
     * quand l'appareil sert ([active]), et tout de suite après [soon]. Renvoie le nombre d'appareils joints.
     * Un échange raté n'est pas perdu : il est retenté peu après (3 s, 6 s, 12 s, 24 s, 48 s), même appareil au repos,
     * sinon un changement fait sur la tablette n'arrivait sur la TV qu'au prochain échange de la TV (une minute ou plus).
     */
    fun maybeSync(active: Boolean): Int {
        val list = members()
        if (list.isEmpty()) return 0
        val t = System.currentTimeMillis()
        if (t - lastSync < MIN_GAP_MS) return 0
        val retry = retryAt in 1..t
        if (!soon.get() && !retry && (!active || t - lastSync < EVERY_MS)) return 0
        soon.set(false); lastSync = t; retryAt = 0L   // un soon() arrivé après cette ligne relancera un échange
        val joined = list.count { exchange(it) }
        if (joined < list.size && failures < MAX_RETRIES) { retryAt = t + (MIN_GAP_MS shl failures); failures++ }
        else if (joined == list.size) failures = 0
        return joined
    }

    private fun exchange(m: FamilyMember): Boolean {
        val start = System.currentTimeMillis()
        var stage = "connexion"
        var reason = ""
        val ok = try {
            val (key, cert) = port.identity()
            (BoxProtocol.sslContext(key, cert).socketFactory.createSocket() as SSLSocket).use { s ->
                s.connect(InetSocketAddress(m.host, m.port), CONNECT_MS)
                s.soTimeout = READ_MS
                stage = "poignée de main"
                s.startHandshake()
                val fp = BoxProtocol.fingerprint(s.session.peerCertificates[0] as X509Certificate)
                if (!BoxProtocol.safeEquals(fp, m.fp)) throw SecurityException("empreinte inattendue")
                stage = "envoi"
                BoxProtocol.write(s.outputStream, JSONObject().put("id", "famille").put("cmd", "family_sync").put("state", state()))
                stage = "réponse"
                val res = BoxProtocol.LineReader(s.inputStream).next()
                if (res?.optBoolean("ok") != true) throw IllegalStateException(res?.optString("error") ?: "pas de réponse")
                stage = "reprise"
                receive(m.fp, null, res.optJSONObject("state"))
            }
            true
        } catch (e: Exception) {
            reason = failure(stage, e, System.currentTimeMillis() - start)
            false
        }
        synchronized(this) {
            // Journal seulement quand ça change (joint ↔ injoignable, ou autre cause d'échec), pas à chaque essai
            if (ok) {
                lastOk[m.fp] = System.currentTimeMillis(); lastOut[m.fp] = lastOk[m.fp]!!
                lastError.remove(m.fp)
                if (reachable[m.fp] == false) port.log("Famille : ${m.name.ifBlank { m.host }} de nouveau joint")
            } else {
                val cause = reason.substringBefore(" après ")
                if (reachable[m.fp] != false || lastError[m.fp]?.substringBefore(" après ") != cause)
                    port.log("Famille : ${m.name.ifBlank { m.host }} injoignable ($reason, ${m.host}:${m.port})")
                lastError[m.fp] = reason
            }
            reachable[m.fp] = ok
        }
        return ok
    }

    companion object {
        /** Cause d'un échange raté, pour le journal : « réponse : Read timed out après 8012 ms ». */
        fun failure(stage: String, e: Exception, ms: Long): String =
            "$stage : ${(e.message ?: e.javaClass.simpleName).take(80)} après $ms ms"
        const val EVERY_MS = 60_000L
        const val MIN_GAP_MS = 3_000L
        const val MAX_RETRIES = 5
        const val CONNECT_MS = 4_000
        const val READ_MS = 8_000
        private const val K_MEMBERS = "family_members"
        private const val K_COUNTERS = "family_counters"
        private const val K_BONUS = "family_bonus"
    }
}

/**
 * Trace des connexions venues d'un autre appareil du réseau (pas du téléphone relié par câble ni d'adb) qui tournent mal
 * côté serveur : refusée (trop de connexions), fermée pendant la poignée de main ou avant toute réponse, ou réponse
 * lente. Une ligne au plus toutes les [gapMs] par adresse et par sorte, pour voir où un échange de la famille se perd
 * sans noyer le journal (12 connexions muettes = une ligne).
 */
class ConnTrace(private val log: (String) -> Unit, private val gapMs: Long = 10_000) {
    private val last = HashMap<String, Long>()

    fun note(ip: String?, what: String, now: Long = System.currentTimeMillis()) {
        if (ip == null || isLoopback(ip)) return
        val key = ip + "|" + what.substringBefore(" :")
        synchronized(this) {
            if (now - (last[key] ?: Long.MIN_VALUE / 2) < gapMs) return
            last[key] = now
            if (last.size > 64) last.entries.removeAll { now - it.value >= gapMs }
        }
        log("Connexion de $ip $what")
    }

    companion object {
        fun isLoopback(ip: String) = ip.startsWith("127.") || ip == "::1" || ip == "0:0:0:0:0:0:0:1" || ip.startsWith("::ffff:127.")
    }
}
