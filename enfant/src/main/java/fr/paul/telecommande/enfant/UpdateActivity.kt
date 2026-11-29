package fr.paul.telecommande.enfant

import android.app.Activity
import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import fr.paul.telecommande.enfant.EnfantUi.Style
import fr.paul.telecommande.shared.Updater
import kotlin.concurrent.thread

/**
 * Mise à jour de l'appli enfant : « Installer maintenant » / « Plus tard ». Proposée par la protection sur l'écran
 * d'accueil (jamais par-dessus une appli), ou depuis l'espace parent. L'APK vient du site, vérifié (SHA-256 et
 * même signature que l'appli installée) avant toute installation.
 */
class UpdateActivity : Activity() {
    companion object { const val EXTRA_FORCE = "force" }

    private lateinit var updater: Updater
    private lateinit var root: LinearLayout
    private val main = Handler(Looper.getMainLooper())
    private var release: Updater.Release? = null
    private var state = "checking"          // checking, none, ready, permission, downloading, installing, error
    private var progress = 0
    private var error = ""
    private fun dp(v: Int) = EnfantUi.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EnfantUi.init(this)
        updater = Updater(this, "enfant")
        root = EnfantUi.card(this, 24, 28).apply { gravity = Gravity.CENTER_HORIZONTAL }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(EnfantUi.BG)
            addView(root, FrameLayout.LayoutParams(minOf(dp(440), resources.displayMetrics.widthPixels - dp(32)), -2, Gravity.CENTER))
        })
        val force = intent.getBooleanExtra(EXTRA_FORCE, false)
        thread { val r = runCatching { updater.check(force) }.getOrNull(); main.post { release = r; state = if (r == null) "none" else "ready"; render() } }
        render()
    }

    override fun onResume() {
        super.onResume()
        if (state == "permission" && updater.canInstall()) startDownload()
    }

    private fun lp(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private fun render() {
        root.removeAllViews()
        root.addView(EnfantUi.badge(this, "↑", 72), LinearLayout.LayoutParams(dp(72), dp(72)))
        val r = release
        fun title(t: String) = root.addView(EnfantUi.title(this, t, 22f, center = true), lp(18))
        fun text(t: String, color: Int = EnfantUi.MUTED) = root.addView(EnfantUi.body(this, t, 15f, color, center = true), lp(8))
        when (state) {
            "checking" -> { title("Recherche de mise à jour…"); root.addView(ProgressBar(this), LinearLayout.LayoutParams(dp(44), dp(44)).apply { topMargin = dp(16) }) }
            "none" -> { title("Contrat parental Enfant est à jour"); text("Version ${versionName()}"); buttons(EnfantUi.button(this, "Fermer", Style.NIGHT) { finish() }) }
            "ready" -> {
                title("Mise à jour disponible")
                text("Version ${versionName()} → ${r?.versionName}")
                r?.notes?.takeIf { it.isNotBlank() }?.let { text(it) }
                text("Les réglages et la liaison avec le téléphone du parent sont conservés.")
                buttons(EnfantUi.button(this, "Installer maintenant", Style.PRIMARY) { startDownload() }, EnfantUi.button(this, "Plus tard", Style.SOFT) { finish() })
            }
            "permission" -> {
                title("Une autorisation est nécessaire (une seule fois)")
                text("Autorisez « Contrat parental Enfant » à installer ses mises à jour, puis revenez ici.")
                buttons(EnfantUi.button(this, "Ouvrir le réglage", Style.PRIMARY) { updater.openInstallPermission(this) }, EnfantUi.button(this, "Plus tard", Style.SOFT) { finish() })
            }
            "downloading" -> { title("Téléchargement… $progress %"); root.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; this.progress = this@UpdateActivity.progress }, lp(16)) }
            "installing" -> { title("Choisissez « Installer » dans la fenêtre d'Android"); text("L'appli redémarre ensuite toute seule avec la nouvelle version."); buttons(EnfantUi.button(this, "Fermer", Style.SOFT) { finish() }) }
            "error" -> { title("La mise à jour n'a pas pu se faire"); text(error, EnfantUi.DANGER); buttons(EnfantUi.button(this, "Réessayer", Style.PRIMARY) { startDownload() }, EnfantUi.button(this, "Fermer", Style.SOFT) { finish() }) }
        }
    }

    private fun buttons(vararg b: Button) = b.forEachIndexed { i, btn -> root.addView(btn, lp(if (i == 0) 22 else 8)) }

    private fun versionName() = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrDefault("?")

    private fun startDownload() {
        val r = release ?: return
        if (!updater.canInstall()) { state = "permission"; render(); updater.openInstallPermission(this); return }
        state = "downloading"; progress = 0; render()
        thread {
            runCatching {
                val f = updater.download(r) { p -> if (p != progress) { progress = p; main.post { if (state == "downloading") render() } } }
                main.post { state = "installing"; render() }
                EnfantService.instance?.allowSelfUpdate()
                updater.install(f)
            }.onFailure { e -> main.post { state = "error"; error = e.message ?: "Erreur inconnue"; render() } }
        }
    }
}

/** Administrateur de l'appareil (facultatif) : empêche la désinstallation directe de l'appli. */
class AdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "Le contrat parental de cet appareil ne fonctionnera plus. Le parent sera prévenu sur son téléphone."
}
