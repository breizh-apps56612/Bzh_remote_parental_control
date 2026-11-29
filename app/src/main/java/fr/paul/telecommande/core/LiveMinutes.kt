package fr.paul.telecommande.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import fr.paul.telecommande.R
import fr.paul.telecommande.shared.FamilySync
import fr.paul.telecommande.shared.LiveSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/**
 * Le temps d'écran en direct, côté téléphone du parent : chaque écran protégé (TV, appareils des enfants) pousse un
 * événement « minutes » sur le lien ouvert ([BoxLink]) ; on garde le dernier de chacun, on en tire une ligne par enfant
 * (carte « En direct » de l'accueil, notification permanente) et on prévient le parent au bon moment.
 */
object LiveMinutes {
    private const val PREFS = "direct"
    private const val CHANNEL = "direct"
    private const val ALERT_ID = 7_950

    private val _reports = MutableStateFlow<Map<String, LiveSummary.Report>>(emptyMap())
    /** Dernier événement reçu de chaque écran (id de l'appareil → événement). */
    val reports: StateFlow<Map<String, LiveSummary.Report>> = _reports

    /** Dernier état de chaque enfant (pour repérer un bonus) et dernière alerte répétable donnée. */
    private val lastChild = HashMap<String, LiveSummary.Child>()
    private val lastRepeat = HashMap<String, Long>()

    // ---------- Réglages ----------

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    /** Notification permanente « Léo 42 min sur 1 h » : activée par défaut (décision du 29/11/2026). */
    fun notifEnabled(c: Context) = prefs(c).getBoolean("notif", true)
    fun setNotifEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean("notif", on).apply()

    /** Alertes : plus que 10 min et limite atteinte actives au départ ; bonus et couvre-feu à activer. */
    fun alertEnabled(c: Context, a: LiveSummary.Alert) = prefs(c).getBoolean("a_" + a.name, a == LiveSummary.Alert.SOON || a == LiveSummary.Alert.LIMIT)
    fun setAlertEnabled(c: Context, a: LiveSummary.Alert, on: Boolean) = prefs(c).edit().putBoolean("a_" + a.name, on).apply()

    // ---------- Réception ----------

    fun receive(ctx: Context, d: Device, ev: JSONObject) {
        val now = System.currentTimeMillis()
        _reports.update { it + (d.id to LiveSummary.Report(d.name, ev, now)) }
        runCatching { check(ctx.applicationContext, now) }.onFailure { DiagLog.log("DIRECT", "Alerte non calculée : ${it.message}") }
    }

    /** Écran retiré : ses minutes ne comptent plus. */
    fun forget(id: String) = _reports.update { it - id }

    /** Enfants connus du téléphone (règles de chaque écran), id → nom, emoji. */
    fun kids(ctx: Context): Map<String, Pair<String, String>> {
        val ps = ParentalStore(ctx)
        val out = LinkedHashMap<String, Pair<String, String>>()
        DeviceStore(ctx).all().filter { it.hasBoxApp }.forEach { d ->
            ps.boxRules(d.id).profiles.filter { !it.unlimited && it.id.isNotBlank() }.forEach { p -> out.putIfAbsent(p.id, p.name to p.emoji) }
        }
        return out
    }

    fun children(ctx: Context, now: Long = System.currentTimeMillis()): List<LiveSummary.Child> =
        LiveSummary.children(_reports.value.values.toList(), kids(ctx), now)

    /** Ligne de la notification permanente, ou null si aucun enfant n'est connu. */
    fun line(ctx: Context): String? = children(ctx).takeIf { it.isNotEmpty() }?.let { LiveSummary.line(it) }

    // ---------- Alertes ----------

    private fun check(ctx: Context, now: Long) {
        val day = FamilySync.dayKey(now)
        val p = prefs(ctx)
        val minute = java.util.Calendar.getInstance().let { it.get(java.util.Calendar.HOUR_OF_DAY) * 60 + it.get(java.util.Calendar.MINUTE) }
        children(ctx, now).forEach { c ->
            val already = LiveSummary.Alert.values().filter { p.getBoolean("f|$day|${c.id}|${it.name}", false) }.toSet()
            val before = lastChild[c.id]?.takeIf { FamilySync.dayKey(it.seenAt) == day }
            lastChild[c.id] = c
            LiveSummary.alerts(before, c, already, inCurfew(ctx, c, minute)).forEach { a ->
                if (!alertEnabled(ctx, a)) return@forEach
                if (a == LiveSummary.Alert.SOON || a == LiveSummary.Alert.LIMIT) p.edit().putBoolean("f|$day|${c.id}|${a.name}", true).apply()
                else {
                    // Bonus et couvre-feu : au plus toutes les 30 min pour un même enfant
                    val k = "${c.id}|${a.name}"
                    if (now - (lastRepeat[k] ?: 0L) < 30 * 60_000L) return@forEach
                    lastRepeat[k] = now
                }
                notify(ctx, c, a)
            }
        }
    }

    /** L'enfant regarde un écran pendant son extinction du soir (règles de cet écran). */
    private fun inCurfew(ctx: Context, c: LiveSummary.Child, minute: Int): Boolean {
        val dev = c.device ?: return false
        val d = DeviceStore(ctx).all().firstOrNull { it.name == dev && it.hasBoxApp } ?: return false
        val all = ParentalStore(ctx).boxRules(d.id)
        if (!all.enabled) return false
        val r = all.forProfile(all.profiles.firstOrNull { it.id == c.id } ?: return false)
        if (!r.enabled || !r.bedtimeEnabled || r.bedtimeStart == r.bedtimeEnd) return false
        return if (r.bedtimeStart < r.bedtimeEnd) minute in r.bedtimeStart until r.bedtimeEnd else minute >= r.bedtimeStart || minute < r.bedtimeEnd
    }

    private fun notify(ctx: Context, c: LiveSummary.Child, a: LiveSummary.Alert) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Temps d'écran en direct", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Plus que 10 min, limite atteinte, bonus, couvre-feu"
            })
        val where = c.device?.let { " sur $it" } ?: ""
        val (title, text) = when (a) {
            LiveSummary.Alert.SOON -> "Plus que ${LiveSummary.fmt(c.leftMs ?: 0)} pour ${c.name}" to
                "${c.emoji} ${c.name} a utilisé ${LiveSummary.fmt(c.usedMs)}$where" + (c.allowedMs?.let { " sur ${LiveSummary.fmt(it)} aujourd'hui." } ?: ".")
            LiveSummary.Alert.LIMIT -> "Temps écoulé pour ${c.name}" to "${c.emoji} ${c.name} a utilisé tout son temps d'aujourd'hui (${LiveSummary.fmt(c.usedMs)})."
            LiveSummary.Alert.BONUS -> "Bonus pour ${c.name}" to "${c.emoji} Du temps en plus a été accordé$where : encore ${LiveSummary.fmt(c.leftMs ?: 0)}."
            LiveSummary.Alert.CURFEW -> "${c.name} est sur un écran pendant le couvre-feu" to "${c.emoji} ${c.name}$where" + (c.app?.let { " · $it" } ?: "") + "."
        }
        val open = PendingIntent.getActivity(ctx, ALERT_ID, Intent(ctx, fr.paul.telecommande.ui.MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        DiagLog.log("DIRECT", "Alerte $a pour ${c.name} : $title")
        runCatching {
            nm.notify(ALERT_ID + (c.id.hashCode() and 0xff) * 4 + a.ordinal, NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open).setAutoCancel(true).build())
        }
    }
}
