package fr.paul.telecommande.ui

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import fr.paul.telecommande.R
import fr.paul.telecommande.core.AppCatalog
import fr.paul.telecommande.core.BoxClient
import fr.paul.telecommande.core.BoxLink
import fr.paul.telecommande.core.Device
import fr.paul.telecommande.core.DeviceStore
import fr.paul.telecommande.core.ParentalStore
import fr.paul.telecommande.core.Usage
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Onglet « Enfants » (2.5.1) : tout ce qui concerne un enfant au même endroit, pour une TV équipée de l'appli Box.
 * En haut, on choisit l'enfant ; on voit son temps restant en très grand et les gestes du moment (+15 min, message).
 * Dessous : ses règles (son contrat, ou une limite simple), ses bonus, ce qu'il a regardé, puis « Plus ».
 * Les anciens écrans « Parental » et « Activité » sont regroupés ici.
 */
class BoxDashboardActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_ID = "device_id"
        /** Écran « Parental » (règles, demandes, applis) ou « Activité » (temps passé). */
        const val EXTRA_MODE = "mode"
        const val MODE_PARENTAL = "parental"
        const val MODE_ACTIVITY = "activity"
    }

    private var mode = MODE_PARENTAL

    private lateinit var device: Device
    /** Page entière (bandeau nuit + contenu) ; [root] : le contenu sous le bandeau, refait à chaque affichage. */
    private lateinit var page: LinearLayout
    private lateinit var root: LinearLayout
    private var status: JSONObject? = null
    private var week: JSONObject? = null
    private var error: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        device = intent.getStringExtra(EXTRA_ID)?.let { DeviceStore(this).get(it) } ?: run { finish(); return }
        Ui.systemBars(this)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_PARENTAL
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root = LinearLayout(this)
        setContentView(AuroraNav.wrap(this, ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(page) },
            if (mode == MODE_ACTIVITY) AuroraNav.Tab.ACTIVITY else AuroraNav.Tab.KIDS))
        Premium.darkStatusBar(this)
        render()
        lifecycleScope.launch { while (isActive) { load(); delay(30_000) } }
        // Règles changées depuis un autre téléphone de la maison : l'écran se met à jour tout seul
        lifecycleScope.launch { BoxLink.rulesUpdated.collect { if (it == device.id) render() } }
    }

    /** Retour du contrat ou des règles : on réaffiche avec les règles enregistrées. */
    override fun onResume() {
        super.onResume()
        if (::page.isInitialized) render()
    }

    private suspend fun load() {
        val c = BoxClient.of(this, device)
        val now = System.currentTimeMillis()
        val from = Usage.addDays(Usage.startOfDay(now), -6)
        runCatching {
            status = c.call("status")
            // Activité : les chiffres du profil choisi (le total de la TV n'a d'intérêt que sans profils)
            val sel = activityProfile(ParentalStore(this).boxRules(device.id))
            val q = { a: Long, b: Long -> JSONObject().put("from", a).put("to", b).apply { if (sel != null) put("profile", sel.id) } }
            week = c.call("usage", q(from, now))
            today = if (sel != null) c.call("usage", q(Usage.startOfDay(now), now)) else null
            error = null
            if (fr.paul.telecommande.core.AppIcons.stale(this, device.id)) fr.paul.telecommande.core.AppIcons.refresh(this, device)
            if (!device.isChildDevice) logProgramReport(c)
        }.onFailure { error = it.message }
        render()
    }

    /** Temps du jour du profil affiché dans « Activité » (rempli seulement quand un profil est choisi). */
    private var today: JSONObject? = null
    /** Profil affiché dans « Activité », ou null quand la TV n'a pas de profils (on montre alors toute la TV). */
    private fun activityProfile(rules: fr.paul.telecommande.shared.BoxRules): fr.paul.telecommande.shared.Profile? {
        val ps = rules.profiles
        if (ps.isEmpty()) return null
        selected?.let { id -> ps.firstOrNull { it.id == id }?.let { return it } }
        val watching = status?.optJSONObject("profile")?.optString("id")
        return ps.firstOrNull { it.id == watching && !it.unlimited } ?: ps.firstOrNull { !it.unlimited } ?: ps.first()
    }

    /** La TV a-t-elle bien filtré par profil ? (une ancienne appli TV renvoie le temps de toute la TV) */
    private fun filtered(p: fr.paul.telecommande.shared.Profile?, data: JSONObject?) = p != null && data?.optString("profile") == p.id

    /** Ce que la TV sait lire des programmes : noté dans le journal (toutes les 10 min au plus, et seulement si ça change). */
    private suspend fun logProgramReport(c: BoxClient) {
        val prefs = getSharedPreferences("prog_report", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("at_${device.id}", 0) < 10 * 60_000L) return
        prefs.edit().putLong("at_${device.id}", now).apply()
        val res = runCatching { c.call("prog_report") }.getOrNull() ?: return
        val lines = BoxActions.reportLines(res)
        val h = lines.joinToString("|").hashCode()
        if (h == prefs.getInt("hash_${device.id}", 0)) return
        prefs.edit().putInt("hash_${device.id}", h).apply()
        lines.forEach { fr.paul.telecommande.core.DiagLog.log("PROGRAMMES", "${device.name} : " + it.replace("\n", " · ")) }
    }

    /** Les mots de cet écran : « la TV » ou « l'appareil » (téléphone ou tablette d'un enfant). */
    private val ecran by lazy { device.words }

    private var showAllApps = false
    private var lastOk = 0L

    private fun section(text: String) = Ui.label(this, text).apply { setPadding(Ui.dp(this@BoxDashboardActivity, 6), 0, 0, 0) }

    private fun render() {
        val c = this
        page.removeAllViews()
        val rules = ParentalStore(c).boxRules(device.id)
        val st = status
        if (st != null && error == null) lastOk = System.currentTimeMillis()

        // ===== Onglet Activité : ce que chaque enfant a regardé, tout de suite à l'écran =====
        if (mode == MODE_ACTIVITY) { renderActivity(rules); return }

        // ===== Bandeau nuit : état de la TV, qui regarde, temps restant en très grand =====
        page.addView(familyHero(rules), LinearLayout.LayoutParams(-1, -2))
        root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; val p = Ui.dp(c, 16); setPadding(p, Ui.dp(c, 2), p, 0) }
        page.addView(root, LinearLayout.LayoutParams(-1, -2))
        if (error != null) root.addView(Ui.text(c, "Vérifiez que ${ecran.la} est allumé${ecran.e} et sur le même Wi-Fi. Nouvel essai toutes les 30 s.", 13f, muted = true), Ui.lp(c, 14))

        // ===== Demandes en attente (en premier : c'est ce qui attend une réponse) =====
        val pending = st?.optJSONArray("pending")
        if (pending != null && pending.length() > 0) {
            for (i in 0 until pending.length()) root.addView(requestCard(pending.getJSONObject(i)), Ui.lp(c, 14))
        }

        renderFamily(rules)
        root.addView(AuroraNav.spacer(c))
    }

    /**
     * Onglet « Activité » : bandeau (enfant choisi, temps regardé aujourd'hui en grand), puis directement
     * Aujourd'hui (applis), La semaine et Les horaires, sans passer par des tuiles.
     */
    private fun renderActivity(rules: fr.paul.telecommande.shared.BoxRules) {
        val c = this
        val p = activityProfile(rules)
        val h = Premium.hero(c)
        heroTop(h)
        h.addView(Premium.heroText(c, "Activité", 28f, bold = true), Ui.lp(c, 18))
        if (rules.profiles.isNotEmpty()) h.addView(profileChips(rules, p), Ui.lp(c, 14))
        h.addView(Premium.heroText(c, if (p != null) "${p.emoji}  Ce que ${p.name} a ${ecran.vu} aujourd'hui" else "Ce que ${ecran.la} a affiché aujourd'hui", 14.5f, soft = true), Ui.lp(c, 16))
        val (used, _) = profileTime(rules, p)
        val big = Usage.format(used)
        h.addView(Premium.bigNumber(c, big, ecran.vues, if (big.length > 4) 52f else 72f), Ui.lp(c, 4))
        val limit = limitOf(rules, p)
        if (limit > 0) {
            h.addView(Premium.heroProgress(c, used.toFloat() / (limit * 60_000L)), LinearLayout.LayoutParams(-1, Ui.dp(c, 6)).apply { topMargin = Ui.dp(c, 16) })
            h.addView(Premium.heroText(c, "sur ${Usage.format(limit * 60_000L)} autorisées par jour", 12.5f, soft = true), Ui.lp(c, 8))
        }
        page.addView(h, LinearLayout.LayoutParams(-1, -2))
        root = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; val pd = Ui.dp(c, 16); setPadding(pd, Ui.dp(c, 2), pd, 0) }
        page.addView(root, LinearLayout.LayoutParams(-1, -2))
        if (error != null) root.addView(Ui.text(c, "Vérifiez que ${ecran.la} est allumé${ecran.e} et sur le même Wi-Fi. Nouvel essai toutes les 30 s.", 13f, muted = true), Ui.lp(c, 14))
        val w = week
        if (w != null && w.has("sessions") && (p == null || filtered(p, w))) {
            root.addView(activityChartCard(w, limitOf(rules, p)), Ui.lp(c, 18))
        } else {
            // Ancienne appli TV (sans le détail des séances) : l'affichage d'avant
            listOf("today" to "Aujourd'hui", "week" to "Les 7 derniers jours", "hours" to "Les horaires").forEach { (id, title) ->
                root.addView(heading(title), Ui.lp(c, 22))
                renderDetail(rules, id)
            }
        }
        root.addView(AuroraNav.spacer(c))
    }

    /** Mode du cadre de diagramme de l'onglet Activité (0 = journée, 1 = horaires, 2 = semaine), gardé entre deux rafraîchissements. */
    private var chartMode = 0

    /**
     * Un seul cadre, trois modes : chiffres clés, diagramme précis (toucher = valeur exacte), puis tableau par appli.
     * Tout est calculé ici à partir des séances envoyées par la TV.
     */
    private fun activityChartCard(w: JSONObject, limitMin: Int): LinearLayout {
        val c = this
        val now = System.currentTimeMillis()
        val dayStart = Usage.startOfDay(now)
        val starts = (6 downTo 0).map { Usage.addDays(dayStart, -it) }
        val labels = w.optJSONObject("labels")
        fun name(pkg: String) = labels?.optString(pkg)?.ifBlank { null } ?: AppCatalog.name(pkg)
        val raw = w.optJSONArray("sessions")
        val list = (0 until (raw?.length() ?: 0)).mapNotNull { i ->
            raw?.optJSONArray(i)?.let { a -> Triple(a.optString(0), a.optLong(1), minOf(a.optLong(2), now)) }
        }.filter { it.third > it.second && it.first.isNotBlank() }
        // Les 3 applis les plus regardées sur 7 jours gardent chacune leur couleur, le reste va dans « Autres »
        val top = list.groupBy { it.first }.mapValues { e -> e.value.sumOf { it.third - it.second } }
            .entries.sortedByDescending { it.value }.map { it.key }
        val named = top.take(if (top.size <= 4) 4 else 3)
        val groupNames = named.map { name(it) } + if (top.size > 4) listOf("Autres") else emptyList()
        val sess = list.map { (pkg, a, b) -> ActivityChartView.Sess(named.indexOf(pkg).let { if (it < 0) 3 else it }, a, b) }

        val card = Ui.card(c)
        val readout = Ui.text(c, "", 13.5f, muted = true).apply { minLines = 2 }
        val stats = LinearLayout(c).apply { setPadding(0, Ui.dp(c, 16), 0, 0) }
        val table = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        val chart = ActivityChartView(c).apply {
            this.sessions = sess; this.groupNames = groupNames; this.dayStart = dayStart; this.limitMin = limitMin
            weekStarts = starts
            val fmt = SimpleDateFormat("EEE", Locale.FRANCE)
            weekLabels = starts.mapIndexed { i, t -> if (i == 6) "Auj." else fmt.format(java.util.Date(t)).trimEnd('.').replaceFirstChar { ch -> ch.uppercase() } }
            onPick = { readout.text = it; readout.setTextColor(Ui.color(c, R.color.ink)) }
        }
        fun stat(v: String, l: String) = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            addView(Ui.title(c, v, 21f)); addView(Ui.text(c, l, 12f, muted = true), Ui.lp(c, 3))
        }
        fun fill() {
            val m = ActivityChartView.Mode.values()[chartMode]
            chart.mode = m
            readout.setTextColor(Ui.color(c, R.color.muted))
            readout.text = when (m) {
                ActivityChartView.Mode.DAY -> "Touchez un bloc pour voir les heures exactes."
                ActivityChartView.Mode.HOURS -> "Touchez une heure pour voir le détail par appli."
                ActivityChartView.Mode.WEEK -> "Touchez un jour pour voir le détail par appli."
            }
            stats.removeAllViews()
            val isWeek = m == ActivityChartView.Mode.WEEK
            val per = if (isWeek) chart.minutes(starts.first(), dayStart + ActivityChartView.DAY) else chart.minutes(dayStart, now)
            val total = per.sum()
            if (isWeek) {
                val days = starts.map { chart.minutes(it, it + ActivityChartView.DAY).sum() }
                val active = days.count { it > 0 }.coerceAtLeast(1)
                stats.addView(stat(ActivityChartView.fmt(total), "sur 7 jours"), LinearLayout.LayoutParams(0, -2, 1f))
                stats.addView(stat(ActivityChartView.fmt(total / active), "par jour ${ecran.vu}"), LinearLayout.LayoutParams(0, -2, 1f))
                if (limitMin > 0) stats.addView(stat("${days.count { it > limitMin }}", "jours au-delà du contrat"), LinearLayout.LayoutParams(0, -2, 1f))
            } else {
                val today = sess.filter { it.end > dayStart }.map { ((minOf(it.end, now) - maxOf(it.start, dayStart)) / 60_000).toInt() }.filter { it >= 1 }
                stats.addView(stat(ActivityChartView.fmt(total), ecran.vues), LinearLayout.LayoutParams(0, -2, 1f))
                stats.addView(stat(if (limitMin > 0) ActivityChartView.fmt((limitMin - total).coerceAtLeast(0)) else "—",
                    if (limitMin > 0) "restantes sur ${ActivityChartView.fmt(limitMin)}" else "sans limite"), LinearLayout.LayoutParams(0, -2, 1f))
                stats.addView(stat("${today.size}", if (today.isEmpty()) "séance" else "séances · max ${ActivityChartView.fmt(today.maxOrNull() ?: 0)}"), LinearLayout.LayoutParams(0, -2, 1f))
            }
            // Tableau : appli, temps exact, part
            table.removeAllViews()
            val head = LinearLayout(c)
            head.addView(Ui.text(c, "Appli", 11.5f, muted = true), LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(Ui.text(c, if (isWeek) "7 jours" else "Aujourd'hui", 11.5f, muted = true).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(Ui.dp(c, 86), -2))
            head.addView(Ui.text(c, "Part", 11.5f, muted = true).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(Ui.dp(c, 52), -2))
            table.addView(head)
            per.indices.filter { per[it] > 0 }.sortedByDescending { per[it] }.forEach { g ->
                table.addView(Ui.divider(c), LinearLayout.LayoutParams(-1, 1).apply { topMargin = Ui.dp(c, 8) })
                val row = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, Ui.dp(c, 8), 0, 0) }
                row.addView(android.view.View(c).apply {
                    background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Ui.dp(c, 3).toFloat(); setColor(ActivityChartView.COLORS[g]) }
                }, LinearLayout.LayoutParams(Ui.dp(c, 10), Ui.dp(c, 10)).apply { marginEnd = Ui.dp(c, 8) })
                row.addView(Ui.text(c, groupNames.getOrElse(g) { "" }, 14f).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(Ui.text(c, ActivityChartView.fmt(per[g]), 14f).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(Ui.dp(c, 86), -2))
                row.addView(Ui.text(c, "${Math.round(per[g] * 100f / total.coerceAtLeast(1))} %", 14f).apply { gravity = Gravity.END; typeface = Ui.medium }, LinearLayout.LayoutParams(Ui.dp(c, 52), -2))
                table.addView(row)
            }
            if (total == 0) table.addView(Ui.text(c, if (isWeek) "${ecran.rien} ces 7 derniers jours." else "${ecran.rien} aujourd'hui.", 14f, muted = true), Ui.lp(c, 10))
        }
        lateinit var tabsView: android.view.View
        fun tabs(): android.view.View = Ui.tabs(c, listOf("Journée", "Horaires", "Semaine"), chartMode) { i ->
            chartMode = i
            val idx = card.indexOfChild(tabsView); card.removeView(tabsView); tabsView = tabs(); card.addView(tabsView, idx)
            fill()
        }.also { it.tag = "activite_modes" }
        tabsView = tabs()
        card.addView(tabsView)
        card.addView(stats)
        card.addView(readout, Ui.lp(c, 16))
        card.addView(chart, Ui.lp(c, 6))
        card.addView(table, Ui.lp(c, 14))
        fill()
        return card
    }

    /** État de la TV en une pastille (texte, couleur du point). */
    private fun tvState(): Pair<String, Int> {
        val st = status
        return when {
            error != null -> "${device.name} · injoignable" to Ui.color(this, R.color.danger)
            st == null -> "${device.name} · connexion…" to 0xFF9A9DC0.toInt()
            !st.optBoolean("interactive") -> "${device.name} · " + (if (device.isChildDevice) "écran éteint" else "en veille") to 0xFF9A9DC0.toInt()
            else -> "${device.name} · en direct" to Ui.color(this, R.color.mint)
        }
    }

    private fun heroTop(h: LinearLayout) {
        val c = this
        val top = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        val (txt, dot) = tvState()
        top.addView(Premium.heroPill(c, txt, dot), LinearLayout.LayoutParams(0, -2, 1f))
        if (lastOk > 0) top.addView(Premium.heroText(c, SimpleDateFormat("HH:mm", Locale.FRANCE).format(Date(lastOk)), 13f, soft = true))
        h.addView(top)
    }

    /**
     * Temps du jour d'un profil (ms) et temps restant (ms, null = sans limite), mesurés par la TV si elle les donne.
     * Tous écrans confondus : le temps du même enfant sur ses autres appareils de la famille est compris.
     */
    private fun profileTime(rules: fr.paul.telecommande.shared.BoxRules, p: fr.paul.telecommande.shared.Profile?): Pair<Long, Long?> {
        val st = status
        val u = st?.optJSONObject("profileUsage")?.optJSONObject(p?.id ?: "*")
        // Ancienne appli TV (sans temps par profil) : à défaut, le temps de toute la TV
        val used = (u?.optLong("ms") ?: st?.optLong("todayTotal") ?: 0L) + (u?.optLong("family") ?: 0L)
        val eff = rules.forProfile(p)
        if (!rules.enabled || !eff.enabled) return used to null
        if (u != null && u.has("left")) return used to u.optLong("left").takeIf { it >= 0 }
        val limit = eff.dailyTotalMin
        return used to if (limit > 0) (limit * 60_000L - used).coerceAtLeast(0) else null
    }

    private fun limitOf(rules: fr.paul.telecommande.shared.BoxRules, p: fr.paul.telecommande.shared.Profile?) =
        rules.forProfile(p).let { if (!rules.enabled || !it.enabled) 0 else it.dailyTotalMin }

    /** « Plus » : les autres gestes, en tuiles. */
    private fun moreActions(rules: fr.paul.telecommande.shared.BoxRules) {
        val sheet = TileSheet(this)
        val tiles = mutableListOf(
            TileSheet.Tile("⏱️", "Ajouter du temps", "Une autre durée, ou sur une seule appli", TileSheet.MINT) { sheet.push(addTimePage(sheet)) },
            TileSheet.Tile("🎉", "Récompense", "Afficher « Bravo ! » ${ecran.sur}", TileSheet.AMBER) { sheet.dismiss(); BoxActions.reward(this, device) },
            TileSheet.Tile("💬", "Message", "Écrire sur l'écran ${ecran.de}", TileSheet.SKY) { sheet.dismiss(); BoxActions.message(this, device) })
        if (rules.profiles.isNotEmpty()) tiles += TileSheet.Tile("👀", if (device.isChildDevice) "Qui l'utilise ?" else "Qui regarde ?", "Changer le profil ${ecran.sur}", TileSheet.INDIGO) {
            sheet.dismiss(); BoxActions.pickProfile(this, device, rules.profiles) { lifecycleScope.launch { load() } }
        }
        sheet.show(TileSheet.Page("✨", "Autres gestes", device.name) { sh, col -> sh.sections(col, TileSheet.Section(null, tiles)) })
    }

    /** Ajouter du temps : sur quoi (toute la TV ou une appli), puis combien. */
    private fun addTimePage(sheet: TileSheet): TileSheet.Page = TileSheet.Page("⏱️", "Ajouter du temps", "Sur ${ecran.tout}, ou sur une seule appli") { sh, col ->
        val st = status
        val todayMap = st?.optJSONObject("today"); val appLabels = st?.optJSONObject("labels")
        val pkgs = listOf("*") + (todayMap?.keys()?.asSequence()?.toList() ?: emptyList())
        sh.sections(col, TileSheet.Section(null, pkgs.map { pkg ->
            val name = if (pkg == "*") ecran.Tout else appLabels?.optString(pkg)?.ifBlank { null } ?: AppCatalog.name(pkg)
            TileSheet.Tile(if (pkg == "*") ecran.emoji else "▶️", name, if (pkg == "*") "${ecran.Temps} du jour" else "Cette appli seulement",
                if (pkg == "*") TileSheet.MINT else TileSheet.INDIGO, icon = if (pkg == "*") null else appIcon(pkg)) {
                sheet.push(TileSheet.Page("⏱️", name, "Combien de temps en plus ?") { s2, c2 ->
                    s2.sections(c2, TileSheet.Section(null, listOf(10, 15, 30, 60).map { m ->
                        TileSheet.Tile("", "+$m min", key = true) { sheet.dismiss(); grantTime(pkg, m) }
                    }, 2))
                })
            }
        }))
    }

    private fun grantTime(pkg: String, minutes: Int) {
        if (!unlocked) { Ui.requirePin(this, "Code parent pour ajouter du temps.") { unlocked = true; grantTime(pkg, minutes) }; return }
        lifecycleScope.launch {
            runCatching { BoxClient.of(this@BoxDashboardActivity, device).call("bonus", JSONObject().put("pkg", pkg).put("minutes", minutes)) }
                .onSuccess { Ui.toast(this@BoxDashboardActivity, "+$minutes min accordées") }
                .onFailure { Ui.toast(this@BoxDashboardActivity, "Erreur : ${it.message}") }
            load()
        }
    }

    /** « + 15 min » sur le temps de TV total, avec l'empreinte ou le code parent. */
    private fun quickBonus(minutes: Int) {
        if (!unlocked) { Ui.requirePin(this, "Code parent pour ajouter du temps.") { unlocked = true; quickBonus(minutes) }; return }
        lifecycleScope.launch {
            runCatching { BoxClient.of(this@BoxDashboardActivity, device).call("bonus", JSONObject().put("pkg", "*").put("minutes", minutes)) }
                .onSuccess { Ui.toast(this@BoxDashboardActivity, "+$minutes min accordées") }
                .onFailure { Ui.toast(this@BoxDashboardActivity, "${ecran.nom} injoignable : réessayez dans un instant") }
            load()
        }
    }

    // ---------- Onglet « Enfants » ----------

    /**
     * Bandeau nuit : l'enfant choisi (pastilles), son temps restant en très grand, sa barre, l'extinction du soir,
     * et les trois gestes du moment. Sans profil : une invitation claire à ajouter un enfant.
     */
    private fun familyHero(rules: fr.paul.telecommande.shared.BoxRules): LinearLayout {
        val c = this
        val st = status
        val h = Premium.hero(c)
        heroTop(h)
        h.addView(Premium.heroText(c, "Enfants", 28f, bold = true), Ui.lp(c, 18))
        val p = activityProfile(rules)
        if (rules.profiles.isNotEmpty()) h.addView(profileChips(rules, p), Ui.lp(c, 14))
        if (p == null) {
            h.addView(Premium.heroText(c, "Aucun enfant pour l'instant", 20f, bold = true), Ui.lp(c, 18))
            h.addView(Premium.heroText(c, if (device.isChildDevice) "Ajoutez un profil par enfant : chacun aura son temps d'écran et, si vous le souhaitez, son contrat."
                else "Ajoutez un profil par enfant : chacun aura son temps de TV, des programmes adaptés à son âge et, si vous le souhaitez, son contrat.", 14f, soft = true), Ui.lp(c, 6))
            h.addView(Premium.heroButton(c, "Ajouter un enfant", true) { openRules(-1) }, LinearLayout.LayoutParams(-1, Ui.dp(c, 52)).apply { topMargin = Ui.dp(c, 18) })
            return h
        }
        val watching = st?.optJSONObject("profile")?.optString("id") == p.id && st?.optBoolean("interactive") == true
        h.addView(Premium.heroText(c, "${p.emoji}  ${p.name}" + (if (watching) (if (device.isChildDevice) " · sur l'appareil" else " · devant la TV") else "") + (p.age()?.let { " · $it ans" } ?: ""), 14.5f, soft = true), Ui.lp(c, 16))
        val (used, left) = profileTime(rules, p)
        val limit = limitOf(rules, p)
        val (big, unit) = when {
            !rules.enabled -> "Libre" to "contrôle en pause"
            p.unlimited -> "Libre" to "profil parent"
            p.contract?.paused == true -> "Libre" to "contrat en pause"
            left != null && left <= 0 -> "0" to "min · temps écoulé"
            left != null -> ((left + 59_999) / 60_000).toInt().let { m -> if (m < 60) "$m" to "min restantes" else fr.paul.telecommande.shared.RulesEngine.fmt(left) to "restantes" }
            else -> Usage.format(used) to "aujourd'hui"
        }
        h.addView(Premium.bigNumber(c, big, unit, if (big.length > 4) 52f else 72f), Ui.lp(c, 4))
        if (limit > 0) h.addView(Premium.heroProgress(c, used.toFloat() / (limit * 60_000L)), LinearLayout.LayoutParams(-1, Ui.dp(c, 6)).apply { topMargin = Ui.dp(c, 16) })
        val eff = rules.forProfile(p)
        val elsewhere = elsewhere(p)
        val cap = listOfNotNull(
            if (limit > 0) "${Usage.format(used)} ${ecran.vues} sur ${Usage.format(limit * 60_000L)}" else if (!p.unlimited) "${Usage.format(used)} ${ecran.vues} aujourd'hui" else null,
            elsewhere,
            if (eff.enabled && eff.bedtimeEnabled) (if (device.isChildDevice) "Écran éteint à " else "TV éteinte à ") + fr.paul.telecommande.shared.ContractWizard.clock(eff.bedtimeStart) else null
        ).joinToString(" · ")
        if (cap.isNotBlank()) h.addView(Premium.heroText(c, cap, 12.5f, soft = true), Ui.lp(c, 8))
        val btns = LinearLayout(c)
        btns.addView(Premium.heroButton(c, "+ 15 min", true) { quickBonus(15) }, LinearLayout.LayoutParams(0, Ui.dp(c, 52), 1.3f))
        btns.addView(Premium.heroButton(c, "Message", false) { BoxActions.message(c, device) }, LinearLayout.LayoutParams(0, Ui.dp(c, 52), 1f).apply { marginStart = Ui.dp(c, 8) })
        btns.addView(Premium.heroButton(c, "Plus", false) { moreActions(rules) }, LinearLayout.LayoutParams(0, Ui.dp(c, 52), 1f).apply { marginStart = Ui.dp(c, 8) })
        h.addView(btns, Ui.lp(c, 20))
        return h
    }

    /**
     * « dont 20 min sur Tablette de Léo » : la part du temps du jour passée sur ses autres appareils de la famille
     * (la TV et les appareils des enfants partagent un seul temps d'écran). Null s'il n'y en a pas.
     */
    private fun elsewhere(p: fr.paul.telecommande.shared.Profile): String? {
        val d = status?.optJSONObject("profileUsage")?.optJSONObject(p.id)?.optJSONObject("familyDetail") ?: return null
        val parts = d.keys().asSequence().map { it to d.optLong(it) }.filter { it.second >= 60_000L }.sortedByDescending { it.second }
            .map { (name, ms) -> "${Usage.format(ms)} sur $name" }.toList()
        return if (parts.isEmpty()) null else "dont " + parts.joinToString(", ")
    }

    /**
     * Famille : avec qui cet écran partage le contrat et le temps du jour des enfants (TV, téléphones et tablettes),
     * et depuis quand il ne s'est pas synchronisé. Rien tant qu'il est seul.
     */
    private fun familyTile(): Tile? {
        val members = status?.optJSONObject("family")?.optJSONArray("members") ?: return null
        if (members.length() == 0) return null
        val now = System.currentTimeMillis()
        val parts = (0 until members.length()).mapNotNull { members.optJSONObject(it) }.map { m ->
            val last = m.optLong("last")
            val ago = when {
                last <= 0 -> "pas encore joint"
                now - last < 3 * 60_000L -> "à l'instant"
                now - last < 60 * 60_000L -> "il y a ${(now - last) / 60_000L} min"
                else -> "il y a plus d'une heure"
            }
            "${m.optString("name")} ($ago)"
        }
        return Tile("family", "🔄", "Synchronisé avec", parts.joinToString(" · "), 0x222563EB) {
            AlertDialog.Builder(this).setTitle("Famille")
                .setMessage("${device.name} partage directement le contrat et le temps du jour de chaque enfant avec : ${parts.joinToString(", ")}.\n\n" +
                    "Un seul temps d'écran par jour, tous écrans confondus, même quand ce téléphone est éteint ou loin de la maison.")
                .setPositiveButton("OK", null).show()
        }
    }

    /** Titre de partie, en phrase simple. */
    private fun heading(text: String) = Ui.title(this, text, 19f)

    // ---------- Tuiles : chaque écran de l'onglet Enfants en un coup d'œil ----------

    /** Volet premium ouvert depuis une tuile (et son écran), ou null. */
    private var sheet: TileSheet? = null
    private var sheetId: String? = null

    private class Tile(val id: String, val emoji: String, val title: String, val value: String, val tint: Int, val open: () -> Unit)

    /** Corps de l'onglet « Enfants » : la grille de tuiles (chaque tuile ouvre son volet). */
    private fun renderFamily(rules: fr.paul.telecommande.shared.BoxRules) {
        renderTiles(rules)
        // Le volet ouvert suit les nouvelles données (bonus accordé, pause, rafraîchissement)
        sheet?.takeIf { it.isShowing }?.refresh()
    }

    /** Construit des vues dans [v] avec les mêmes briques que l'écran (qui ajoutent dans [root]). */
    private inline fun into(v: LinearLayout, f: () -> Unit) { val saved = root; root = v; try { f() } finally { root = saved } }

    private fun openDetail(id: String) {
        val s = TileSheet(this)
        sheet = s; sheetId = id
        s.onDismiss = { if (sheet === s) { sheet = null; sheetId = null } }
        s.show(detailPage(id))
    }

    /** En-tête et contenu du volet d'une tuile (relu à chaque rafraîchissement). */
    private fun detailPage(id: String): TileSheet.Page {
        val rules = ParentalStore(this).boxRules(device.id)
        val p = activityProfile(rules)
        val name = p?.name
        val now = System.currentTimeMillis()
        val (used, _) = profileTime(rules, p)
        val build: (TileSheet, LinearLayout) -> Unit = { _, col -> into(col) { renderDetail(ParentalStore(this).boxRules(device.id), id) } }
        return when (id) {
            "rules" -> {
                val k = p?.contract
                val limit = limitOf(rules, p)
                TileSheet.Page(if (k != null) "📜" else "⏱️",
                    when { p == null -> "Règles"; p.unlimited -> "Profil ${p.name}"; k != null -> "Le contrat de ${p.name}"; else -> "Les règles de ${p.name}" },
                    when { p?.unlimited == true -> "Aucune limite, protégé par le code parent"; k?.paused == true -> "En pause : aucune limite pour l'instant"
                        k != null -> "Actif depuis ${((now - k.since) / fr.paul.telecommande.shared.ContractWizard.DAY_MS).coerceAtLeast(0)} jours"; else -> "Mode simple : une limite par jour" },
                    big = if (limit > 0) Usage.format(limit * 60_000L) else null, bigUnit = "par jour aujourd'hui", build = build)
            }
            "bonus" -> {
                val n = p?.contract?.bonuses?.count { it.at > now - 30 * fr.paul.telecommande.shared.ContractWizard.DAY_MS } ?: 0
                TileSheet.Page("⭐", if (name != null) "Les bonus de $name" else "Bonus", "Accordés avec un motif, gardés pour vos bilans",
                    big = if (p?.contract != null) "$n" else null, bigUnit = if (n > 1) "bonus ce mois-ci" else "bonus ce mois-ci", build = build)
            }
            "today" -> TileSheet.Page(ecran.emoji, "Aujourd'hui", if (name != null) "Ce que $name a ${ecran.vu}" else ecran.Tout,
                big = Usage.format(used), bigUnit = ecran.vues, build = build)
            "week" -> {
                val v = week?.optJSONArray("daily")?.let { a -> (0 until a.length()).map { a.optLong(it) } }
                val avg = v?.let { it.sum() / it.count { x -> x > 0 }.coerceAtLeast(1) }
                TileSheet.Page("📅", if (name != null) "La semaine de $name" else "La semaine", "Les 7 derniers jours",
                    big = avg?.let { Usage.format(it) }, bigUnit = "par jour ${ecran.vu}", build = build)
            }
            "hours" -> {
                val h = week?.optJSONArray("hourly")
                val peak = h?.let { (0 until 24).maxByOrNull { i -> it.optLong(i) }?.takeIf { i -> it.optLong(i) > 0 } }
                TileSheet.Page("🕗", if (name != null) "Les horaires de $name" else "Les horaires", (if (device.isChildDevice) "À quelles heures l'appareil est utilisé" else "À quelles heures la TV est regardée"),
                    big = peak?.let { "$it h" }, bigUnit = "le plus souvent", build = build)
            }
            "advice" -> {
                val names = status?.optJSONObject("labels")
                val n = fr.paul.telecommande.shared.RulesAdvisor.check(rules, { pkg -> names?.optString(pkg)?.ifBlank { null } ?: AppCatalog.name(pkg) })
                    .count { it.id !in Premium.dismissed(this, device.id) }
                TileSheet.Page("💡", "Conseils de l'assistant", "Des règles qui se contredisent ou ne servent à rien, corrigées d'un geste",
                    big = "$n", bigUnit = if (n > 1) "conseils" else "conseil", build = build)
            }
            "privacy" -> TileSheet.Page("🔒", "Vos données", "Restent chez vous", build = build)
            "unpair" -> TileSheet.Page("⛓️", "Appairage", device.name, build = build)
            else -> TileSheet.Page("✨", "Enfants", null, build = build)
        }
    }

    private fun renderTiles(rules: fr.paul.telecommande.shared.BoxRules) {
        val c = this
        val p = activityProfile(rules)
        val now = System.currentTimeMillis()
        val indigo = Ui.color(c, R.color.indigo_soft)
        val mint = 0x2634F5C5; val amber = Ui.color(c, R.color.amber_soft); val rose = 0x22E11D48; val sky = 0x222563EB
        val forKid = mutableListOf<Tile>()
        if (p != null) {
            val k = p.contract
            val limit = limitOf(rules, p)
            forKid += Tile("rules", if (k != null) "📜" else "⏱️", if (k != null) "Son contrat" else "Ses règles", when {
                p.unlimited -> "Profil parent · aucune limite"
                k?.paused == true -> "En pause"
                k != null -> "Actif · " + Usage.format(p.dailyTotalMin * 60_000L) + " / jour"
                limit > 0 -> Usage.format(limit * 60_000L) + " par jour"
                else -> "Sans limite de temps"
            }, indigo) { openDetail("rules") }
            if (!p.unlimited) forKid += Tile("bonus", "⭐", "Bonus", when {
                k == null -> "Avec un contrat"
                k.paused -> "Contrat en pause"
                else -> k.bonuses.count { it.at > now - 30 * fr.paul.telecommande.shared.ContractWizard.DAY_MS }.let { n ->
                    if (n == 0) "Aucun ce mois-ci" else "$n ce mois-ci" }
            }, amber) { openDetail("bonus") }
        }
        val (used, _) = profileTime(rules, p)
        forKid += Tile("today", ecran.emoji, "Aujourd'hui", Usage.format(used) + " " + ecran.vues, mint) { openDetail("today") }
        val week = this.week
        val weekVal = week?.optJSONArray("daily")?.let { a -> (0 until a.length()).map { a.optLong(it) } }?.let { v ->
            val act = v.count { it > 0 }.coerceAtLeast(1); "≈ " + Usage.format(v.sum() / act) + " par jour" } ?: "Chargement…"
        forKid += Tile("week", "📅", "Sa semaine", weekVal, sky) { openDetail("week") }
        val peak = week?.optJSONArray("hourly")?.let { h -> (0 until 24).maxByOrNull { h.optLong(it) }?.takeIf { h.optLong(it) > 0 } }
        forKid += Tile("hours", "🕗", "Ses horaires", peak?.let { "Surtout vers ${it} h" } ?: "Pas encore de données", indigo) { openDetail("hours") }
        val names = status?.optJSONObject("labels")
        val advices = fr.paul.telecommande.shared.RulesAdvisor.check(rules, { pkg -> names?.optString(pkg)?.ifBlank { null } ?: AppCatalog.name(pkg) })
            .filter { it.id !in Premium.dismissed(c, device.id) }
        // Trois groupes qui ne se mélangent plus : l'enfant (activité, contrat), les règles de la maison, et la TV elle-même (technique).
        val kidsCount = rules.profiles.count { !it.unlimited }
        val rulesGroup = mutableListOf<Tile>()
        if (!rules.enabled) rulesGroup += Tile("enable", "✅", "Activer les règles", "Pas à pas, en 2 minutes", mint) {
            startActivity(Intent(c, RulesWizardActivity::class.java).putExtra(RulesWizardActivity.EXTRA_ID, device.id))
        }
        if (rules.enabled) rulesGroup += Tile("advice", "💡", "Conseils", if (advices.isEmpty()) "Tout est cohérent" else "${advices.size} à regarder", amber) { openDetail("advice") }
        rulesGroup += Tile("all", "📋", "Toutes les règles", if (device.isChildDevice) "Applis et horaires" else "Applis, programmes, horaires", indigo) { openRules(-2) }
        rulesGroup += Tile("add", "➕", "Ajouter un enfant", "$kidsCount enfant" + if (kidsCount > 1) "s" else "", mint) { openRules(-1) }
        if (rules.enabled) rulesGroup += Tile("wizard", "🧭", "Pas à pas", "Tout régler, une question à la fois", sky) {
            startActivity(Intent(c, RulesWizardActivity::class.java).putExtra(RulesWizardActivity.EXTRA_ID, device.id))
        }
        val tv = listOfNotNull(
            familyTile(),
            Tile("health", "🩺", "Santé ${ecran.de}", if (device.isChildDevice) "Incidents, redémarrages" else "Mémoire, stockage, connexion", mint) { BoxActions.diagnostics(c, device) },
            Tile("privacy", "🔒", "Vos données", "Restent chez vous", indigo) { openDetail("privacy") },
            Tile("unpair", "⛓️", "Appairage", "Retirer ${ecran.cette}", rose) { openDetail("unpair") }
        )

        // À la manière de « Temps d'écran » : deux résumés en widgets, puis des listes groupées
        val widgets = forKid.filter { it.id == "today" || it.id == "week" }
        root.addView(heading(if (p != null) "Pour ${p.name}" else "Ce qui a été ${ecran.vu}"), Ui.lp(c, 22))
        tileGrid(widgets)
        val rest = forKid.filter { it.id != "today" && it.id != "week" }
        if (rest.isNotEmpty()) root.addView(entryList(rest), Ui.lp(c, 14))
        root.addView(Ui.groupTitle(c, "Les règles de la maison"), Ui.lp(c, 26))
        root.addView(entryList(rulesGroup), Ui.lp(c, 0))
        root.addView(Ui.groupTitle(c, ecran.Cette), Ui.lp(c, 26))
        root.addView(entryList(tv), Ui.lp(c, 0))
    }

    /** Liste groupée des entrées (icône teintée, titre, valeur du moment, chevron). */
    private fun entryList(tiles: List<Tile>): LinearLayout {
        val g = Ui.group(this)
        tiles.forEach { t ->
            Ui.addRow(g, Ui.row(this, t.emoji, t.title, null, t.value, danger = t.id == "unpair") { t.open() }.also { r ->
                (r.getChildAt(0)?.background as? android.graphics.drawable.GradientDrawable)?.setColor(t.tint)
            })
        }
        return g
    }

    /** Grille de tuiles, deux par ligne. */
    private fun tileGrid(tiles: List<Tile>) {
        val c = this
        tiles.chunked(2).forEach { pair ->
            val row = LinearLayout(c)
            pair.forEachIndexed { i, t ->
                row.addView(tileView(t), LinearLayout.LayoutParams(0, -1, 1f).apply { if (i == 0) marginEnd = Ui.dp(c, 6) else marginStart = Ui.dp(c, 6) })
            }
            if (pair.size == 1) row.addView(android.view.View(c), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = Ui.dp(c, 6) })
            root.addView(row, Ui.lp(c, 12))
        }
    }

    /** Une tuile : pastille colorée avec son icône, le nom de l'écran, et sa valeur du moment. */
    private fun tileView(t: Tile) = LinearLayout(this).apply {
        val c = this@BoxDashboardActivity
        orientation = LinearLayout.VERTICAL
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Ui.color(c, R.color.accent_soft)),
            android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Ui.dp(c, 24).toFloat(); setColor(Ui.color(c, R.color.surface)); setStroke(Ui.dp(c, 1), Ui.color(c, R.color.line))
            }, null)
        elevation = Ui.dp(c, 1).toFloat()
        setPadding(Ui.dp(c, 16), Ui.dp(c, 16), Ui.dp(c, 16), Ui.dp(c, 16))
        minimumHeight = Ui.dp(c, 132)
        addView(android.widget.TextView(c).apply {
            text = t.emoji; textSize = 22f; gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Ui.dp(c, 14).toFloat(); setColor(t.tint) }
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(Ui.dp(c, 46), Ui.dp(c, 46)))
        addView(android.view.View(c), LinearLayout.LayoutParams(1, 0, 1f))
        addView(Ui.text(c, t.title, 16f).apply { typeface = Ui.bold; maxLines = 2 }, Ui.lp(c, 14))
        addView(Ui.text(c, t.value, 13f, muted = true).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }, Ui.lp(c, 3))
        isClickable = true; isFocusable = true
        contentDescription = "${t.title} : ${t.value}"
        setOnClickListener { t.open() }
        Motion.pressable(this, 0.96f)
    }

    /** L'écran d'une tuile. */
    private fun renderDetail(rules: fr.paul.telecommande.shared.BoxRules, id: String) {
        val c = this
        val p = activityProfile(rules)
        when (id) {
            "rules" -> {
                if (p == null) { root.addView(Ui.card(c).apply { addView(Ui.text(c, "Choisissez d'abord un enfant, en haut de l'onglet Enfants.", 15f)) }, Ui.lp(c, 12)); return }
                when {
                    p.unlimited -> {
                        val card = Ui.card(c)
                        card.addView(Ui.text(c, "Aucune limite pour ce profil. Il est protégé par le code parent : un enfant ne peut pas le choisir ${ecran.sur}.", 15f).apply { setLineSpacing(0f, 1.2f) })
                        card.addView(Ui.button(c, "Modifier le profil") { openRules(rules.profiles.indexOf(p)) }, Ui.lp(c, 14))
                        root.addView(card, Ui.lp(c, 12))
                    }
                    p.contract != null -> contractCards(rules, p).forEach { root.addView(it, Ui.lp(c, 12)) }
                    else -> root.addView(simpleRulesCard(rules, p), Ui.lp(c, 12))
                }
            }
            "bonus" -> {
                if (p == null) { root.addView(Ui.card(c).apply { addView(Ui.text(c, "Choisissez d'abord un enfant, en haut de l'onglet Enfants.", 15f)) }, Ui.lp(c, 12)); return }
                val k = p.contract
                if (k != null && !k.paused) {
                    root.addView(bonusCard(p), Ui.lp(c, 12))
                    val recent = k.bonuses.takeLast(8).reversed()
                    if (recent.isNotEmpty()) {
                        val list = Ui.group(c)
                        val fmt = SimpleDateFormat("EEEE d MMMM", Locale.FRANCE)
                        recent.forEach { b -> Ui.addRow(list, Ui.row(c, "⭐", b.reason, fmt.format(Date(b.at)).replaceFirstChar { it.uppercase() }, value = "+${b.minutes} min")) }
                        root.addView(section("Derniers bonus"), Ui.lp(c, 20))
                        root.addView(list, Ui.lp(c, 8))
                    }
                } else {
                    val card = Ui.card(c)
                    card.addView(Ui.text(c, if (k?.paused == true) "Le contrat de ${p.name} est en pause : pas de bonus pour l'instant."
                        else "Les bonus avec un motif (« Devoirs faits »…) font partie du contrat. En attendant, « + 15 min » en haut ajoute du temps tout de suite.", 15f).apply { setLineSpacing(0f, 1.2f) })
                    if (k == null) card.addView(Ui.button(c, "Créer son contrat", primary = true) { openContract(p, false) }, Ui.lp(c, 14))
                    root.addView(card, Ui.lp(c, 12))
                }
            }
            "today", "week", "hours" -> {
                val card = Ui.card(c)
                when (id) { "today" -> todayTab(card, rules); "week" -> weekTab(card); else -> hoursTab(card) }
                root.addView(card, Ui.lp(c, 12))
            }
            "advice" -> {
                val names = status?.optJSONObject("labels")
                val advices = fr.paul.telecommande.shared.RulesAdvisor.check(rules, { pkg -> names?.optString(pkg)?.ifBlank { null } ?: AppCatalog.name(pkg) })
                    .filter { it.id !in Premium.dismissed(c, device.id) }
                if (advices.isEmpty()) root.addView(Ui.card(c).apply { addView(Ui.text(c, "Rien à signaler : vos règles sont cohérentes.", 15f)) }, Ui.lp(c, 12))
                advices.forEach { adv ->
                    root.addView(Premium.adviceCard(c, adv, onFix = { f -> applyFix(f) }, onDismiss = { Premium.dismiss(c, device.id, adv.id); render() }), Ui.lp(c, 12))
                }
            }
            "privacy" -> {
                val since = week?.optLong("since")?.takeIf { it > 0 }
                val card = Ui.card(c)
                card.addView(Ui.text(c, "Tout reste sur la box et sur ce téléphone, échangé en chiffré sur votre Wi-Fi. Aucun compte, aucun serveur, aucune publicité." +
                    (if (since != null) "\n\nMesuré depuis le " + DateFormat.getDateInstance(DateFormat.LONG, Locale.FRANCE).format(Date(since)) + "." else ""), 15f).apply { setLineSpacing(0f, 1.25f) })
                root.addView(card, Ui.lp(c, 12))
            }
            "unpair" -> {
                val card = Ui.card(c)
                card.addView(Ui.text(c, (if (device.isChildDevice) "Retirer l'appairage : cet appareil n'appliquera plus vos règles à jour, et ce téléphone ne le verra plus. Vous pourrez le réappairer plus tard."
                    else "Retirer l'appairage : cette TV n'appliquera plus vos règles à jour, et ce téléphone ne la verra plus. Vous pourrez la réappairer plus tard."), 15f).apply { setLineSpacing(0f, 1.2f) })
                card.addView(Ui.button(c, "Retirer l'appairage") {
                    Ui.requirePin(c, "Retirer l'appairage ? ${ecran.La} n'appliquera plus vos règles à jour.") {
                        lifecycleScope.launch {
                            runCatching { BoxClient.of(c, device).call("unpair") }
                            device.boxFp = ""; DeviceStore(c).save(device); BoxLink.sync(c); finish()
                        }
                    }
                }.apply { setTextColor(Ui.color(c, R.color.danger)) }, Ui.lp(c, 14))
                root.addView(card, Ui.lp(c, 12))
            }
            else -> {}
        }
    }

    /** Enfant sans contrat : sa règle en une phrase, le temps par jour réglable d'un geste, et l'invitation au contrat. */
    private fun simpleRulesCard(rules: fr.paul.telecommande.shared.BoxRules, p: fr.paul.telecommande.shared.Profile): android.view.View {
        val c = this
        val card = Ui.card(c)
        card.addView(Ui.text(c, "", 16f).apply { text = sentence(rules, p); setLineSpacing(0f, 1.2f) })
        if (rules.enabled) {
            val effective = if (p.dailyTotalMin > 0) p.dailyTotalMin else rules.dailyTotalMin
            val step = LinearLayout(c).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.color(c, R.color.surface2)); cornerRadius = Ui.dp(c, 30).toFloat() }
                setPadding(Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 6))
            }
            fun stepBtn(label: String, desc: String, primary: Boolean, delta: Int) = android.widget.TextView(c).apply {
                text = label; gravity = Gravity.CENTER; textSize = 22f; contentDescription = desc
                setTextColor(if (primary) android.graphics.Color.WHITE else Ui.color(c, R.color.ink))
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Ui.color(c, if (primary) R.color.primary else R.color.surface))
                }
                elevation = Ui.dp(c, 1).toFloat()
                isClickable = true; isFocusable = true
                setOnClickListener { changeDaily(p.id, delta) }
                Motion.pressable(this, 0.88f)
            }
            step.addView(stepBtn("−", "Réduire de 15 minutes", false, -15), LinearLayout.LayoutParams(Ui.dp(c, 50), Ui.dp(c, 50)))
            val mid = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            mid.addView(Ui.title(c, if (effective > 0) Usage.format(effective * 60_000L) else "Sans limite", 22f).apply { gravity = Gravity.CENTER })
            mid.addView(Ui.text(c, if (device.isChildDevice) "d'écran par jour" else "de TV par jour", 12f, muted = true).apply { gravity = Gravity.CENTER })
            step.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
            step.addView(stepBtn("+", "Ajouter 15 minutes", true, 15), LinearLayout.LayoutParams(Ui.dp(c, 50), Ui.dp(c, 50)))
            card.addView(step, Ui.lp(c, 16))
        }
        card.addView(Ui.divider(c), LinearLayout.LayoutParams(-1, 1).apply { topMargin = Ui.dp(c, 18) })
        card.addView(Ui.text(c, "Envie de règles plus complètes ? Le contrat se règle en 5 phrases : semaine, week-end, extinction le soir, bonus.", 13.5f, muted = true), Ui.lp(c, 14))
        val links = LinearLayout(c)
        links.addView(Ui.button(c, "Créer son contrat", primary = true) { openContract(p, false) }.compact(),
            LinearLayout.LayoutParams(0, Ui.dp(c, 50), 1.2f).apply { marginEnd = Ui.dp(c, 5) })
        links.addView(Ui.button(c, "Modifier") { openRules(rules.profiles.indexOf(p)) }.compact(),
            LinearLayout.LayoutParams(0, Ui.dp(c, 50), 1f).apply { marginStart = Ui.dp(c, 5) })
        card.addView(links, Ui.lp(c, 12))
        return card
    }

    /** Pastilles de profil dans le bandeau : on choisit l'enfant dont on veut voir l'activité. */
    private fun profileChips(rules: fr.paul.telecommande.shared.BoxRules, sel: fr.paul.telecommande.shared.Profile?): android.view.View {
        val c = this
        val row = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        rules.profiles.forEach { p ->
            val on = p.id == sel?.id
            row.addView(android.widget.TextView(c).apply {
                text = "${p.emoji}  ${p.name}"; textSize = 14f; maxLines = 1; gravity = Gravity.CENTER
                typeface = if (on) Ui.bold else Ui.medium
                setTextColor(if (on) Ui.color(c, R.color.hero_bg) else android.graphics.Color.WHITE)
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = Ui.dp(c, 20).toFloat()
                    if (on) setColor(android.graphics.Color.WHITE) else { setColor(0x14FFFFFF); setStroke(Ui.dp(c, 1), 0x40FFFFFF) }
                }
                minHeight = Ui.dp(c, 44); setPadding(Ui.dp(c, 16), 0, Ui.dp(c, 16), 0)
                contentDescription = "Voir l'activité de ${p.name}"
                isClickable = true; isFocusable = true
                setOnClickListener {
                    if (on) return@setOnClickListener
                    selected = p.id; week = null; today = null; render()
                    lifecycleScope.launch { load() }
                }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = Ui.dp(c, 8) })
        }
        return android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    /** Encart « demande de temps » : texte + deux boutons ronds Refuser / Accepter. */
    private fun requestCard(r: JSONObject): android.view.View {
        val c = this
        val card = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.color(c, R.color.notice_bg)); cornerRadius = Ui.dp(c, 26).toFloat() }
            setPadding(Ui.dp(c, 18), Ui.dp(c, 14), Ui.dp(c, 12), Ui.dp(c, 14))
        }
        val t = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        t.addView(Ui.text(c, "+${r.optInt("minutes")} min demandées", 15.5f).apply { typeface = Ui.bold })
        t.addView(Ui.text(c, r.optString("label").ifBlank { "Depuis ${ecran.la}" }, 13f).apply { setTextColor(Ui.color(c, R.color.notice_ink)) })
        card.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        fun round(icon: Int, desc: String, bg: Int, fg: Int, action: () -> Unit) = android.widget.ImageButton(c).apply {
            setImageResource(icon); imageTintList = android.content.res.ColorStateList.valueOf(fg); contentDescription = desc
            background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(bg) }
            setOnClickListener { action() }
        }
        card.addView(round(R.drawable.ic_close, "Refuser", Ui.color(c, R.color.surface), Ui.color(c, R.color.ink)) { respond(r, false) },
            LinearLayout.LayoutParams(Ui.dp(c, 46), Ui.dp(c, 46)).apply { marginEnd = Ui.dp(c, 8) })
        card.addView(round(R.drawable.ic_ok, "Accepter", Ui.color(c, R.color.primary), android.graphics.Color.WHITE) { respond(r, true) },
            LinearLayout.LayoutParams(Ui.dp(c, 46), Ui.dp(c, 46)))
        return card
    }

    private var unlocked = false

    /** Bouton de demi-largeur : une seule ligne, jamais coupé. */
    private fun android.widget.TextView.compact() = apply {
        maxLines = 1; textSize = 14f; minHeight = 0; setPadding(Ui.dp(context, 10), 0, Ui.dp(context, 10), 0)
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    /** La règle du profil (ou de toute la famille), en français courant, chiffres en couleur. */
    private fun sentence(r: fr.paul.telecommande.shared.BoxRules, p: fr.paul.telecommande.shared.Profile?): CharSequence {
        val b = android.text.SpannableStringBuilder()
        fun strong(t: String) {
            val s = b.length; b.append(t)
            b.setSpan(android.text.style.ForegroundColorSpan(Ui.color(this, R.color.accent)), s, b.length, 0)
            b.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), s, b.length, 0)
        }
        fun hm(m: Int) = if (m % 60 == 0) "${m / 60} h" else "${m / 60} h %02d".format(m % 60)
        if (!r.enabled) { b.append("Le contrôle parental est "); strong("en pause"); b.append(" : ${ecran.la} n'a aucune limite, pour aucun profil."); return b }
        if (p != null && p.unlimited) { strong(p.name); b.append(" : "); strong("aucune limite"); b.append(". Ce profil est protégé par le code parent."); return b }
        val daily = if (p != null && p.dailyTotalMin > 0) p.dailyTotalMin else r.dailyTotalMin
        if (p != null) { strong(p.name); p.age()?.let { b.append(" ($it ans)") }; b.append(if (device.isChildDevice) " peut utiliser l'appareil " else " peut regarder la TV ") }
        else b.append(if (device.isChildDevice) "Sans profil choisi, l'appareil peut être utilisé " else "Sans profil choisi, la TV peut être regardée ")
        if (daily > 0) strong(Usage.format(daily * 60_000L) + " par jour") else strong("sans limite de temps")
        if (r.activeFrom != r.activeTo) { b.append(", entre "); strong(hm(r.activeFrom)); b.append(" et "); strong(hm(r.activeTo)) }
        b.append(".")
        if (r.bedtimeEnabled) { b.append(" Couvre-feu à "); strong(hm(r.bedtimeStart)); b.append(".") }
        val age = p?.programMaxAge() ?: r.maxAge
        if (age > 0) { b.append(" Programmes "); strong("jusqu'à $age ans"); b.append(".") }
        val blocked = r.apps.values.count { it.blocked }
        if (blocked > 0) { b.append(" "); strong("$blocked appli" + if (blocked > 1) "s bloquées" else " bloquée"); b.append(".") }
        return b
    }

    /** Enfant affiché (null = automatique : l'enfant qui regarde, sinon le premier enfant). */
    private var selected: String? = null

    /** Ouvre les règles complètes ; [profileIndex] ≥ 0 : directement la fiche du profil, −1 : nouveau profil. */
    private fun openRules(profileIndex: Int) {
        startActivity(Intent(this, BoxRulesActivity::class.java).putExtra(BoxRulesActivity.EXTRA_ID, device.id)
            .apply { if (profileIndex >= -1) putExtra(BoxRulesActivity.EXTRA_PROFILE, profileIndex) })
    }

    /** Applique une correction proposée par l'assistant (code parent), puis l'envoie à la TV. */
    private fun applyFix(f: fr.paul.telecommande.shared.RulesAdvisor.Fix) {
        if (!unlocked) { Ui.requirePin(this, "Code parent pour corriger la règle.") { unlocked = true; applyFix(f) }; return }
        val store = ParentalStore(this)
        val r = store.boxRules(device.id)
        f.applyTo(r)
        BoxLink.stage(this, device, r)
        render()
        lifecycleScope.launch {
            when (BoxLink.push(this@BoxDashboardActivity, device, r)) {
                BoxLink.SendResult.Sent -> Ui.toast(this@BoxDashboardActivity, "Règle corrigée ${ecran.sur} ✓")
                BoxLink.SendResult.Offline -> Ui.toast(this@BoxDashboardActivity, "${ecran.nom} injoignable : la correction partira à sa prochaine connexion")
                BoxLink.SendResult.Conflict -> render()
            }
        }
    }

    /** Réglage rapide du temps par jour (pas de 15 min), protégé par le code parent, envoyé tout de suite à la TV. */
    private fun changeDaily(profileId: String?, delta: Int) {
        val apply = {
            unlocked = true
            val store = ParentalStore(this)
            val r = store.boxRules(device.id)
            val i = r.profiles.indexOfFirst { it.id == profileId }
            if (i >= 0) {
                // Profil enfant : son propre temps (au moins 15 min ; il part du temps de la famille s'il n'en avait pas)
                val p = r.profiles[i]
                val base = if (p.dailyTotalMin > 0) p.dailyTotalMin else r.dailyTotalMin.takeIf { it > 0 } ?: 120
                r.profiles[i] = p.copy(dailyTotalMin = (base + delta).coerceIn(15, 24 * 60),
                    weekendMin = if (p.weekendMin > 0) (p.weekendMin + delta).coerceIn(15, 24 * 60) else 0)
            } else r.dailyTotalMin = (r.dailyTotalMin + delta).coerceIn(0, 24 * 60)
            BoxLink.stage(this, device, r)
            render()
            lifecycleScope.launch {
                when (BoxLink.push(this@BoxDashboardActivity, device, r)) {
                    BoxLink.SendResult.Offline -> Ui.toast(this@BoxDashboardActivity, "${ecran.nom} injoignable : la nouvelle limite sera envoyée à sa prochaine connexion")
                    BoxLink.SendResult.Conflict -> render()
                    BoxLink.SendResult.Sent -> Unit
                }
            }
        }
        if (unlocked) apply() else Ui.requirePin(this, "Code parent pour modifier le temps par jour.") { apply() }
    }

    private fun loadingText() = if (error != null) "Pas de données : ${ecran.la} ne répond pas pour l'instant." else "Chargement…"

    private fun appIcon(pkg: String) = runCatching { fr.paul.telecommande.core.AppIcons.icon(this, device.id, pkg) }.getOrNull()

    private fun todayTab(card: LinearLayout, rules: fr.paul.telecommande.shared.BoxRules) {
        val c = this
        val st = status
        val p = activityProfile(rules)
        // Profil choisi : ses applis du jour ; sans profils (ou ancienne appli TV) : toute la TV
        val own = today?.takeIf { filtered(p, it) }
        val todayMap = own?.optJSONObject("byApp") ?: st?.optJSONObject("today")
        val appLabels = own?.optJSONObject("labels") ?: st?.optJSONObject("labels")
        val entries = todayMap?.keys()?.asSequence()?.map { it to todayMap.optLong(it) }?.filter { it.second > 0 }?.sortedByDescending { it.second }?.toList() ?: emptyList()
        if (entries.isEmpty()) { card.addView(Ui.text(c, if (st == null) loadingText() else if (p != null) "${p.name} n'a rien ${ecran.vu} aujourd'hui." else "${ecran.rien} aujourd'hui.", 14f, muted = true), Ui.lp(c, 16)); return }
        // Les limites par appli ne concernent pas le profil parent
        val limited = rules.enabled && rules.forProfile(p).enabled
        val max = entries.maxOf { it.second }
        val shown = if (showAllApps) entries else entries.take(4)
        shown.forEach { (pkg, ms) ->
            val limit = if (limited) rules.apps[pkg]?.limitMin ?: 0 else 0
            val over = limit > 0 && ms >= limit * 60_000L
            val line = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, Ui.dp(c, 14), 0, 0) }
            val icon = appIcon(pkg)
            if (icon != null) line.addView(ImageView(c).apply {
                setImageBitmap(icon); scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Ui.dp(c, 8).toFloat() }
                importantForAccessibility = ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(Ui.dp(c, 32), Ui.dp(c, 32)).apply { marginEnd = Ui.dp(c, 12) })
            val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            val top = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
            top.addView(Ui.text(c, appLabels?.optString(pkg)?.ifBlank { null } ?: AppCatalog.name(pkg), 15f).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            top.addView(Ui.text(c, Usage.format(ms) + if (limit > 0) " / ${Usage.format(limit * 60_000L)}" else "", 13.5f, muted = !over).apply {
                if (over) setTextColor(Ui.color(c, R.color.danger)); setPadding(Ui.dp(c, 8), 0, 0, 0)
            })
            col.addView(top)
            val ratio = if (limit > 0) ms.toFloat() / (limit * 60_000L) else ms.toFloat() / max
            col.addView(Ui.progress(c, ratio, over), LinearLayout.LayoutParams(-1, Ui.dp(c, 5)).apply { topMargin = Ui.dp(c, 6) })
            line.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(line)
        }
        if (entries.size > 4) card.addView(Ui.text(c, if (showAllApps) "Voir moins" else "Voir les ${entries.size - 4} autres", 14f).apply {
            setTextColor(Ui.color(c, R.color.accent)); typeface = Ui.medium; gravity = Gravity.CENTER
            setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 2)); isClickable = true; isFocusable = true
            setOnClickListener { showAllApps = !showAllApps; render() }
        }, Ui.lp(c, 4))
    }

    private fun weekTab(card: LinearLayout) {
        val c = this
        val w = week ?: run { card.addView(Ui.text(c, loadingText(), 14f, muted = true), Ui.lp(c, 16)); return }
        val now = System.currentTimeMillis()
        val days = (6 downTo 0).map { Usage.addDays(Usage.startOfDay(now), -it) }
        val daily = w.optJSONArray("daily")
        val values = days.indices.map { i -> daily?.optLong(i) ?: 0L }
        val total = values.sum()
        val activeDays = values.count { it > 0 }.coerceAtLeast(1)
        val stats = LinearLayout(c).apply { setPadding(0, Ui.dp(c, 16), 0, 0) }
        fun stat(v: String, l: String) = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            addView(Ui.title(c, v, 22f)); addView(Ui.text(c, l, 12f, muted = true))
        }
        stats.addView(stat(Usage.format(total), "sur 7 jours"), LinearLayout.LayoutParams(0, -2, 1f))
        stats.addView(stat(Usage.format(total / activeDays), "par jour ${ecran.vu}"), LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(stats)

        val byApp = w.optJSONObject("byApp"); val wl = w.optJSONObject("labels")
        if (byApp != null && byApp.length() > 0) {
            card.addView(Ui.divider(c), LinearLayout.LayoutParams(-1, 1).apply { topMargin = Ui.dp(c, 16) })
            card.addView(Ui.label(c, "Applis les plus utilisées"), Ui.lp(c, 14))
            val wMap = byApp.keys().asSequence().associateWith { byApp.optLong(it) }
            val wSlices = PieChartView.slicesFor(wMap) { pkg -> wl?.optString(pkg)?.ifBlank { null } ?: AppCatalog.name(pkg) }
            val wColor = wSlices.associate { it.key to it.color }
            val pieRow = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
            pieRow.addView(PieChartView(c).apply {
                heightDp = 120; slices = wSlices; centerTitle = ""; centerSub = ""
            }, LinearLayout.LayoutParams(Ui.dp(c, 120), Ui.dp(c, 120)).apply { marginEnd = Ui.dp(c, 14) })
            val legend = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
            wMap.entries.sortedByDescending { it.value }.take(5).forEach { (pkg, ms) ->
                val line = LinearLayout(c).apply { setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 4)); gravity = Gravity.CENTER_VERTICAL }
                line.addView(android.view.View(c).apply {
                    background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(wColor[pkg] ?: 0xFF9CA3AF.toInt()) }
                }, LinearLayout.LayoutParams(Ui.dp(c, 10), Ui.dp(c, 10)).apply { marginEnd = Ui.dp(c, 8) })
                line.addView(Ui.text(c, wl?.optString(pkg)?.ifBlank { null } ?: AppCatalog.name(pkg), 13.5f).apply {
                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, -2, 1f))
                line.addView(Ui.text(c, Usage.format(ms), 13f, muted = true).apply { setPadding(Ui.dp(c, 6), 0, 0, 0) })
                legend.addView(line)
            }
            pieRow.addView(legend, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(pieRow, Ui.lp(c, 10))
        }
    }

    private fun hoursTab(card: LinearLayout) {
        val c = this
        val w = week ?: run { card.addView(Ui.text(c, loadingText(), 14f, muted = true), Ui.lp(c, 16)); return }
        val hourly = w.optJSONArray("hourly")
        card.addView(Ui.text(c, (if (device.isChildDevice) "À quelles heures l'appareil est utilisé (7 derniers jours)." else "À quelles heures la TV est regardée (7 derniers jours)."), 13f, muted = true), Ui.lp(c, 14))
        card.addView(BarChartView(c).apply {
            heightDp = 120; showValues = false
            highlight = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            labels = (0 until 24).map { if (it % 6 == 0) "${it}h" else "" }
            valuesMin = (0 until 24).map { ((hourly?.optLong(it) ?: 0L) / 60_000).toInt() }
        }, Ui.lp(c, 10))
        card.addView(Ui.text(c, peakText(hourly) ?: "Pas encore assez de données.", 13.5f), Ui.lp(c, 10))
    }

    private fun peakText(hourly: org.json.JSONArray?): String? {
        if (hourly == null) return null
        val v = (0 until 24).map { hourly.optLong(it) }
        val total = v.sum(); if (total <= 0) return null
        val peak = v.indices.maxByOrNull { v[it] } ?: return null
        val evening = (18..23).sumOf { v[it] } * 100 / total
        return "Pic vers ${peak}h · $evening % du temps entre 18h et minuit"
    }

    private fun respond(r: JSONObject, accept: Boolean) {
        // Accorder du temps demande le parent (comme la récompense et le temps par jour) ; refuser, non.
        if (accept && !unlocked) { Ui.requirePin(this, "Code parent pour accorder ce temps.") { unlocked = true; respond(r, true) }; return }
        lifecycleScope.launch {
            BoxLink.respond(this@BoxDashboardActivity, device, r.optString("id"), accept, r.optInt("minutes", 15))
                .onFailure { Ui.toast(this@BoxDashboardActivity, "Erreur : ${it.message}") }
            load()
        }
    }

    private fun addTime() {
        if (!unlocked) { Ui.requirePin(this, "Code parent pour ajouter du temps.") { unlocked = true; addTime() }; return }
        val st = status
        val todayMap = st?.optJSONObject("today"); val appLabels = st?.optJSONObject("labels")
        val pkgs = listOf("*") + (todayMap?.keys()?.asSequence()?.toList() ?: emptyList())
        val names = pkgs.map { if (it == "*") "${ecran.Temps} total" else appLabels?.optString(it)?.ifBlank { null } ?: AppCatalog.name(it) }
        AlertDialog.Builder(this).setTitle("Ajouter du temps sur…").setItems(names.toTypedArray()) { _, i ->
            val opts = listOf(10, 15, 30, 60)
            AlertDialog.Builder(this).setTitle(names[i]).setItems(opts.map { "+$it min" }.toTypedArray()) { _, j ->
                lifecycleScope.launch {
                    runCatching { BoxClient.of(this@BoxDashboardActivity, device).call("bonus", JSONObject().put("pkg", pkgs[i]).put("minutes", opts[j])) }
                        .onSuccess { Ui.toast(this@BoxDashboardActivity, "+${opts[j]} min accordées") }
                        .onFailure { Ui.toast(this@BoxDashboardActivity, "Erreur : ${it.message}") }
                    load()
                }
            }.show()
        }.show()
    }

    // ---------- Contrat parental ----------

    /** Modifie un profil (code parent), l'enregistre et l'envoie à la TV. */
    private fun editProfile(profileId: String, reason: String, block: (fr.paul.telecommande.shared.BoxRules, fr.paul.telecommande.shared.Profile) -> Unit) {
        val apply = {
            unlocked = true
            val store = ParentalStore(this)
            val r = store.boxRules(device.id)
            r.profiles.firstOrNull { it.id == profileId }?.let { p ->
                block(r, p)
                BoxLink.stage(this, device, r)
                render()
                lifecycleScope.launch {
                    when (BoxLink.push(this@BoxDashboardActivity, device, r)) {
                        BoxLink.SendResult.Offline -> Ui.toast(this@BoxDashboardActivity, "${ecran.nom} injoignable : le contrat sera envoyé à sa prochaine connexion")
                        BoxLink.SendResult.Conflict -> render()
                        BoxLink.SendResult.Sent -> Unit
                    }
                }
            }
            Unit
        }
        if (unlocked) apply() else Ui.requirePin(this, reason) { apply() }
    }

    private fun openContract(p: fr.paul.telecommande.shared.Profile, mixer: Boolean) {
        startActivity(Intent(this, ContractActivity::class.java).putExtra(ContractActivity.EXTRA_ID, device.id)
            .putExtra(ContractActivity.EXTRA_PROFILE, p.id).apply { if (mixer) putExtra(ContractActivity.EXTRA_START, ContractActivity.START_MIXER) })
    }

    /** Cartes « Contrat » de l'écran Parental : proposer d'en créer un, ou l'état du contrat, son bilan et ses gestes. */
    private fun contractCards(rules: fr.paul.telecommande.shared.BoxRules, p: fr.paul.telecommande.shared.Profile): List<android.view.View> {
        val c = this
        val k = p.contract
        if (k == null) {
            val card = Ui.card(c)
            card.addView(Ui.text(c, "Fixez les règles de ${p.name} à votre façon", 16f).apply { typeface = Ui.bold })
            card.addView(Ui.text(c, "5 phrases à compléter, puis tout se règle d'un geste à la table de mixage. Vous pourrez le mettre en pause, le modifier ou l'arrêter à tout moment.", 13.5f, muted = true), Ui.lp(c, 6))
            card.addView(Ui.button(c, "Créer le contrat de ${p.name}", primary = true) { openContract(p, false) }, Ui.lp(c, 14))
            return listOf(card)
        }
        val out = mutableListOf<android.view.View>()
        reviewCard(p)?.let { out += it }
        val card = Ui.card(c)
        val days = ((System.currentTimeMillis() - k.since) / fr.paul.telecommande.shared.ContractWizard.DAY_MS).toInt()
        card.addView(Ui.pill(c, if (k.paused) "En pause : aucune limite pour ${p.name}" else if (days < 1) "Actif depuis aujourd'hui" else "Actif depuis $days jour" + if (days > 1) "s" else "",
            Ui.color(c, if (k.paused) R.color.amber else R.color.ok)), LinearLayout.LayoutParams(-2, -2))
        card.addView(Ui.text(c, fr.paul.telecommande.shared.ContractWizard.sentence(p.name, fr.paul.telecommande.shared.ContractWizard.mixOf(rules, p)), 15f).apply { setLineSpacing(0f, 1.2f) }, Ui.lp(c, 12))
        if (k.showChild) card.addView(Ui.text(c, "Montré à ${p.name} ${ecran.sur}.", 12.5f, muted = true), Ui.lp(c, 6))
        val btns = LinearLayout(c)
        btns.addView(Ui.button(c, "Modifier", primary = true) { openContract(p, true) }, LinearLayout.LayoutParams(0, Ui.dp(c, 50), 1f).apply { marginEnd = Ui.dp(c, 4) })
        btns.addView(Ui.button(c, if (k.paused) "Reprendre" else "Pause") {
            editProfile(p.id, if (k.paused) "Code parent pour reprendre le contrat." else "Code parent pour mettre le contrat en pause.") { _, q ->
                q.contract?.status = if (k.paused) fr.paul.telecommande.shared.Contract.ACTIVE else fr.paul.telecommande.shared.Contract.PAUSED
            }
        }, LinearLayout.LayoutParams(0, Ui.dp(c, 50), 1f).apply { marginStart = Ui.dp(c, 4); marginEnd = Ui.dp(c, 4) })
        btns.addView(Ui.button(c, "Arrêter") {
            AlertDialog.Builder(c).setTitle("Arrêter le contrat de ${p.name} ?")
                .setMessage("${p.name} garde sa limite actuelle en semaine, en mode simple. Les bonus, les relectures et l'extinction du soir propres au contrat s'arrêtent.")
                .setPositiveButton("Arrêter") { _, _ -> editProfile(p.id, "Code parent pour arrêter le contrat.") { _, q -> fr.paul.telecommande.shared.ContractWizard.stop(q) } }
                .setNegativeButton("Annuler", null).show()
        }, LinearLayout.LayoutParams(0, Ui.dp(c, 50), 1f).apply { marginStart = Ui.dp(c, 4) })
        card.addView(btns, Ui.lp(c, 14))
        out += card
        return out
    }

    /** Bilan proposé au parent quand c'est le moment (relecture prévue ou bonus répétés), ou null. */
    private fun reviewCard(p: fr.paul.telecommande.shared.Profile): android.view.View? {
        val c = this
        val rv = fr.paul.telecommande.shared.ContractWizard.review(p.name, p.contract, System.currentTimeMillis()) ?: return null
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply { setColor(Ui.color(c, R.color.indigo_soft)); cornerRadius = Ui.dp(c, 24).toFloat() }
            setPadding(Ui.dp(c, 18), Ui.dp(c, 16), Ui.dp(c, 18), Ui.dp(c, 16))
        }
        card.addView(Ui.label(c, rv.title))
        card.addView(Ui.text(c, rv.text, 16f).apply { typeface = Ui.bold; setTextColor(Ui.color(c, R.color.indigo_ink)); setLineSpacing(0f, 1.2f) }, Ui.lp(c, 6))
        card.addView(Ui.text(c, "Ce n'est qu'une proposition : vous pouvez donner plus de liberté, récompenser autrement (une sortie, choisir le film du samedi…), resserrer, ou tout garder.", 13f, muted = true), Ui.lp(c, 6))
        val btns = LinearLayout(c)
        // Revoir : la table de mixage ; valider le contrat repousse le prochain bilan
        btns.addView(Ui.button(c, "Revoir le contrat", primary = true) { openContract(p, true) }, LinearLayout.LayoutParams(0, Ui.dp(c, 50), 1.3f).apply { marginEnd = Ui.dp(c, 4) })
        btns.addView(Ui.button(c, "Garder tel quel") {
            editProfile(p.id, "Code parent pour garder le contrat.") { _, q -> q.contract?.let { fr.paul.telecommande.shared.ContractWizard.postpone(it, System.currentTimeMillis()) } }
        }, LinearLayout.LayoutParams(0, Ui.dp(c, 50), 1f).apply { marginStart = Ui.dp(c, 4) })
        card.addView(btns, Ui.lp(c, 14))
        return card
    }

    /** Motif choisi pour le prochain bonus (écran Activité). */
    private var bonusReason = fr.paul.telecommande.shared.ContractWizard.REASONS.first()

    /** « Accorder un bonus » : un motif, puis le bonus prévu par le contrat ; gardé pour les bilans. */
    private fun bonusCard(p: fr.paul.telecommande.shared.Profile): android.view.View {
        val c = this
        val k = p.contract!!
        val card = Ui.card(c)
        card.addView(Ui.label(c, "Accorder un bonus à ${p.name}"))
        val reasons = (fr.paul.telecommande.shared.ContractWizard.REASONS + listOf(bonusReason)).distinct()
        val wrap = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        var line = LinearLayout(c)
        reasons.forEachIndexed { i, r ->
            if (i % 2 == 0 && i > 0) { wrap.addView(line, Ui.lp(c, 8)); line = LinearLayout(c) }
            line.addView(reasonChip(r, r == bonusReason) { bonusReason = r; render() }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i % 2 == 0) marginEnd = Ui.dp(c, 4) else marginStart = Ui.dp(c, 4) })
        }
        if (reasons.size % 2 == 1) line.addView(reasonChip("Autre motif…", false) { askReason() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(c, 4) })
        wrap.addView(line, Ui.lp(c, 8))
        if (reasons.size % 2 == 0) wrap.addView(reasonChip("Autre motif…", false) { askReason() }, Ui.lp(c, 8))
        card.addView(wrap, Ui.lp(c, 4))
        val minutes = k.bonusMinutes()
        if (minutes > 0) {
            card.addView(Ui.button(c, "+ $minutes min pour « $bonusReason »", primary = true) { grantBonus(p, minutes, bonusReason) }, Ui.lp(c, 14))
        } else {
            card.addView(Ui.text(c, "Votre contrat ne prévoit pas de bonus de temps.", 13.5f, muted = true), Ui.lp(c, 12))
            card.addView(Ui.button(c, "Accorder quand même 15 min") { grantBonus(p, 15, bonusReason) }, Ui.lp(c, 8))
        }
        card.addView(Ui.text(c, "Le bonus s'ajoute au ${ecran.temps} du jour. Pensez aussi aux récompenses sans écran : une sortie, choisir le film du samedi…", 12.5f, muted = true), Ui.lp(c, 10))
        return card
    }

    private fun reasonChip(label: String, on: Boolean, action: () -> Unit) = android.widget.TextView(this).apply {
        val c = this@BoxDashboardActivity
        text = label; textSize = 14f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER
        typeface = if (on) Ui.bold else Ui.medium
        setTextColor(Ui.color(c, if (on) R.color.indigo_ink else R.color.ink))
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = Ui.dp(c, 16).toFloat(); setColor(Ui.color(c, if (on) R.color.indigo_soft else R.color.tile))
            if (on) setStroke(Ui.dp(c, 2), Ui.color(c, R.color.accent))
        }
        minHeight = Ui.dp(c, 46); setPadding(Ui.dp(c, 10), 0, Ui.dp(c, 10), 0)
        contentDescription = label + if (on) ", choisi" else ""
        isClickable = true; isFocusable = true; setOnClickListener { action() }
    }

    private fun askReason() {
        val input = android.widget.EditText(this).apply { hint = "Ex. : bonne note, rangé sa chambre"; maxLines = 1; filters = arrayOf(android.text.InputFilter.LengthFilter(40)) }
        val box = LinearLayout(this).apply { val p = Ui.dp(this@BoxDashboardActivity, 20); setPadding(p, Ui.dp(this@BoxDashboardActivity, 8), p, 0); addView(input, LinearLayout.LayoutParams(-1, -2)) }
        AlertDialog.Builder(this).setTitle("Motif du bonus").setView(box)
            .setPositiveButton("OK") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let { bonusReason = it.replaceFirstChar { ch -> ch.uppercase() }; render() } }
            .setNegativeButton("Annuler", null).show()
    }

    private fun grantBonus(p: fr.paul.telecommande.shared.Profile, minutes: Int, reason: String) {
        if (!unlocked) { Ui.requirePin(this, "Code parent pour accorder un bonus.") { unlocked = true; grantBonus(p, minutes, reason) }; return }
        lifecycleScope.launch {
            runCatching { BoxClient.of(this@BoxDashboardActivity, device).call("bonus", JSONObject().put("pkg", "*").put("minutes", minutes)) }
                .onSuccess {
                    Ui.toast(this@BoxDashboardActivity, "+$minutes min pour ${p.name} : « $reason »")
                    // Gardé dans le contrat pour les bilans (« 6 bonus devoirs en 2 mois »)
                    editProfile(p.id, "") { _, q -> q.contract?.bonuses?.add(fr.paul.telecommande.shared.ContractBonus(System.currentTimeMillis(), minutes, reason)) }
                }
                .onFailure { Ui.toast(this@BoxDashboardActivity, "${ecran.nom} injoignable : réessayez dans un instant") }
            load()
        }
    }
}
