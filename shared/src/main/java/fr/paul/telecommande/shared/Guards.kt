package fr.paul.telecommande.shared

/**
 * Anti-devinette du code parent sur la TV.
 * 5 essais libres, puis attente croissante : 1 min, 2, 4, 8… jusqu'à 1 h par essai faux.
 * L'état (nombre d'échecs, fin du blocage) est gardé sur le disque par l'appelant :
 * un redémarrage de la box ne remet pas le compteur à zéro.
 */
class PinThrottle(
    private val load: () -> Pair<Int, Long>,          // (échecs, bloqué jusqu'à)
    private val save: (Int, Long) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis
) {
    /** Temps d'attente restant avant de pouvoir réessayer (0 = libre). */
    fun lockedForMs(): Long {
        val (_, until) = load()
        val left = until - clock()
        // Horloge reculée (ou valeur absurde) : jamais plus que le palier maximum
        return if (left <= 0) 0 else minOf(left, MAX_LOCK_MS)
    }

    /** Vérifie [ok] seulement si aucun blocage n'est en cours, et met à jour le compteur. */
    fun attempt(ok: () -> Boolean): Result {
        val locked = lockedForMs()
        if (locked > 0) return Result.Locked(locked)
        if (ok()) { save(0, 0); return Result.Ok }
        val fails = load().first + 1
        val lock = lockFor(fails)
        save(fails, if (lock > 0) clock() + lock else 0)
        return if (lock > 0) Result.Locked(lock, fails) else Result.Wrong(FREE_TRIES - fails, fails)
    }

    /** Le parent s'est authentifié autrement (empreinte, validation depuis son téléphone) : la pause ne vise que l'enfant. */
    fun clear() = save(0, 0)

    sealed class Result {
        object Ok : Result()
        data class Wrong(val triesLeft: Int, val fails: Int) : Result()
        data class Locked(val ms: Long, val fails: Int = 0) : Result()
    }

    companion object {
        const val FREE_TRIES = 5
        const val MAX_LOCK_MS = 60 * 60_000L

        fun lockFor(fails: Int): Long {
            if (fails < FREE_TRIES) return 0
            val step = (fails - FREE_TRIES).coerceAtMost(6)   // 1, 2, 4, 8, 16, 32, 60 min
            return minOf(60_000L shl step, MAX_LOCK_MS)
        }

        fun message(r: Result): String = when (r) {
            Result.Ok -> ""
            is Result.Wrong -> if (r.triesLeft <= 2) "Code incorrect. Encore ${r.triesLeft} essai${if (r.triesLeft > 1) "s" else ""} avant une pause." else "Code incorrect, réessayez."
            is Result.Locked -> "Trop d'essais. Réessayez dans ${RulesEngine.fmt(r.ms)}, ou validez sur le téléphone du parent."
        }
    }
}

object GraceKey {
    /**
     * Clé de la « fin d'épisode », accordée une seule fois par clé et par jour.
     * - Limite d'une appli : une fois par appli (changer d'appli est permis, la limite ne concerne qu'elle).
     * - Temps total du jour : une seule fois pour toutes les applis, sinon passer de Netflix à YouTube
     *   puis à Disney+ redonnerait 10 minutes à chaque fois.
     */
    fun of(day: Long, profileId: String, pkg: String, kind: String): String =
        if (kind == Verdict.KIND_TOTAL) "$day|$profileId|*total" else "$day|$profileId|$pkg"
}

object ProtectedApps {
    val SETTINGS = setOf("com.android.tv.settings", "com.android.settings", "com.google.android.tv.settings")
    /** Installation / désinstallation d'applis (supprimer l'appli Box, installer une appli par Downloader…). */
    val INSTALLERS = setOf("com.android.packageinstaller", "com.google.android.packageinstaller")

    /** Paramètres du système, y compris ceux d'un fabricant (…settings, …tvsettings). */
    fun isSettings(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p in SETTINGS || p.endsWith(".settings") || p.endsWith(".tvsettings") || p.contains(".tv.settings")
    }

    fun isInstaller(pkg: String): Boolean = pkg.lowercase() in INSTALLERS || pkg.lowercase().endsWith(".packageinstaller")
}

object ProfileSwitch {
    /**
     * Faut-il le code parent pour regarder avec [target] ?
     * - profil parent (sans limite) : toujours, s'il y a un code ;
     * - même profil que la dernière fois, ou tout premier choix : non ;
     * - après le profil parent : non (on passe à des règles plus strictes) ;
     * - sinon (changer d'un enfant à un autre) : oui. Sans ça, un enfant qui a fini son temps
     *   éteint la TV, la rallume et choisit le profil de son frère ou de sa sœur.
     */
    fun needsPin(last: Profile?, target: Profile, hasPin: Boolean): Boolean {
        if (!hasPin) return false
        if (target.unlimited) return true
        if (last == null || last.id == target.id || last.unlimited) return false
        return true
    }
}

/**
 * « Finir l'épisode » à l'heure exacte : temps restant de ce qui est lu, quelle que soit l'appli (Netflix, YouTube, Prime Video,
 * Disney+, myCANAL, Oqee…). Trois sources, de la plus sûre à la moins sûre :
 * 1. la session multimédia publiée par l'appli (durée + position) ;
 * 2. les durées affichées par le lecteur à côté de sa barre de progression (« 42:10 », « -12:03 », « 3:05 / 45:10 ») ;
 * 3. le guide des programmes d'Android TV (heure de fin du programme en direct).
 */
object EpisodeEnd {
    /** Marge après la fin annoncée : générique et écran « épisode suivant ». */
    const val MARGIN_MS = 15_000L
    /** Au-delà, ce n'est pas un épisode (direct sans fin, valeur absurde). */
    const val MAX_MS = 6 * 3_600_000L

    /** Temps restant d'après la session multimédia (durée, position et instant de cette position). null si inconnu. */
    fun remainingMs(durationMs: Long, positionMs: Long, positionAtMs: Long, nowMs: Long, speed: Float, playing: Boolean): Long? {
        if (durationMs <= 0 || durationMs > MAX_MS || positionMs < 0 || positionMs > durationMs + 5_000) return null
        val elapsed = if (playing && positionAtMs > 0) ((nowMs - positionAtMs).coerceAtLeast(0) * (if (speed > 0f) speed else 1f)).toLong() else 0L
        return (durationMs - positionMs - elapsed).coerceAtLeast(0)
    }

    /** Heures de la journée (« 20:50 - 22:30 », « fin à 22:15 ») : pas des durées. */
    private val HOUR_OF_DAY = Regex("((?<!\\p{L})(à|a|at|fin|ends?|jusqu'?à?|de|from|until)\\s*\\d{1,2}:\\d{2})|(\\d{1,2}:\\d{2}\\s*[-–]\\s*\\d{1,2}:\\d{2})", RegexOption.IGNORE_CASE)

    private val CLOCK = Regex("(?<![\\d:])(-|−)?\\s?(?:(\\d{1,2}):)?(\\d{1,2}):(\\d{2})(?![\\d:])")

    /** Durées lues dans un texte : (valeur en ms, true si précédée d'un « - », c'est-à-dire un temps restant). */
    fun clocks(text: String): List<Pair<Long, Boolean>> = CLOCK.findAll(text).mapNotNull { m ->
        val h = m.groupValues[2].toLongOrNull() ?: 0L
        val mn = m.groupValues[3].toLong(); val s = m.groupValues[4].toLong()
        if (s > 59 || (m.groupValues[2].isNotEmpty() && mn > 59)) null
        else ((h * 3600 + mn * 60 + s) * 1000) to m.groupValues[1].isNotEmpty()
    }.toList()

    /**
     * Temps restant d'après les textes du lecteur, autour de sa barre de progression.
     * « -12:03 » = restant ; « 3:05 » et « 45:10 » = écoulé et durée ; une seule durée sans signe = restant (Netflix).
     */
    fun fromPlayerTexts(texts: List<String>): Long? {
        val all = texts.filterNot { HOUR_OF_DAY.containsMatchIn(it) }.flatMap { clocks(it) }
        all.firstOrNull { it.second }?.let { return it.first.takeIf { v -> v <= MAX_MS } }
        val values = all.map { it.first }.distinct()
        return when {
            values.isEmpty() -> null
            values.size == 1 -> values[0]
            else -> values.max() - values.min()
        }?.takeIf { it in 0..MAX_MS }
    }

    /** Heure de coupure : la fin de l'épisode (+ marge) si elle est connue, jamais après l'attente maximale du parent. */
    fun deadline(nowMs: Long, capUntil: Long, remainingMs: Long?): Long =
        remainingMs?.let { minOf(capUntil, nowMs + it + MARGIN_MS) } ?: capUntil

    /** Vrai si l'épisode se termine avant l'attente maximale (sinon la TV coupera avant la fin). */
    fun fits(nowMs: Long, capUntil: Long, remainingMs: Long?): Boolean =
        remainingMs != null && nowMs + remainingMs <= capUntil
}
