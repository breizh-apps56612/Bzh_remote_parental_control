package fr.paul.telecommande.shared

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/*
 * L'historique sur le téléphone parent (fiche du 29/11/2026, option A) : le téléphone du parent garde tout
 * (13 mois) ; la TV et les appareils des enfants ne gardent que le récent, le temps que le téléphone le récupère.
 *  - le téléphone demande « tout depuis la dernière séance reçue » (commande « history », curseur = numéro de séance),
 *    puis confirme la réception (« history_ack ») ;
 *  - l'écran efface une séance 24 h après sa réception par TOUS les téléphones reliés, et au plus tard après 7 jours
 *    sans téléphone ; le temps du jour n'est jamais effacé (il fait la limite).
 */

/** Une séance : appli, début, fin (ms), enfant (id du profil, vide = TV sans profil). [id] : numéro sur l'écran. */
data class HistSession(val id: Long, val pkg: String, val label: String, val start: Long, val end: Long, val profile: String) {
    fun toJson(): JSONArray = JSONArray().put(id).put(pkg).put(label).put(start).put(end).put(profile)

    companion object {
        fun fromJson(a: JSONArray?): HistSession? {
            a ?: return null
            val id = a.optLong(0, -1); val start = a.optLong(3); val end = a.optLong(4)
            val pkg = a.optString(1).take(200)
            if (id < 0 || pkg.isBlank() || end < start || end - start > 24 * 3_600_000L) return null
            return HistSession(id, pkg, a.optString(2).take(120), start, end, a.optString(5).take(64))
        }
    }
}

/**
 * Côté écran : accusés de réception de chaque téléphone (empreinte → derniers accusés [numéro, heure]), et la règle
 * d'effacement. Persisté en JSON par l'appelant.
 */
class HistoryLedger(json: String? = null) {
    private val acks = HashMap<String, MutableList<LongArray>>()
    /** Fin de la dernière séance effacée sans avoir été reçue (7 jours sans téléphone) : le trou est signalé au parent. */
    var lost = 0L
        private set

    init {
        runCatching {
            val o = JSONObject(json ?: "{}")
            lost = o.optLong("lost")
            o.optJSONObject("acks")?.let { a ->
                a.keys().forEach { fp ->
                    val l = a.optJSONArray(fp) ?: return@forEach
                    acks[fp] = (0 until minOf(l.length(), MAX_ACKS)).mapNotNull { i -> l.optJSONArray(i)?.let { longArrayOf(it.optLong(0), it.optLong(1)) } }.toMutableList()
                }
            }
        }
    }

    @Synchronized
    fun ack(phone: String, upto: Long, now: Long) {
        if (phone.isBlank() || upto <= 0) return
        val l = acks.getOrPut(phone) { mutableListOf() }
        if (l.isNotEmpty() && l.last()[0] >= upto) return
        l += longArrayOf(upto, now)
        // Gardés : le dernier accusé de plus de 24 h (il suffit à la règle) et ceux d'après
        val old = l.indexOfLast { now - it[1] >= KEEP_AFTER_ACK_MS }
        if (old > 0) repeat(old) { l.removeAt(0) }
        while (l.size > MAX_ACKS) l.removeAt(0)
    }

    /** Dernière séance reçue par ce téléphone (pour lui répondre « déjà reçu jusqu'à… »). */
    @Synchronized fun acked(phone: String): Long = acks[phone]?.lastOrNull()?.get(0) ?: 0L

    /**
     * Numéro jusqu'auquel les séances peuvent être effacées : reçues par tous les [phones] reliés depuis au moins 24 h.
     * Un téléphone relié qui n'a encore rien confirmé bloque l'effacement (jusqu'aux 7 jours).
     */
    @Synchronized
    fun safeId(phones: Set<String>, now: Long): Long {
        if (phones.isEmpty()) return 0L
        return phones.minOf { fp -> acks[fp]?.lastOrNull { now - it[1] >= KEEP_AFTER_ACK_MS }?.get(0) ?: 0L }
    }

    /** Téléphones retirés : leurs accusés ne comptent plus. */
    @Synchronized fun keepOnly(phones: Set<String>) { acks.keys.retainAll(phones) }

    @Synchronized fun noteLost(end: Long) { if (end > lost) lost = end }

    @Synchronized
    fun toJson(): String = JSONObject().put("lost", lost).put("acks", JSONObject().apply {
        acks.forEach { (fp, l) -> put(fp, JSONArray().apply { l.forEach { put(JSONArray().put(it[0]).put(it[1])) } }) }
    }).toString()

    companion object {
        const val KEEP_AFTER_ACK_MS = 24 * 3_600_000L
        const val MAX_WITHOUT_PHONE_MS = 7 * 24 * 3_600_000L
        const val PAGE = 500
        private const val MAX_ACKS = 64
    }
}

/** Calculs de l'historique, communs à l'écran et au téléphone. */
object HistoryReport {
    /** Téléphone du parent : historique gardé 13 mois (décision du 29/11/2026). */
    const val KEEP_MONTHS = 13

    fun startOfDay(t: Long): Long = Calendar.getInstance().apply {
        timeInMillis = t; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun addDays(day: Long, n: Int): Long = Calendar.getInstance().apply { timeInMillis = day; add(Calendar.DAY_OF_YEAR, n) }.timeInMillis

    fun keepFrom(now: Long): Long = Calendar.getInstance().apply { timeInMillis = startOfDay(now); add(Calendar.MONTH, -KEEP_MONTHS) }.timeInMillis

    /**
     * Côté écran, avant d'effacer : les séances finies avant aujourd'hui et reçues par tous les téléphones depuis 24 h
     * ([safeId]), ou vieilles de plus de 7 jours. Renvoie (effaçables, dont perdues).
     */
    fun purgeable(sessions: List<HistSession>, safeId: Long, now: Long): Pair<List<HistSession>, List<HistSession>> {
        val today = startOfDay(now)
        val hard = now - HistoryLedger.MAX_WITHOUT_PHONE_MS
        val gone = sessions.filter { it.end < today && (it.id <= safeId || it.end < hard) }
        return gone to gone.filter { it.id > safeId }
    }

    /**
     * Même réponse que la commande « usage » d'un écran (byApp, labels, hourly, daily, since, sessions, profile),
     * calculée sur le téléphone à partir de son historique : l'onglet Activité n'attend plus les écrans.
     */
    fun usage(all: List<HistSession>, from: Long, to: Long, profile: String?, exempt: Set<String> = emptySet(), since: Long? = null): JSONObject {
        val sessions = all.filter { it.pkg !in exempt && (profile == null || it.profile == profile) && it.end > from && it.start < to }.sortedBy { it.start }
        val byApp = HashMap<String, Long>()
        val labels = HashMap<String, String>()
        sessions.forEach { s ->
            val d = minOf(s.end, to) - maxOf(s.start, from)
            if (d > 0) byApp[s.pkg] = (byApp[s.pkg] ?: 0L) + d
            if (s.label.isNotBlank()) labels[s.pkg] = s.label
        }
        val hourly = LongArray(24)
        val dayStart = startOfDay(from)
        // Chaque jour touché par la période, aujourd'hui compris (l'écran, lui, oubliait le jour en cours sur 7 jours)
        var days = 0
        while (days < 400 && addDays(dayStart, days) < to) days++
        for (d in 0 until days) {
            val base = addDays(dayStart, d)
            for (h in 0 until 24) {
                val hs = base + h * 3_600_000L; val he = hs + 3_600_000L
                sessions.forEach { s -> val x = minOf(s.end, he, to) - maxOf(s.start, hs, from); if (x > 0) hourly[h] += x }
            }
        }
        val daily = JSONArray()
        var d = dayStart
        while (d < to) {
            val e = addDays(d, 1)
            daily.put(sessions.sumOf { s -> (minOf(s.end, e, to) - maxOf(s.start, d, from)).coerceAtLeast(0) })
            d = e
        }
        return JSONObject().put("ok", true)
            .put("byApp", JSONObject(byApp as Map<*, *>))
            .put("labels", JSONObject(byApp.keys.associateWith { labels[it] ?: it } as Map<*, *>))
            .put("hourly", JSONArray(hourly.toList()))
            .put("daily", daily)
            .put("since", since ?: all.minOfOrNull { it.start } ?: JSONObject.NULL)
            .put("sessions", JSONArray().apply {
                sessions.takeLast(4_000).forEach { s ->
                    val a = maxOf(s.start, from); val b = minOf(s.end, to)
                    if (b > a) put(JSONArray().put(s.pkg).put(a).put(b))
                }
            })
            .put("profile", profile ?: "")
            .put("local", true)
    }
}
