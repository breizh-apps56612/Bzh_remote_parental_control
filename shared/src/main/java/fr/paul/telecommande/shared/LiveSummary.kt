package fr.paul.telecommande.shared

import org.json.JSONObject

/**
 * Côté téléphone du parent : les derniers événements « minutes » de chaque écran ([LiveFeed]) réunis en une ligne par
 * enfant (carte « En direct », notification permanente) et les alertes à donner (plus que 10 min, limite atteinte,
 * bonus accordé, écran utilisé pendant le couvre-feu).
 */
object LiveSummary {
    /** Un écran qui se tait depuis plus longtemps n'est plus « en train de regarder ». */
    const val FRESH_MS = 150_000L
    const val SOON_MS = 10 * 60_000L

    /** Dernier événement reçu d'un écran. */
    data class Report(val device: String, val ev: JSONObject, val receivedAt: Long)

    data class Child(
        val id: String,
        val name: String,
        val emoji: String,
        /** Temps du jour tous écrans confondus (ms). */
        val usedMs: Long,
        /** Temps restant (ms), null sans limite. */
        val leftMs: Long?,
        /** Écran et appli en ce moment, ou null. */
        val device: String?,
        val app: String?,
        /** Heure du dernier événement qui a donné ce temps. */
        val seenAt: Long,
        /** Bonus du jour connu (ms), pour repérer un bonus accordé. */
        val bonusMs: Long
    ) {
        /** Temps autorisé aujourd'hui (utilisé + restant), null sans limite. */
        val allowedMs: Long? get() = leftMs?.let { usedMs + it }
    }

    /**
     * Une ligne par enfant connu ([kids] : id → nom, emoji, d'après les règles du téléphone ; un enfant vu seulement sur
     * un écran est repris avec le nom que l'écran donne). Pour chaque enfant, l'écran qui en sait le plus (temps le plus
     * grand : il a déjà fusionné celui des autres) donne le temps ; l'écran où il regarde en ce moment est nommé.
     */
    fun children(reports: List<Report>, kids: Map<String, Pair<String, String>>, now: Long): List<Child> {
        val today = FamilySync.dayKey(now)
        val fresh = reports.filter { it.ev.optInt("day") == today }
        val ids = LinkedHashSet<String>(kids.keys)
        fresh.forEach { r -> r.ev.optJSONObject("usage")?.keys()?.forEach { if (it != "*" && it.isNotBlank()) ids += it } }
        return ids.mapNotNull { id ->
            var best: Report? = null; var bestUsed = -1L
            fresh.forEach { r ->
                val u = r.ev.optJSONObject("usage")?.optJSONObject(id) ?: return@forEach
                val used = u.optLong("ms") + u.optLong("family")
                if (used > bestUsed || (used == bestUsed && r.receivedAt > (best?.receivedAt ?: 0L))) { best = r; bestUsed = used }
            }
            val b = best
            val watching = fresh.filter { it.ev.optString("profile") == id && it.ev.optBoolean("watching") && now - it.receivedAt in 0..FRESH_MS }
                .maxByOrNull { it.receivedAt }
            val named = kids[id] ?: fresh.firstOrNull { it.ev.optString("profile") == id }?.let { it.ev.optString("name") to it.ev.optString("emoji") }
            if (named == null || named.first.isBlank()) return@mapNotNull null
            if (b == null) return@mapNotNull Child(id, named.first, named.second.ifBlank { "🙂" }, 0, null, null, null, 0, 0)
            val u = b.ev.optJSONObject("usage")!!.optJSONObject(id)!!
            val left = u.optLong("left", -1L)
            Child(id, named.first, named.second.ifBlank { "🙂" }, bestUsed.coerceAtLeast(0), if (left < 0) null else left,
                watching?.device, watching?.ev?.optString("label")?.ifBlank { null }, b.receivedAt, u.optLong("familyBonus"))
        }
    }

    /** Ligne de la notification permanente : « Léo 42 min sur 1 h · Zoé 18 min ». */
    fun line(kids: List<Child>): String = kids.joinToString(" · ") { c ->
        c.name + " " + fmt(c.usedMs) + (c.allowedMs?.let { " sur " + fmt(it) } ?: "")
    }

    fun fmt(ms: Long): String {
        val m = ((ms.coerceAtLeast(0) + 30_000) / 60_000).toInt()
        return if (m < 60) "$m min" else if (m % 60 == 0) "${m / 60} h" else "${m / 60} h %02d".format(m % 60)
    }

    enum class Alert { SOON, LIMIT, BONUS, CURFEW }

    /**
     * Alertes à donner en passant de [before] à [after] pour un enfant (même jour). Chacune une seule fois par jour et
     * par enfant : [already] contient les alertes déjà données aujourd'hui (« SOON », « LIMIT » ; « BONUS » et
     * « CURFEW » se répètent, au plus toutes les 30 min, géré par l'appelant).
     */
    fun alerts(before: Child?, after: Child, already: Set<Alert>, inCurfew: Boolean): List<Alert> {
        val out = mutableListOf<Alert>()
        val left = after.leftMs
        if (left != null) {
            if (left <= 0 && Alert.LIMIT !in already && after.usedMs > 0) out += Alert.LIMIT
            else if (left in 1..SOON_MS && Alert.SOON !in already && after.device != null) out += Alert.SOON
        }
        if (before != null && after.bonusMs > before.bonusMs + 60_000) out += Alert.BONUS
        if (inCurfew && after.device != null) out += Alert.CURFEW
        return out
    }
}
