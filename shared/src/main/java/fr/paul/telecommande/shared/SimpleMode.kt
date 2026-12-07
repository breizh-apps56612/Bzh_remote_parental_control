package fr.paul.telecommande.shared

/**
 * Mode simple du téléphone du parent : une phrase qui dit ce qui se passe à la maison, et trois grands boutons
 * qui changent avec l'activité (demande de temps, temps écoulé, enfant devant un écran, TV en veille…).
 * La télécommande n'est pas un des trois boutons : une languette en haut à gauche (« pilule » de la TV) l'ouvre
 * à tout moment ; [View.remote] dit pour quelle TV, et si elle est allumée.
 * Le mode avancé, c'est l'appli habituelle (onglets Maison, Enfants, Activité, Réglages).
 *
 * Ici, seulement la décision (sans Android) : le téléphone décrit la situation, [screen] dit quoi afficher.
 * Toujours trois boutons, jamais deux fois le même geste ; le premier (le grand) est le geste conseillé.
 */
object SimpleMode {

    /** Ce que fait un bouton (le téléphone sait comment le faire). */
    enum class Kind { ADD_TV, ADD_CHILD, HELP, ACCEPT, REFUSE, BONUS, MESSAGE, APPS, KIDS, ACTIVITY, RETRY, PROTECT_TV }

    /** État d'un écran vu par le téléphone : pas encore de réponse, ne répond pas, en veille, allumé. */
    enum class State { UNKNOWN, OFF, STANDBY, ON }

    /**
     * Un écran de la maison. [tv] : une TV ou une box (sinon le téléphone ou la tablette d'un enfant) ;
     * [protected] : son appli de protection est reliée ; [canProtect] : on peut y installer l'appli TV (Android TV) ;
     * [showing] : ce qui passe (titre ou appli), [watcher] : le profil choisi sur l'écran (« Qui regarde ? »).
     */
    data class Screen(
        val id: String, val name: String, val tv: Boolean, val protected: Boolean, val canProtect: Boolean = false,
        val state: State = State.UNKNOWN, val showing: String? = null, val watcher: String? = null
    )

    /** Un enfant, son temps du jour (tous écrans confondus) et l'écran où il est en ce moment ([screenId], ou null). */
    data class Kid(val id: String, val name: String, val leftMs: Long?, val screenId: String? = null, val app: String? = null,
                   val usedMs: Long = 0)

    /** Une demande de temps en attente sur un écran. [what] : l'appli (ou rien). */
    data class Request(val id: String, val screenId: String, val minutes: Int, val what: String? = null)

    data class Situation(
        val screens: List<Screen>,
        /** La TV principale (celle de la télécommande), parmi [screens]. */
        val mainTv: String? = null,
        val kids: List<Kid> = emptyList(),
        val requests: List<Request> = emptyList()
    )

    /**
     * Un bouton : [title] court, [subtitle] qui précise. [screenId] : l'écran concerné ; [request], [minutes] : pour
     * accepter ou refuser une demande, ou donner du temps ; [kid] : l'enfant concerné.
     */
    data class Button(
        val kind: Kind, val emoji: String, val title: String, val subtitle: String,
        val screenId: String? = null, val kid: String? = null, val request: String? = null, val minutes: Int = 0
    )

    /** La languette de la télécommande : la TV qu'elle pilote, et si elle est allumée (point vert). */
    data class Remote(val screenId: String, val name: String, val on: Boolean)

    /**
     * Ce qu'affiche l'écran simple : une phrase ([title], [subtitle]), l'enfant concerné ([kid], pour l'avatar et la
     * jauge : [progress] de 0 à 1, null sans limite), un ton, trois boutons, et la languette ([remote], null sans TV).
     */
    data class View(
        val title: String, val subtitle: String, val tone: Tone, val buttons: List<Button>,
        val remote: Remote? = null, val kid: Kid? = null, val progress: Float? = null
    )

    /** Ton de la phrase : calme, à regarder (bientôt la fin, demande), à traiter (temps écoulé, ne répond pas). */
    enum class Tone { CALM, ATTENTION, ALERT }

    /** Temps donné d'un geste par le bouton « + 15 min ». */
    const val BONUS_MIN = 15
    const val SOON_MS = 10 * 60_000L

    fun screen(s: Situation): View {
        val v = decide(s)
        return v.copy(remote = remoteFor(s, v))
    }

    private fun decide(s: Situation): View {
        val byId = s.screens.associateBy { it.id }

        // 1. Rien encore : ajouter la TV, l'appareil d'un enfant, comprendre
        if (s.screens.isEmpty()) return View("Bienvenue", "On commence par votre TV : l'appli la trouve toute seule sur le Wi-Fi.", Tone.CALM, listOf(
            Button(Kind.ADD_TV, "📺", "Ajouter ma TV", "Trouvée toute seule sur le Wi-Fi"),
            Button(Kind.ADD_CHILD, "📱", "Appareil d'un enfant", "Téléphone ou tablette"),
            Button(Kind.HELP, "❓", "Comment ça marche", "En mots simples")))

        // 2. Une demande de temps attend une réponse
        s.requests.firstOrNull { byId.containsKey(it.screenId) }?.let { r ->
            val sc = byId.getValue(r.screenId)
            val kid = s.kids.firstOrNull { it.screenId == sc.id }
            val who = kid?.name ?: sc.watcher
            return View(
                (who ?: "Un enfant") + " demande ${r.minutes} min",
                listOfNotNull(r.what?.takeIf { it.isNotBlank() }, sc.name).joinToString(" · "), Tone.ATTENTION, listOf(
                Button(Kind.ACCEPT, "✅", "Accorder ${r.minutes} min", "Avec le code parent", sc.id, request = r.id, minutes = r.minutes),
                Button(Kind.REFUSE, "🚫", "Refuser", "L'écran affiche la réponse", sc.id, request = r.id, minutes = r.minutes),
                message(sc)), kid = kid, progress = kid?.let { progress(it) })
        }

        // 3. Un enfant devant un écran : le plus pressé d'abord (temps écoulé, bientôt la fin, puis les autres)
        val watching = s.kids.filter { it.screenId != null && byId.containsKey(it.screenId) }
            .sortedBy { k -> k.leftMs?.let { if (it <= 0) 0 else if (it <= SOON_MS) 1 else 2 } ?: 3 }
        watching.firstOrNull()?.let { k ->
            val sc = byId.getValue(k.screenId!!)
            val left = k.leftMs
            val where = listOfNotNull(k.app?.takeIf { it.isNotBlank() }, sc.name).joinToString(" · ")
            val bonus = Button(Kind.BONUS, "⭐", "+$BONUS_MIN min", "Pour ${k.name}", sc.id, k.id, minutes = BONUS_MIN)
            val p = progress(k)
            return when {
                left != null && left <= 0 -> View("Temps écoulé pour ${k.name}", where, Tone.ALERT, listOf(message(sc), bonus, kids(sc)), kid = k, progress = p)
                left != null && left <= SOON_MS -> View("Plus que ${fmt(left)} pour ${k.name}", where, Tone.ATTENTION, listOf(message(sc), bonus, kids(sc)), kid = k, progress = p)
                else -> View(k.app?.takeIf { it.isNotBlank() }?.let { "${k.name} regarde $it" } ?: "${k.name} est sur ${sc.name}",
                    (left?.let { "encore ${fmt(it)}" } ?: "sans limite aujourd'hui") + " · " + sc.name, Tone.CALM,
                    listOf(message(sc), bonus, if (sc.tv) apps(sc) else kids(sc)), kid = k, progress = p)
            }
        }

        // 4. Personne de connu devant un écran : on parle de la TV principale (sinon du premier appareil d'un enfant)
        val tv = mainTv(s)
        if (tv == null) {
            val d = s.screens.first()
            return View(
                when (d.state) { State.ON -> d.watcher?.let { "$it utilise ${d.name}" } ?: "${d.name} est allumé"
                    State.OFF -> "${d.name} ne répond pas"; State.UNKNOWN -> "Connexion…"; State.STANDBY -> "Tout est calme" },
                when (d.state) { State.OFF -> "Vérifiez qu'il est allumé et sur le même Wi-Fi."; State.UNKNOWN -> d.name
                    State.STANDBY -> "${d.name} : écran éteint"; State.ON -> d.showing ?: d.name },
                if (d.state == State.OFF) Tone.ALERT else Tone.CALM,
                when (d.state) {
                    State.OFF -> listOf(retry(), kids(d), help())
                    State.ON -> listOf(message(d), kids(d), activity(d))
                    else -> listOf(kids(d), activity(d), Button(Kind.ADD_TV, "📺", "Ajouter ma TV", "La télécommande, et ses règles"))
                })
        }
        if (!tv.protected) return View(tv.name, if (tv.canProtect) "Prête à piloter. Les règles des enfants demandent l'appli TV." else "Prête à piloter",
            Tone.CALM, listOf(
            if (tv.canProtect) Button(Kind.PROTECT_TV, "🛡️", "Protéger cette TV", "Installer l'appli TV, guidé pas à pas", tv.id)
            else Button(Kind.ADD_CHILD, "📱", "Appareil d'un enfant", "Téléphone ou tablette"),
            if (tv.canProtect) Button(Kind.ADD_CHILD, "📱", "Appareil d'un enfant", "Téléphone ou tablette") else Button(Kind.ADD_TV, "📺", "Autre TV", "Trouvée sur le Wi-Fi"),
            help()))
        return when (tv.state) {
            State.ON -> View(tv.showing?.takeIf { it.isNotBlank() } ?: "${tv.name} est allumée",
                listOfNotNull(tv.watcher?.let { "regardé par $it" }, tv.name.takeIf { tv.showing != null }).joinToString(" · ").ifBlank { "Rien en lecture" },
                Tone.CALM, listOf(apps(tv), message(tv), kids(tv)))
            State.STANDBY -> View("Tout est calme", "${tv.name} en veille", Tone.CALM, listOf(kids(tv), activity(tv), message(tv)))
            State.OFF -> View("${tv.name} ne répond pas", "Vérifiez qu'elle est allumée et sur le même Wi-Fi.", Tone.ALERT, listOf(retry(), kids(tv), help()))
            State.UNKNOWN -> View("Connexion…", tv.name, Tone.CALM, listOf(kids(tv), activity(tv), help()))
        }
    }

    private fun mainTv(s: Situation) = s.mainTv?.let { id -> s.screens.firstOrNull { it.id == id } }?.takeIf { it.tv } ?: s.screens.firstOrNull { it.tv }

    /** La languette pilote la TV où l'enfant regarde, sinon la TV principale. */
    private fun remoteFor(s: Situation, v: View): Remote? {
        val near = v.buttons.firstNotNullOfOrNull { b -> b.screenId?.let { id -> s.screens.firstOrNull { it.id == id && it.tv } } }
        val tv = near ?: mainTv(s) ?: return null
        return Remote(tv.id, tv.name, tv.state == State.ON)
    }

    private fun progress(k: Kid): Float? {
        val left = k.leftMs ?: return null
        val all = k.usedMs + left.coerceAtLeast(0)
        return if (all <= 0) 1f else (k.usedMs.toFloat() / all).coerceIn(0f, 1f)
    }

    private fun message(sc: Screen) = Button(Kind.MESSAGE, "💬", "Message", if (sc.tv) "S'affiche en grand sur la TV" else "Sur son écran", sc.id)
    private fun apps(tv: Screen) = Button(Kind.APPS, "🎬", "Applis", "Ouvrir sur la TV", tv.id)
    private fun help() = Button(Kind.HELP, "❓", "Comment ça marche", "En mots simples")
    private fun retry() = Button(Kind.RETRY, "🔄", "Réessayer", "Chercher à nouveau sur le Wi-Fi")
    private fun kids(sc: Screen) = Button(Kind.KIDS, "📜", "Contrat", "Temps, couvre-feu, bonus", sc.id)
    private fun activity(sc: Screen) = Button(Kind.ACTIVITY, "📊", "Leur journée", "Ce que chacun a regardé", sc.id)

    /** « 8 min », « 1 h », « 1 h 05 ». */
    fun fmt(ms: Long): String {
        val m = ((ms + 59_999) / 60_000).coerceAtLeast(0)
        return when { m < 60 -> "$m min"; m % 60 == 0L -> "${m / 60} h"; else -> "${m / 60} h %02d".format(m % 60) }
    }
}
