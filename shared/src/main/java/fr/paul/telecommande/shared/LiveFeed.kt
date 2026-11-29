package fr.paul.telecommande.shared

import org.json.JSONObject

/**
 * Le temps d'écran en direct : la TV et l'appareil de chaque enfant poussent au téléphone du parent un événement
 * « minutes » sur le lien déjà ouvert (abonnement), chaque minute d'utilisation et tout de suite à chaque changement
 * (début ou fin de séance, autre enfant, bonus, règles). Rien ne passe par Internet.
 *
 * Contenu : l'enfant et l'appli en cours sur cet écran, et le temps du jour de chaque enfant tel que cet écran le
 * connaît (« usage » : ms sur cet écran, « family » : ms sur les autres écrans de la famille, « left » : temps restant,
 * tous écrans confondus, -1 sans limite).
 */
class LiveFeed(private val everyMs: Long = EVERY_MS) {
    private var lastKey: String? = null
    private var lastAt = 0L
    @Volatile private var forced = false

    /** À envoyer au prochain passage (bonus accordé, règles changées, téléphone qui vient de s'abonner…). */
    fun soon() { forced = true }

    /** Faut-il envoyer maintenant ? [key] : enfant et appli comptée ; [counting] : du temps d'écran s'écoule. */
    @Synchronized
    fun due(now: Long, key: String, counting: Boolean): Boolean {
        val d = forced || key != lastKey || (counting && now - lastAt >= everyMs) || now < lastAt
        if (d) { forced = false; lastKey = key; lastAt = now }
        return d
    }

    companion object {
        const val EVERY_MS = 60_000L

        fun event(now: Long, profile: Profile?, pkg: String?, label: String?, counting: Boolean, usage: JSONObject): JSONObject =
            JSONObject().put("event", "minutes").put("v", 1).put("at", now).put("day", FamilySync.dayKey(now))
                .put("profile", profile?.id ?: "").put("name", profile?.name ?: "").put("emoji", profile?.emoji ?: "")
                .put("pkg", pkg ?: "").put("label", label ?: "").put("watching", counting)
                .put("usage", usage)
    }
}
