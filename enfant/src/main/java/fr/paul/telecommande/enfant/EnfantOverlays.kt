package fr.paul.telecommande.enfant

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import fr.paul.telecommande.enfant.EnfantUi.Style
import fr.paul.telecommande.shared.Profile
import org.json.JSONObject

/**
 * Fenêtres affichées par-dessus les applis sur le téléphone ou la tablette de l'enfant (fenêtres d'accessibilité :
 * aucune autorisation de plus). Écrans tactiles, grands boutons, style Aurora.
 *
 * Une fenêtre déjà affichée est remplie de nouveau au lieu d'être refermée puis rouverte : fermer et rouvrir une fenêtre
 * aussitôt a fait planter l'appli de la TV (EGL_BAD_CONTEXT dans le moteur graphique, vu au banc le 28/11/2026).
 */
class EnfantOverlays(private val ctx: Context) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private fun ui(block: () -> Unit) { main.post(block) }
    private fun dp(v: Int) = EnfantUi.dp(ctx, v)

    /** Une fenêtre plein écran, remplie à nouveau à chaque affichage (jamais refermée puis rouverte d'affilée). */
    private inner class Page(val name: String) {
        var root: FrameLayout? = null
        val visible get() = root != null

        fun show(focusable: Boolean = true, onBack: (() -> Unit)? = null, content: (FrameLayout) -> View) {
            val r = root ?: FrameLayout(ctx).also { f ->
                f.setBackgroundColor(EnfantUi.BG)
                f.isFocusable = true; f.isFocusableInTouchMode = true
                val p = WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.OPAQUE)
                val ok = runCatching { wm.addView(f, p) }.isSuccess
                EnfantLog.log("FENÊTRE", "Affichée : $name" + if (ok) "" else " (refusée par Android)")
                if (!ok) return
                root = f
            }
            r.removeAllViews()
            r.setOnKeyListener { _, code, e ->
                if (code == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP && onBack != null) { onBack(); true } else code == KeyEvent.KEYCODE_BACK
            }
            r.addView(content(r), FrameLayout.LayoutParams(-1, -1))
        }

        fun close() {
            val r = root ?: return
            root = null
            runCatching { wm.removeView(r) }
            EnfantLog.log("FENÊTRE", "Fermée : $name")
        }
    }

    /** Colonne centrée qui défile sur les petits écrans (et reste lisible en paysage sur une tablette). */
    private fun column(gravity: Int = Gravity.CENTER_HORIZONTAL, build: LinearLayout.() -> Unit): View {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; this.gravity = gravity
            setPadding(dp(24), dp(56), dp(24), dp(32))
            build()
        }
        return ScrollView(ctx).apply {
            isFillViewport = true
            addView(FrameLayout(ctx).apply {
                addView(col, FrameLayout.LayoutParams(minOf(dp(480), ctx.resources.displayMetrics.widthPixels), -2, Gravity.CENTER_HORIZONTAL))
            }, ViewGroup.LayoutParams(-1, -2))
        }
    }

    /**
     * Bouton choisi d'office au clavier (tablette avec clavier, télécommande, Switch Access) : pris dès la première
     * touche, sans changer le toucher (un seul appui suffit toujours).
     */
    private fun View.defaultFocus() {
        if (android.os.Build.VERSION.SDK_INT >= 26) isFocusedByDefault = true
        post { requestFocus() }
    }

    private fun LinearLayout.add(v: View, top: Int = 0, width: Int = -1) =
        addView(v, LinearLayout.LayoutParams(width, -2).apply { topMargin = dp(top) })

    // ---------- Temps écoulé ----------

    private val block = Page("écran de blocage")
    val blockVisible get() = block.visible

    /**
     * L'écran « Temps écoulé » (ou appli bloquée, extinction du soir). [onRequest] : demander du temps au parent ;
     * [onParentCode] : le parent tape son code sur place ; [onCall] : ouvrir l'appli Téléphone.
     */
    fun showBlock(title: String, reason: String, canRequest: Boolean, requestMinutes: Int, pending: Boolean,
                  onParentCode: (() -> Unit)?, onCall: (() -> Unit)?, onDone: () -> Unit, onRequest: () -> Unit) = ui {
        block.show(onBack = { hideBlockNow(); onDone() }) {
            column {
                add(EnfantUi.badge(ctx, "⏳").apply { layoutParams = LinearLayout.LayoutParams(dp(88), dp(88)) }, width = dp(88))
                add(EnfantUi.title(ctx, title, 26f, center = true), 24)
                add(EnfantUi.body(ctx, reason, 16f, center = true), 10)
                val card = EnfantUi.card(ctx)
                var first: View? = null
                if (canRequest) {
                    val b = if (pending) EnfantUi.button(ctx, "Demande envoyée, en attente…", Style.SOFT) {}.apply { isEnabled = false }
                        else EnfantUi.button(ctx, "Demander $requestMinutes min de plus", Style.PRIMARY) { onRequest() }
                    card.addView(b, LinearLayout.LayoutParams(-1, -2))
                    card.addView(EnfantUi.body(ctx, if (pending) "Tes parents ont reçu ta demande sur leur téléphone." else "Tes parents reçoivent ta demande sur leur téléphone.", 13f, center = true),
                        LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(4) })
                    if (!pending) first = b
                }
                if (onParentCode != null) {
                    val p = EnfantUi.button(ctx, "🔓  Code parent : continuer", Style.NIGHT) { onParentCode() }
                    card.addView(p, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                    if (first == null) first = p
                }
                val ok = EnfantUi.button(ctx, "J'ai compris", Style.SOFT) { hideBlockNow(); onDone() }
                card.addView(ok, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                if (first == null) first = ok
                add(card, 26)
                if (onCall != null) add(EnfantUi.button(ctx, "📞  Appeler un parent", Style.TEXT) { onCall() }, 18)
                add(EnfantUi.body(ctx, "Appeler, les SMS et le réveil restent toujours possibles.", 13f, center = true), 6)
                first?.defaultFocus()
            }
        }
    }

    private fun hideBlockNow() = block.close()
    fun hideBlock() = ui { block.close() }

    // ---------- Code parent ----------

    private val pin = Page("pavé du code parent")
    val pinVisible get() = pin.visible

    /** Appelés à l'affichage / la fermeture du pavé : le téléphone du parent peut valider à distance. */
    var onPinRequest: ((id: String, title: String) -> Unit)? = null
    var onPinClosed: ((id: String) -> Unit)? = null
    @Volatile private var pinId: String? = null
    @Volatile private var pinTitle = ""
    // État lu par le banc de test (commande pin_pending) : chiffres tapés (jamais les chiffres eux-mêmes), refus.
    @Volatile private var pinEntered = 0
    @Volatile private var pinRefusedCount = 0
    @Volatile private var pinRefusedShown = false
    @Volatile private var pinMessage = ""
    private var pinRefused: ((String) -> Unit)? = null

    private class Approval(val expiry: Long, val title: String, val action: () -> Unit)
    private val approvals = LinkedHashMap<String, Approval>()
    @Volatile var lastApproveInfo = ""

    /** Demande de code affichée en ce moment (id, titre), pour un téléphone qui se (re)connecte. */
    val pendingPin: Pair<String, String>? get() { val id = pinId; return if (id != null && pin.visible) id to pinTitle else null }

    fun pinPadState(): JSONObject? = if (!pin.visible) null else JSONObject().put("entered", pinEntered)
        .put("refusedCount", pinRefusedCount).put("refusedShown", pinRefusedShown).put("message", pinMessage).put("title", pinTitle)

    /**
     * Validation depuis le téléphone du parent (empreinte ou code sur le téléphone) : la demande exacte,
     * sinon le pavé affiché s'il porte le même titre, sinon la dernière demande encore valable de ce titre.
     */
    fun approvePin(id: String, title: String): Boolean {
        val shownId = pinId; val shownTitle = pinTitle; val shown = pin.visible
        val action = synchronized(approvals) {
            val now = SystemClock.elapsedRealtime()
            approvals.entries.removeAll { it.value.expiry < now }
            val a = approvals.remove(id)
                ?: (if (shown && shownId != null && (title.isBlank() || title == shownTitle)) approvals.remove(shownId) else null)
                ?: approvals.entries.lastOrNull { title.isNotBlank() && it.value.title == title }?.let { approvals.remove(it.key) }
            lastApproveInfo = "reçu=$id « $title » · affiché=${if (shown) "$shownId « $shownTitle »" else "aucun"} → " + if (a != null) "accepté" else "refusé"
            a?.action
        } ?: return false
        ui { action() }
        return true
    }

    private fun forgetApproval(id: String) = synchronized(approvals) { approvals.remove(id) }

    /**
     * Ferme le pavé s'il porte l'un de ces titres (sans rien déclencher : ni retour, ni accueil). Sert quand l'écran qu'il
     * protégeait n'est plus là : le pavé « Paramètres protégés » restait sinon par-dessus l'appli suivante et cachait
     * « Qui utilise la tablette ? » (veille de nuit du 30/11/2026, Android 15 et 17).
     */
    fun closePinIfTitled(titles: Set<String>) = ui {
        val id = pinId ?: return@ui
        if (!pin.visible || pinTitle !in titles) return@ui
        forgetApproval(id); pin.close(); pinId = null; pinRefused = null; onPinClosed?.invoke(id)
    }

    /** [check] renvoie null si le code est bon, sinon le message (code faux, pause en cours…). */
    fun showPinPad(title: String, check: (String) -> String?, onSuccess: () -> Unit, onCancel: () -> Unit) = ui {
        pinId?.let { old -> onPinClosed?.invoke(old) }
        val id = java.util.UUID.randomUUID().toString().take(12)
        val entered = StringBuilder()
        fun close() { if (pinId == id) { pin.close(); pinId = null; pinRefused = null; onPinClosed?.invoke(id) } }
        pinId = id; pinTitle = title; pinEntered = 0; pinRefusedCount = 0; pinRefusedShown = false
        val hint = "Validez sur le téléphone du parent (empreinte ou code), ou tapez le code ici."
        pinMessage = hint
        synchronized(approvals) {
            approvals[id] = Approval(SystemClock.elapsedRealtime() + 10 * 60_000L, title) { close(); onSuccess() }
            while (approvals.size > 10) approvals.remove(approvals.keys.first())
        }
        pin.show(onBack = { forgetApproval(id); close(); onCancel() }) { root ->
            val dots = EnfantUi.title(ctx, "○ ○ ○ ○", 30f, EnfantUi.ACCENT, center = true).apply { letterSpacing = 0.3f }
            val msg = EnfantUi.body(ctx, hint, 14f, center = true)
            val refused = TextView(ctx).apply {
                text = "✕  Code refusé"; textSize = 16f; setTextColor(Color.WHITE); typeface = EnfantUi.medium; gravity = Gravity.CENTER
                background = EnfantUi.round(ctx, EnfantUi.DANGER, 14); setPadding(dp(16), dp(8), dp(16), dp(8)); visibility = View.GONE
            }
            fun refresh() { dots.text = "●".repeat(entered.length).ifEmpty { "○ ○ ○ ○" }; if (pinId == id) pinEntered = entered.length }
            val restore = Runnable { if (pinId == id) { refused.visibility = View.GONE; pinRefusedShown = false; dots.setTextColor(EnfantUi.ACCENT); refresh() } }
            fun showRefused(text: String) {
                entered.clear(); refused.visibility = View.VISIBLE
                msg.text = text; msg.setTextColor(EnfantUi.DANGER)
                if (pinId == id) { pinRefusedCount++; pinRefusedShown = true; pinMessage = text; pinEntered = 0 }
                dots.setTextColor(EnfantUi.DANGER); dots.text = "✕ ✕ ✕ ✕"
                android.animation.ObjectAnimator.ofFloat(dots, "translationX", 0f, -18f, 18f, -12f, 12f, 0f).setDuration(420).start()
                main.removeCallbacks(restore); main.postDelayed(restore, 2500)
            }
            pinRefused = { t -> showRefused(t) }
            fun validate() {
                val error = check(entered.toString())
                if (error == null) { forgetApproval(id); close(); onSuccess() } else { showRefused(error); refresh() }
            }
            fun type(k: String) {
                if (entered.length < 8) entered.append(k)
                if (refused.visibility == View.VISIBLE) { main.removeCallbacks(restore); refused.visibility = View.GONE; pinRefusedShown = false; dots.setTextColor(EnfantUi.ACCENT) }
                refresh()
            }
            // Chiffres d'un clavier (ou du banc de test), Entrée = valider, Retour = annuler
            val keys = View.OnKeyListener { _, code, e ->
                val digit = code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 || code in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9
                val enter = code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
                if (code != KeyEvent.KEYCODE_BACK && !digit && !enter && code != KeyEvent.KEYCODE_DEL) return@OnKeyListener false
                if (e.action != KeyEvent.ACTION_UP) return@OnKeyListener true
                when {
                    code == KeyEvent.KEYCODE_BACK -> { forgetApproval(id); close(); onCancel() }
                    enter -> validate()
                    code == KeyEvent.KEYCODE_DEL -> { if (entered.isNotEmpty()) entered.setLength(entered.length - 1); refresh() }
                    else -> type(((if (code >= KeyEvent.KEYCODE_NUMPAD_0) code - KeyEvent.KEYCODE_NUMPAD_0 else code - KeyEvent.KEYCODE_0)).toString())
                }
                true
            }
            root.setOnKeyListener(keys)
            val grid = GridLayout(ctx).apply { columnCount = 3 }
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "OK").forEach { k ->
                val b = EnfantUi.button(ctx, k, if (k == "OK") Style.PRIMARY else Style.SOFT) {
                    when (k) { "⌫" -> { if (entered.isNotEmpty()) entered.setLength(entered.length - 1); refresh() }; "OK" -> validate(); else -> type(k) }
                }.apply { textSize = if (k == "OK") 16f else 22f; setOnKeyListener(keys) }
                grid.addView(b, GridLayout.LayoutParams().apply { width = dp(88); height = dp(64); setMargins(dp(6), dp(6), dp(6), dp(6)) })
            }
            val cancel = EnfantUi.button(ctx, "Annuler", Style.TEXT) { forgetApproval(id); close(); onCancel() }.apply { setOnKeyListener(keys) }
            column {
                add(EnfantUi.badge(ctx, "🔒", 72, gradientBg = false), width = dp(72))
                add(EnfantUi.title(ctx, title, 22f, center = true), 18)
                add(refused, 12, -2)
                add(dots, 10)
                add(msg, 4)
                add(grid, 18, -2)
                add(cancel, 8, -2)
                post { root.requestFocus() }
            }
        }
        onPinRequest?.invoke(id, title)
    }

    /** « Code refusé » sur le pavé ouvert (code faux tapé sur le téléphone du parent…). [id] vide = le pavé affiché. */
    fun pinRefusedElsewhere(id: String, message: String): Boolean {
        val shown = pinId ?: return false
        if (id.isNotBlank() && id != shown) return false
        ui { if (pinId == shown) pinRefused?.invoke(message) }
        return true
    }

    // ---------- Code d'appairage ----------

    private var code: View? = null
    private var codeText: TextView? = null
    @Volatile var pairingVisible = false; private set
    private val hideCode = Runnable { removeCode() }

    /** Carte du code d'appairage, au milieu de l'écran (ne prend pas les touches). Déjà affichée : le code est remplacé. */
    fun showPairingCode(text: String, durationMs: Long) = ui {
        val shown = text.chunked(3).joinToString(" ")
        codeText?.let { it.text = shown } ?: run {
            val c = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                background = EnfantUi.round(ctx, EnfantUi.NIGHT, 28); setPadding(dp(24), dp(24), dp(24), dp(22))
            }
            c.addView(EnfantUi.label(ctx, "Relier le téléphone du parent", EnfantUi.NIGHT_SOFT))
            val t = EnfantUi.title(ctx, shown, 52f, Color.WHITE, center = true).apply { letterSpacing = 0.08f }
            c.addView(t, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
            c.addView(EnfantUi.body(ctx, "Tapez ce code dans l'appli Contrat parental du téléphone du parent. Ne le donnez à personne d'autre.", 14f, EnfantUi.NIGHT_SOFT, center = true),
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            c.addView(TextView(ctx).apply { this.text = "Valable 2 minutes"; textSize = 13f; setTextColor(EnfantUi.MINT); typeface = EnfantUi.medium },
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })
            val w = minOf(dp(420), ctx.resources.displayMetrics.widthPixels - dp(32))
            val p = WindowManager.LayoutParams(w, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply { gravity = Gravity.CENTER }
            if (runCatching { wm.addView(c, p) }.isSuccess) { code = c; codeText = t; pairingVisible = true; EnfantLog.log("FENÊTRE", "Affichée : code d'appairage") }
        }
        main.removeCallbacks(hideCode); main.postDelayed(hideCode, durationMs)
    }

    private fun removeCode() {
        main.removeCallbacks(hideCode)
        code?.let { runCatching { wm.removeView(it) }; EnfantLog.log("FENÊTRE", "Fermée : code d'appairage") }
        code = null; codeText = null; pairingVisible = false
    }

    fun hidePairingCode() = ui { removeCode() }

    // ---------- Bandeau et sablier (ne prennent pas les touches) ----------

    private fun smallParams(gravity: Int) = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT).apply { this.gravity = gravity; y = dp(40) }

    private fun pill(text: String, urgent: Boolean) = TextView(ctx).apply {
        this.text = text; textSize = 15f; typeface = EnfantUi.medium
        setTextColor(if (urgent) Color.WHITE else EnfantUi.INK)
        background = if (urgent) EnfantUi.gradient(ctx) else EnfantUi.round(ctx, EnfantUi.SURFACE, 999)
        elevation = dp(6).toFloat(); setPadding(dp(18), dp(10), dp(18), dp(10))
    }

    private var banner: TextView? = null
    private val hideBanner = Runnable { banner?.let { runCatching { wm.removeView(it) } }; banner = null }

    fun showBanner(message: String) = ui {
        banner?.let { it.text = message } ?: pill(message, urgent = true).also { v ->
            val p = smallParams(Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { y = dp(56) }
            if (runCatching { wm.addView(v, p) }.isSuccess) banner = v
        }
        main.removeCallbacks(hideBanner); main.postDelayed(hideBanner, 7_000)
    }

    private var timer: TextView? = null
    val timerVisible get() = timer != null

    fun showTimer(text: String, urgent: Boolean) = ui {
        val t = timer
        if (t != null) {
            t.text = text
            t.background = if (urgent) EnfantUi.gradient(ctx) else EnfantUi.round(ctx, EnfantUi.SURFACE, 999)
            t.setTextColor(if (urgent) Color.WHITE else EnfantUi.INK)
        } else pill(text, urgent).also { v ->
            val p = smallParams(Gravity.TOP or Gravity.END).apply { x = dp(12); y = dp(12) }
            if (runCatching { wm.addView(v, p) }.isSuccess) timer = v
        }
    }

    fun hideTimer() = ui { timer?.let { runCatching { wm.removeView(it) } }; timer = null }

    // ---------- « Qui utilise la tablette ? » ----------

    private val who = Page("« Qui utilise la tablette ? »")
    val whoVisible get() = who.visible
    fun hideWho() = ui { who.close() }

    fun showWhoUses(profiles: List<Profile>, info: (Profile) -> String?, needsPin: (Profile) -> Boolean,
                    cancelable: Boolean, onPick: (Profile) -> Unit) = ui {
        who.show(onBack = if (cancelable) ({ who.close() }) else null) {
            column(Gravity.START) {
                add(EnfantUi.label(ctx, java.text.SimpleDateFormat("EEEE · HH:mm", java.util.Locale.FRANCE).format(java.util.Date())))
                // « la tablette » sur un grand écran, « le téléphone » sur un téléphone partagé
                add(EnfantUi.title(ctx, if (ctx.resources.configuration.smallestScreenWidthDp >= 600) "Qui utilise la tablette ?" else "Qui utilise le téléphone ?", 28f), 6)
                var first: View? = null
                profiles.forEach { p ->
                    val lock = needsPin(p)
                    val row = LinearLayout(ctx).apply {
                        gravity = Gravity.CENTER_VERTICAL; isClickable = true; isFocusable = true
                        background = android.graphics.drawable.StateListDrawable().apply {
                            addState(intArrayOf(android.R.attr.state_focused), EnfantUi.round(ctx, EnfantUi.SURFACE, 24).apply { setStroke(dp(3), EnfantUi.ACCENT) })
                            addState(intArrayOf(), EnfantUi.round(ctx, EnfantUi.SURFACE, 24))
                        }
                        setPadding(dp(16), dp(14), dp(16), dp(14))
                        addView(TextView(ctx).apply { text = p.emoji; textSize = 28f; gravity = Gravity.CENTER; background = EnfantUi.round(ctx, EnfantUi.INDIGO_SOFT, 18) },
                            LinearLayout.LayoutParams(dp(56), dp(56)))
                        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                        texts.addView(EnfantUi.heading(ctx, p.name, 19f))
                        texts.addView(EnfantUi.body(ctx, (if (lock) "🔒 " else "") + (info(p) ?: if (p.unlimited) "Sans limite · code parent" else "Règles de la maison"), 14f))
                        addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(14) })
                        setOnClickListener { who.close(); onPick(p) }
                    }
                    add(row, 14)
                    if (first == null) first = row
                }
                add(EnfantUi.body(ctx, "Chacun a son propre temps d'écran. Passer d'un enfant à l'autre demande le code parent.", 13f), 18)
                first?.defaultFocus()
            }
        }
    }

    // ---------- Message du parent, contrat, récompense ----------

    private val message = Page("message")
    val messageVisible get() = message.visible

    fun showMessage(emoji: String, title: String, body: String, onOk: () -> Unit) = ui {
        message.show(onBack = { message.close(); onOk() }) {
            column {
                add(TextView(ctx).apply { text = emoji; textSize = 56f; gravity = Gravity.CENTER })
                add(EnfantUi.title(ctx, title, 30f, center = true), 14)
                if (body.isNotBlank()) add(EnfantUi.body(ctx, body, 17f, center = true), 10)
                val ok = EnfantUi.button(ctx, "J'arrive !", Style.PRIMARY) { message.close(); onOk() }
                add(ok, 28)
                ok.defaultFocus()
            }
        }
    }

    private val contract = Page("contrat")
    val contractVisible get() = contract.visible

    /** « Voici ton contrat » : les règles en quelques lignes simples, puis « J'ai compris » ou « J'ai une question ». */
    fun showContract(name: String, lines: List<Pair<String, String>>, onOk: () -> Unit, onQuestion: () -> Unit) = ui {
        contract.show(onBack = { contract.close() }) {
            column(Gravity.START) {
                add(EnfantUi.label(ctx, "Mon contrat"))
                add(EnfantUi.title(ctx, "Voici ton contrat, $name", 26f), 6)
                add(EnfantUi.body(ctx, "Tes parents ont choisi ces règles. Si tu n'es pas d'accord, parle-en avec eux.", 15f), 8)
                val card = EnfantUi.card(ctx)
                lines.forEachIndexed { i, (t, sub) ->
                    card.addView(EnfantUi.heading(ctx, t, 16f), LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = dp(14) })
                    if (sub.isNotBlank()) card.addView(EnfantUi.body(ctx, sub, 14f))
                }
                add(card, 18)
                val ok = EnfantUi.button(ctx, "J'ai compris", Style.PRIMARY) { contract.close(); onOk() }
                add(ok, 22)
                add(EnfantUi.button(ctx, "J'ai une question", Style.SOFT) { contract.close(); onQuestion() }, 10)
                ok.defaultFocus()
            }
        }
    }

    fun showReward(title: String, sub: String) = ui {
        val c = EnfantUi.card(ctx, 28, 22).apply { gravity = Gravity.CENTER_HORIZONTAL; elevation = dp(8).toFloat() }
        c.addView(TextView(ctx).apply { text = "🎉"; textSize = 48f; gravity = Gravity.CENTER })
        c.addView(EnfantUi.title(ctx, title, 24f, center = true), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        if (sub.isNotBlank()) c.addView(EnfantUi.body(ctx, sub, 15f, center = true), LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        val p = smallParams(Gravity.CENTER).apply { y = 0 }
        if (runCatching { wm.addView(c, p) }.isSuccess) main.postDelayed({ runCatching { wm.removeView(c) } }, 6_000)
    }

    /** État des fenêtres, pour le téléphone du parent et le banc de test. */
    fun state(): JSONObject = JSONObject().put("block", blockVisible).put("pin", pinVisible).put("who", whoVisible)
        .put("pairing", pairingVisible).put("message", messageVisible).put("contract", contractVisible).put("timer", timerVisible)

    /** Un appel sonne (ou l'enfant appelle, écrit un SMS, coupe son réveil) : les fenêtres qui couvrent l'écran s'effacent. */
    fun yieldToCalls() = ui {
        listOf(block, who, message, contract).forEach { it.close() }
        pinId?.let { id -> pin.close(); pinId = null; pinRefused = null; onPinClosed?.invoke(id) }
    }

    fun hideAll() = ui {
        listOf(block, pin, who, message, contract).forEach { it.close() }
        removeCode(); hideBanner.run(); timer?.let { runCatching { wm.removeView(it) } }; timer = null
    }
}
