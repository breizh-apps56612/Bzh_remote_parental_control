package fr.paul.telecommande.ui

import android.app.NotificationManager
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import fr.paul.telecommande.core.BoxClient
import fr.paul.telecommande.core.BoxLink
import fr.paul.telecommande.core.DeviceStore
import fr.paul.telecommande.core.DiagLog
import fr.paul.telecommande.core.ParentalStore
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * La TV affiche le pavé du code parent : le parent valide ici, sur SON téléphone
 * (empreinte, visage, verrouillage du téléphone ou code parent tapé à l'abri des regards).
 * Rien n'est validé sans un geste du parent.
 */
class PinApproveActivity : AppCompatActivity() {
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) { finish(); return }
        val device = intent.getStringExtra("device")?.let { DeviceStore(this).get(it) } ?: run { finish(); return }
        val id = intent.getStringExtra("id") ?: run { finish(); return }
        val title = intent.getStringExtra("title").orEmpty()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(BoxLink.PIN_NOTIF)

        fun approve() {
            if (done) return; done = true
            lifecycleScope.launch {
                val r = runCatching { BoxClient.of(this@PinApproveActivity, device).call("pin_approve", JSONObject().put("id", id).put("title", title)) }
                val ok = r.getOrNull()?.optBoolean("ok") == true
                DiagLog.log("PARENTAL", "Validation à distance « $title » (demande $id) : ${if (ok) "acceptée" else r.exceptionOrNull()?.message ?: r.getOrNull()?.optString("error")}")
                val why = r.exceptionOrNull()
                Ui.toast(this@PinApproveActivity, when {
                    ok -> "Validé sur ${device.name} ✓"
                    why is fr.paul.telecommande.core.RemoteException -> why.message ?: "Refusé par ${device.words.la}"
                    else -> "${device.words.La} ne répond pas"
                })
                finish()
            }
        }

        // Code faux sur le téléphone : la TV affiche « Code refusé » (l'enfant voit que la demande n'est pas passée).
        // Envoi hors de l'écran (l'activité se ferme juste après) ; une ancienne appli Box ignore simplement la commande.
        val appCtx = applicationContext
        fun tellTvRefused() = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            val r = runCatching { BoxClient.of(appCtx, device).call("pin_failed", JSONObject().put("id", id)) }
            DiagLog.log("PARENTAL", "Code faux pour « $title » (demande $id) : ${if (r.isSuccess) "signalé à ${device.words.la}" else "${device.words.nom} injoignable"}")
        }
        fun withPin() = Ui.askPinCode(this, "${device.name} : $title", cancel = { if (!done) finish() }, wrong = { tellTvRefused() }) { approve() }

        val canBio = ParentAuth.available(this)

        lifecycleScope.launch {
            BoxLink.pinClosed.collect { closed -> if (closed == id && !done) { Ui.toast(this@PinApproveActivity, "Le pavé a été fermé ${device.words.sur}"); finish() } }
        }

        fun biometric() = ParentAuth.prompt(this, "Code parent pour ${device.name}", title, onOk = { approve() },
            onCode = { withPin() },
            onNewFingerprint = {
                Ui.askPinCode(this, "Une nouvelle empreinte a été ajoutée sur ce téléphone. Tapez le code parent une fois pour la confirmer.", cancel = { if (!done) finish() }) {
                    ParentAuth.reset(); approve()
                }
            })

        // Fenêtre claire : ce que demande la TV, un grand bouton principal, les autres choix en dessous
        val c = this
        var dialog: androidx.appcompat.app.AlertDialog? = null
        val box = android.widget.LinearLayout(c).apply {
            orientation = android.widget.LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
            val p = Ui.dp(c, 24); setPadding(p, Ui.dp(c, 28), p, Ui.dp(c, 16))
        }
        box.addView(Ui.badge(c, "🔒").apply { textSize = 26f }, android.widget.LinearLayout.LayoutParams(Ui.dp(c, 64), Ui.dp(c, 64)))
        box.addView(Ui.text(c, "${device.name} demande le code parent", 19f).apply {
            typeface = Ui.bold; gravity = android.view.Gravity.CENTER }, Ui.lp(c, 16))
        box.addView(Ui.text(c, "« $title »", 16f).apply { gravity = android.view.Gravity.CENTER }, Ui.lp(c, 8))
        box.addView(Ui.text(c, "Validez ici : l'enfant ne voit rien ${device.words.sur}.", 13.5f, muted = true).apply { gravity = android.view.Gravity.CENTER }, Ui.lp(c, 6))
        box.addView(Ui.button(c, if (canBio) "Valider avec l'empreinte" else "Taper le code parent", primary = true) {
            dialog?.setOnCancelListener(null); dialog?.dismiss(); if (canBio) biometric() else withPin()
        }, android.widget.LinearLayout.LayoutParams(-1, Ui.dp(c, 54)).apply { topMargin = Ui.dp(c, 22) })
        if (canBio && ParentalStore(this).hasPin) box.addView(Ui.button(c, "Taper le code") {
            dialog?.setOnCancelListener(null); dialog?.dismiss(); withPin()
        }, android.widget.LinearLayout.LayoutParams(-1, Ui.dp(c, 50)).apply { topMargin = Ui.dp(c, 10) })
        box.addView(Ui.text(c, "Refuser", 15f, muted = true).apply {
            gravity = android.view.Gravity.CENTER; setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 6)); minHeight = Ui.dp(c, 48)
            isClickable = true; isFocusable = true; setOnClickListener { dialog?.dismiss(); finish() }
        }, Ui.lp(c, 4))
        dialog = AlertDialog.Builder(this).setView(box).setOnCancelListener { finish() }.show()
    }
}
