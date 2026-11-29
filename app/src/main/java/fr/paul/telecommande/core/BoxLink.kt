package fr.paul.telecommande.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import fr.paul.telecommande.R
import fr.paul.telecommande.ui.StatsActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Liens permanents avec les applis Box appairées : réception des demandes de temps
 * (notification avec « +15 min » / « Refuser ») et de l'appli en cours.
 */
object BoxLink {
    private val jobs = HashMap<String, Job>()
    private val pollers = HashMap<String, Job>()
    /** Demandes de code déjà présentées au parent (pour ne pas les afficher deux fois). */
    private val shownPins = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private val _app = MutableStateFlow<Map<String, String>>(emptyMap())
    val app: StateFlow<Map<String, String>> = _app

    /** Tous les événements des box (id de l'appareil, événement) : clavier à ouvrir, diagnostic… */
    val events = kotlinx.coroutines.flow.MutableSharedFlow<Pair<String, JSONObject>>(extraBufferCapacity = 32)
    private val _profile = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Profil « Qui regarde ? » actif par box (emoji + prénom). */
    val profile: StateFlow<Map<String, String>> = _profile

    /** Pavé fermé sur la TV (code tapé, annulé) : la fenêtre de validation du téléphone se ferme. */
    val pinClosed = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)

    @Synchronized fun active() = jobs.values.any { it.isActive }

    @Synchronized
    fun sync(context: Context) {
        val ctx = context.applicationContext
        val boxes = DeviceStore(ctx).all().filter { it.hasBoxApp }
        val ids = boxes.map { it.id }.toSet()
        jobs.keys.filter { it !in ids }.forEach { jobs.remove(it)?.cancel(); LiveMinutes.forget(it) }
        pollers.keys.filter { it !in ids }.forEach { pollers.remove(it)?.cancel() }
        boxes.forEach { d -> if (pollers[d.id]?.isActive != true) pollers[d.id] = DriverHub.scope.launch { pollPin(ctx, d.id) } }
        // Appareil ajouté, retiré ou renommé : chaque appareil protégé reçoit la nouvelle liste de la famille
        boxes.forEach { d -> DriverHub.scope.launch { runCatching { syncFamily(ctx, d) } } }
        boxes.forEach { d ->
            if (jobs[d.id]?.isActive == true) return@forEach
            jobs[d.id] = DriverHub.scope.launch {
                var backoff = 5_000L
                var misses = 0
                val outage = fr.paul.telecommande.shared.OutageWatch()
                // Historique : récupéré toutes les 15 min tant que le lien vit (et à chaque ouverture du lien, plus bas)
                launch {
                    while (isActive) {
                        delay(15 * 60_000L)
                        DeviceStore(ctx).get(d.id)?.let { dev -> runCatching { HistoryStore.collect(ctx, dev) } }
                    }
                }
                while (isActive) {
                    val dev = DeviceStore(ctx).get(d.id) ?: break
                    if (!dev.hasBoxApp) break
                    try {
                        syncRules(ctx, dev)
                        syncFamily(ctx, dev)
                        syncChannel(ctx, dev)
                        launch { runCatching { HistoryStore.collect(ctx, dev) } }
                        withContext(Dispatchers.IO) {
                            val w = dev.words
                            DiagLog.log("BOX", "Lien avec ${dev.name} ouvert (alertes ${w.de})")
                            BoxClient.of(ctx, dev).subscribe { ev ->
                                if (outage.success()) notifyInfo(ctx, dev, "Protection de nouveau active sur ${dev.name}",
                                    "L'appli de protection répond de nouveau. La durée de la coupure s'affiche dans les alertes ${w.de}.", PROTECTION_NOTIF)
                                if (ev.optString("event") !in setOf("app", "field", "minutes")) DiagLog.log("BOX", "Événement ${dev.name} : ${ev.optString("event")} ${ev.optString("text", ev.optString("title"))}".trim())
                                backoff = 5_000L
                                when (ev.optString("event")) {
                                    "request" -> notifyRequest(ctx, dev, ev)
                                    "minutes" -> LiveMinutes.receive(ctx, dev, ev)
                                    "history_request" -> DriverHub.scope.launch { answerHistory(ctx, dev, ev) }
                                    "rules" -> {
                                        // Règles changées depuis un autre téléphone : copie locale mise à jour
                                        val v = ev.optLong("version"); val ps = ParentalStore(ctx)
                                        if (v > 0 && v != ps.boxRules(dev.id).version && v != ps.syncedVersion(dev.id)) DriverHub.scope.launch { pullRules(ctx, dev) }
                                    }
                                    "request_update" -> cancel(ctx, ev.optString("id"))
                                    "app" -> _app.update { it + (dev.id to ev.optString("pkg")) }
                                    "profile" -> _profile.update { it + (dev.id to (ev.optString("emoji") + " " + ev.optString("name")).trim()) }
                                    "diag" -> notifyDiag(ctx, dev, ev)
                                    "pin_request" -> notifyPin(ctx, dev, ev)
                                    "program_request" -> notifyProgram(ctx, dev, ev)
                                    "grace" -> notifyGrace(ctx, dev, ev)
                                    "pin_closed" -> {
                                    (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(PIN_NOTIF)
                                    pinClosed.tryEmit(ev.optString("id"))
                                }
                                    "message_seen" -> notifyInfo(ctx, dev, "Message vu ${w.sur}", "« ${ev.optString("title")} » : quelqu'un a répondu « J'arrive ! »", 7900)
                                    "parent_unlock" -> notifyInfo(ctx, dev, "Code parent utilisé ${w.sur}", "+${ev.optInt("minutes")} min sur ${ev.optString("label")}", 7901)
                                    "contract_seen" -> notifyInfo(ctx, dev, "Contrat lu ${w.sur}", "${ev.optString("name")} a lu son contrat et a appuyé sur « J'ai compris ».", 7902)
                                    "contract_question" -> notifyInfo(ctx, dev, "${ev.optString("name")} a une question sur son contrat", "Prenez un moment pour en parler ensemble.", 7903)
                                }
                                events.tryEmit(dev.id to ev)
                            }
                        }
                    } catch (e: Exception) {
                        DiagLog.log("BOX", "Lien avec ${dev.name} coupé : ${e.javaClass.simpleName} ${e.message ?: ""}")
                        if (e is java.net.SocketTimeoutException) backoff = 2_000L   // lien mort détecté : on revient vite
                        // TV allumée mais appli Box arrêtée (arrêt forcé, accessibilité coupée…) : le parent est prévenu
                        val refused = fr.paul.telecommande.shared.OutageWatch.isRefused(e)
                        if (refused) backoff = minOf(backoff, 15_000L)
                        // Écran muet à son adresse (TV, téléphone ou tablette d'un enfant) : il a peut-être changé d'adresse sur le Wi-Fi
                        if (!refused && ++misses % 3 == 0 && relocate(ctx, dev)) backoff = 1_000L
                        if (outage.failure(refused, System.currentTimeMillis())) {
                            DiagLog.log("BOX", "${dev.name} allumé(e) mais l'appli de protection ne répond plus depuis 2 min : alerte au parent")
                            notifyInfo(ctx, dev, "Protection coupée sur ${dev.name}", if (dev.isChildDevice)
                                "L'appareil est allumé mais Contrat parental Enfant ne répond plus : la protection a peut-être été désactivée " +
                                    "dans les réglages d'accessibilité. Ouvrez l'appli sur l'appareil et touchez « Activer la protection »."
                            else "La TV est allumée mais l'appli de la TV ne répond plus : elle a peut-être été arrêtée ou désactivée. " +
                                "Redémarrez la TV (débranchez-la 10 secondes) pour relancer la protection.", PROTECTION_NOTIF)
                        }
                    }
                    delay(backoff); backoff = minOf(backoff * 2, 120_000L)
                }
            }
        }
    }

    /** Règles reçues d'un autre téléphone (via la TV) : id de la box. Les écrans ouverts se rechargent. */
    val rulesUpdated = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)

    enum class SendResult { Sent, Conflict, Offline }

    /**
     * Plusieurs téléphones, une seule TV : la TV garde les règles de référence et les partage à chaque téléphone appairé ;
     * chaque téléphone en garde une copie locale (utilisable TV éteinte). Toute modification passe par ici :
     * [stage] l'enregistre sur ce téléphone, [push] l'envoie à la TV (ou plus tard, dès qu'elle répond).
     */
    fun stage(ctx: Context, d: Device, r: fr.paul.telecommande.shared.BoxRules) {
        val ps = ParentalStore(ctx)
        // Profils et horaires changés : datés, pour que la TV et les appareils des enfants reprennent les plus récents
        fr.paul.telecommande.shared.FamilySync.stamp(ps.boxRules(d.id), r, System.currentTimeMillis())
        // Ancienne appli TV : le code parent voyage dans les règles. La nouvelle le range à part, téléphone par téléphone.
        r.pinHash = ps.boxPinHash
        r.version = maxOf(System.currentTimeMillis(), ps.boxRules(d.id).version + 1, ps.syncedVersion(d.id) + 1)
        ps.saveBoxRules(d.id, r)
    }

    suspend fun push(ctx: Context, d: Device, r: fr.paul.telecommande.shared.BoxRules): SendResult =
        try { if (sendRules(ctx, d, r)) SendResult.Sent else SendResult.Conflict } catch (e: Exception) { SendResult.Offline }

    /**
     * Envoie les règles de ce téléphone à la TV, avec la version dont il est parti (« base »).
     * Si un autre téléphone a changé les règles entre-temps, la TV renvoie sa version : on la reprend
     * (aucune copie divergente) et on prévient le parent. Lève une exception si la TV est injoignable.
     * Renvoie false en cas de conflit (changement non appliqué).
     */
    suspend fun sendRules(ctx: Context, d: Device, r: fr.paul.telecommande.shared.BoxRules): Boolean {
        val ps = ParentalStore(ctx)
        sendPinIfNeeded(ctx, d)
        val params = JSONObject().put("rules", r.toJson()).put("base", ps.syncedVersion(d.id))
        val res = BoxClient.of(ctx, d).call("set_rules", params)
        if (res.optBoolean("conflict")) {
            adopt(ctx, d, fr.paul.telecommande.shared.BoxRules.fromJson(res.optJSONObject("rules")))
            DiagLog.log("BOX", "Règles changées par un autre téléphone : version de la TV reprise")
            toast(ctx, "Un autre téléphone a modifié les règles entre-temps. Elles sont à jour ici : refaites votre changement.")
            return false
        }
        // La TV peut avoir avancé le numéro de version (horloges décalées) : on s'aligne
        val v = res.optLong("version").takeIf { it > 0 } ?: r.version
        if (v != r.version) { r.version = v; ps.saveBoxRules(d.id, r) }
        ps.setSyncedVersion(d.id, v)
        return true
    }

    /** Copie locale remplacée par celle de la TV (le code parent de ce téléphone n'y est jamais touché). */
    private fun adopt(ctx: Context, d: Device, tv: fr.paul.telecommande.shared.BoxRules) {
        val ps = ParentalStore(ctx)
        tv.pinHash = ps.boxPinHash
        ps.saveBoxRules(d.id, tv); ps.setSyncedVersion(d.id, tv.version)
        rulesUpdated.tryEmit(d.id)
    }

    /** Code parent de ce téléphone envoyé à la TV (empreinte seulement). Les autres parents gardent le leur. */
    suspend fun sendPinIfNeeded(ctx: Context, d: Device) {
        val ps = ParentalStore(ctx)
        if (ps.pinSentTo(d.id)) return
        val h = ps.boxPinHash
        // Ancienne appli TV (« Commande inconnue ») : le code part encore dans les règles, on réessaiera plus tard
        runCatching { BoxClient.of(ctx, d).call("set_pin", JSONObject().put("pinHash", h)) }
            .onSuccess { ps.markPinSent(d.id, h); DiagLog.log("BOX", "Code parent de ce téléphone enregistré sur ${d.name}") }
    }

    /** Code parent changé sur ce téléphone : envoyé tout de suite aux TV reliées (sinon à leur prochaine connexion). */
    fun pinChanged(context: Context) {
        val ctx = context.applicationContext
        DeviceStore(ctx).all().filter { it.hasBoxApp }.forEach { d -> DriverHub.scope.launch { sendPinIfNeeded(ctx, d) } }
    }

    /**
     * Synchronisation dans les deux sens avec la TV, qui garde la version de référence :
     * changements faits ici hors connexion → envoyés ; changements d'un autre téléphone → récupérés ;
     * téléphone neuf → règles de la TV récupérées.
     */
    suspend fun syncRules(ctx: Context, d: Device) {
        val ps = ParentalStore(ctx)
        sendPinIfNeeded(ctx, d)
        val local = ps.boxRules(d.id)
        val remote = runCatching { BoxClient.of(ctx, d).call("status").optLong("rulesVersion") }.getOrNull() ?: return
        when (fr.paul.telecommande.shared.RulesSync.decide(local.version, ps.syncedVersion(d.id), remote)) {
            fr.paul.telecommande.shared.RulesSync.Action.Send -> runCatching { sendRules(ctx, d, local) }
            fr.paul.telecommande.shared.RulesSync.Action.Pull -> pullRules(ctx, d)
            fr.paul.telecommande.shared.RulesSync.Action.InSync -> ps.setSyncedVersion(d.id, remote)
            fr.paul.telecommande.shared.RulesSync.Action.Nothing -> Unit
        }
    }

    /** Écran retrouvé sur le Wi-Fi par son empreinte (annoncée par l'appli de la TV ou de l'enfant), à une nouvelle adresse. */
    private suspend fun relocate(ctx: Context, d: Device): Boolean {
        if (d.boxFp.isBlank()) return false
        val f = runCatching { if (d.isChildDevice) Discovery(ctx).children(4_000) else Discovery(ctx).boxes(4_000) }.getOrDefault(emptyList())
            .firstOrNull { it.fp.isNotBlank() && it.fp == d.boxFp && it.host != d.host } ?: return false
        val store = DeviceStore(ctx)
        val cur = store.get(d.id) ?: return false
        cur.host = f.host; store.save(cur)
        DiagLog.log("BOX", "${d.name} retrouvé à une nouvelle adresse sur le Wi-Fi")
        sync(ctx)   // les autres appareils de la famille reçoivent la nouvelle adresse
        return true
    }

    /**
     * Famille : chaque appareil protégé (TV avec l'appli Box, téléphones et tablettes des enfants) reçoit la liste des
     * autres, pour partager directement entre eux le temps du jour et le contrat de chaque enfant, même ce téléphone
     * éteint ou absent. Envoyée seulement quand elle change (appareil ajouté, retiré, renommé, nouvelle adresse).
     */
    /**
     * L'appareil d'un enfant demande son historique (« Ma semaine ») : calculé ici, sur tous les écrans de la maison,
     * et renvoyé à l'appareil. Seulement le temps de cet enfant, jamais celui des autres.
     */
    private suspend fun answerHistory(ctx: Context, d: Device, ev: JSONObject) {
        val profile = ev.optString("profile").take(64)
        val rules = ParentalStore(ctx).boxRules(d.id)
        if (profile.isBlank() || rules.profiles.none { it.id == profile }) return
        val now = System.currentTimeMillis()
        val to = ev.optLong("to", now).coerceIn(0, now)
        val from = ev.optLong("from").coerceIn(fr.paul.telecommande.shared.HistoryReport.keepFrom(now), to)
        // Les séances du jour encore sur les écrans : récupérées d'abord, pour un total juste
        kotlinx.coroutines.withTimeoutOrNull(4_000) {
            DeviceStore(ctx).all().filter { it.hasBoxApp }.forEach { s -> runCatching { HistoryStore.collect(ctx, s) } }
        }
        val report = HistoryStore.childReport(ctx, profile, from, to).apply { remove("sessions") }
        withContext(Dispatchers.IO) {
            runCatching { BoxClient.of(ctx, d).call("history_reply", JSONObject().put("rid", ev.optString("rid")).put("report", report)) }
        }
    }

    /** Canal de mise à jour du téléphone (stable ou essai) transmis à l'écran ; ancienne appli : ignoré. */
    suspend fun syncChannel(ctx: Context, d: Device) {
        val essai = fr.paul.telecommande.shared.Updater.trial(ctx)
        withContext(Dispatchers.IO) { runCatching { BoxClient.of(ctx, d).call("update_channel", JSONObject().put("essai", essai)) } }
    }

    suspend fun syncFamily(ctx: Context, d: Device) {
        val ps = ParentalStore(ctx)
        val others = DeviceStore(ctx).all().filter { it.hasBoxApp && it.id != d.id && it.host.isNotBlank() }.sortedBy { it.id }
        val members = org.json.JSONArray().apply {
            others.forEach { e -> put(fr.paul.telecommande.shared.FamilyMember(e.boxFp.lowercase(), e.name, e.host).toJson()) }
        }
        val sig = fr.paul.telecommande.shared.BoxProtocol.sha256Hex(members.toString().toByteArray())
        val sent = ps.familySent(d.id)
        if (sent == sig || (sent == null && others.isEmpty())) return
        // Ancienne appli (« Commande inconnue ») : réessayé à la prochaine connexion, rien d'autre ne change
        val res = withContext(Dispatchers.IO) { runCatching { BoxClient.of(ctx, d).call("set_family", JSONObject().put("members", members)) }.getOrNull() } ?: return
        if (res.optBoolean("ok")) {
            ps.setFamilySent(d.id, sig)
            DiagLog.log("BOX", "Famille envoyée à ${d.name} : " + (others.joinToString { it.name }.ifEmpty { "aucun autre appareil" }))
        }
    }

    /** Récupère les règles de la TV (nouveau téléphone, ou changement fait sur un autre téléphone). */
    suspend fun pullRules(ctx: Context, d: Device): fr.paul.telecommande.shared.BoxRules? {
        val tv = runCatching { fr.paul.telecommande.shared.BoxRules.fromJson(BoxClient.of(ctx, d).call("get_rules").optJSONObject("rules")) }
            .getOrNull() ?: return null
        if (tv.version <= 0) return tv
        adopt(ctx, d, tv)
        DiagLog.log("BOX", "Règles de ${d.name} récupérées (v${tv.version})")
        return tv
    }

    private fun toast(ctx: Context, msg: String) = android.os.Handler(android.os.Looper.getMainLooper()).post {
        android.widget.Toast.makeText(ctx.applicationContext, msg, android.widget.Toast.LENGTH_LONG).show()
    }

    // ---------- Code parent demandé sur la TV : validation sur le téléphone ----------

    const val PIN_NOTIF = 7950
    const val PROTECTION_NOTIF = 7951

    /**
     * Filet de sécurité : même si le lien permanent est tombé sans prévenir, on demande à la TV
     * si un pavé de code est affiché (toutes les 3 s appli ouverte, toutes les 20 s sinon).
     */
    private suspend fun pollPin(ctx: Context, id: String) {
        var unsupported: Boolean
        while (kotlinx.coroutines.currentCoroutineContext().isActive) {
            val dev = DeviceStore(ctx).get(id) ?: break
            if (!dev.hasBoxApp) break
            val res = withContext(Dispatchers.IO) { runCatching { BoxClient.of(ctx, dev).call("pin_pending") } }
            unsupported = res.exceptionOrNull()?.message == "Commande inconnue"   // appli TV pas encore à jour
            val r = res.getOrNull()
            if (r != null) {
                val pid = r.optString("pin")
                if (pid.isNotBlank() && pid !in shownPins) {
                    DiagLog.log("BOX", "Pavé du code repéré par vérification (lien permanent muet)")
                    notifyPin(ctx, dev, JSONObject().put("id", pid).put("title", r.optString("title")))
                }
                r.optJSONObject("program")?.let { notifyProgram(ctx, dev, it) }
            }
            delay(when { unsupported -> 120_000L; fr.paul.telecommande.App.foreground -> 3_000L; else -> 20_000L })
        }
    }

    /** Programme bloqué sur la TV, l'enfant demande : empreinte puis cette fois / aujourd'hui / toujours. */
    fun notifyProgram(ctx: Context, d: Device, ev: JSONObject) {
        val rid = "prog:" + ev.optString("id")
        if (!shownPins.add(rid)) return   // déjà présentée (lien + vérification)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Demandes de temps", NotificationManager.IMPORTANCE_HIGH))
        val who = ev.optString("profileName").ifBlank { "Un enfant" }
        val what = ev.optString("title").ifBlank { "un programme sur ${ev.optString("label")}" }
        val i = Intent(ctx, fr.paul.telecommande.ui.ProgramApproveActivity::class.java)
            .putExtra("device", d.id).putExtra("id", ev.optString("id")).putExtra("title", ev.optString("title"))
            .putExtra("reason", ev.optString("reason")).putExtra("label", ev.optString("label")).putExtra("unknown", ev.optBoolean("unknown"))
            .putExtra("profile", ev.optString("profile")).putExtra("profileName", ev.optString("profileName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val nidP = PIN_NOTIF + 1
        val pi = PendingIntent.getActivity(ctx, nidP, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        nm.notify(nidP, NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("$who veut regarder « ${what.take(40)} »")
            .setContentText(ev.optString("reason"))
            .setStyle(NotificationCompat.BigTextStyle().bigText(ev.optString("reason")))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi).setAutoCancel(true)
            .addAction(0, "Répondre", pi)
            .build())
        if (fr.paul.telecommande.App.foreground) runCatching { ctx.startActivity(i) }
    }

    fun notifyPin(ctx: Context, d: Device, ev: JSONObject) {
        val pid = ev.optString("id")
        if (pid.isNotBlank() && !shownPins.add(pid)) return   // déjà présentée (lien + vérification)
        synchronized(shownPins) { while (shownPins.size > 50) shownPins.remove(shownPins.first()) }
        DiagLog.log("BOX", "${d.name} demande le code parent : ${ev.optString("title")}")
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Demandes de temps", NotificationManager.IMPORTANCE_HIGH))
        val i = Intent(ctx, fr.paul.telecommande.ui.PinApproveActivity::class.java)
            .putExtra("device", d.id).putExtra("id", ev.optString("id")).putExtra("title", ev.optString("title"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(ctx, PIN_NOTIF, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        nm.notify(PIN_NOTIF, NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("${d.name} demande le code parent")
            .setContentText("${ev.optString("title")} · touchez pour valider avec votre empreinte")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(pi).setAutoCancel(true)
            .addAction(0, "Valider", pi)
            .build())
        // Appli ouverte au premier plan : on ouvre directement la validation
        if (fr.paul.telecommande.App.foreground) runCatching { ctx.startActivity(i) }
    }

    /** Temps écoulé, la TV laisse finir l'épisode : le parent peut couper tout de suite. */
    fun notifyGrace(ctx: Context, d: Device, ev: JSONObject) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Demandes de temps", NotificationManager.IMPORTANCE_HIGH))
        val until = java.text.SimpleDateFormat("HH:mm", java.util.Locale.FRANCE).format(java.util.Date(ev.optLong("until")))
        val cut = PendingIntent.getBroadcast(ctx, 7960, Intent(ctx, GraceReceiver::class.java).putExtra("device", d.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        nm.notify(7960, NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("${ev.optString("label")} : temps écoulé")
            .setContentText("La TV laisse finir l'épisode et coupe au plus tard à $until.")
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true)
            .addAction(0, "Couper maintenant", cut)
            .build())
    }

    // ---------- Notifications « demande de temps » ----------

    private const val CHANNEL = "requests"

    private fun nid(requestId: String) = 7000 + (requestId.hashCode() and 0xFFF)

    fun notifyRequest(ctx: Context, d: Device, ev: JSONObject) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Demandes de temps", NotificationManager.IMPORTANCE_HIGH))
        val rid = ev.optString("id")
        val minutes = ev.optInt("minutes", 15)
        fun action(accept: Boolean, code: Int) = PendingIntent.getBroadcast(ctx, nid(rid) * 2 + code,
            Intent(ctx, RequestReceiver::class.java).putExtra("device", d.id).putExtra("rid", rid)
                .putExtra("accept", accept).putExtra("minutes", minutes),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(ctx, nid(rid), Intent(ctx, StatsActivity::class.java).putExtra(StatsActivity.EXTRA_ID, d.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val what = when (ev.optString("kind")) {
            "total" -> "du ${d.words.temps} en plus"
            "bedtime" -> if (d.isChildDevice) "à utiliser l'appareil pendant le couvre-feu" else "à regarder la TV pendant le couvre-feu"
            "schedule" -> "à utiliser ${ev.optString("label")} en dehors des horaires"
            else -> "$minutes min de plus sur ${ev.optString("label")}"
        }
        // « Accepter » ouvre la validation parent (empreinte ou code) : jamais d'accord direct depuis la notification.
        val accept = PendingIntent.getActivity(ctx, nid(rid) * 2 + 1,
            Intent(ctx, fr.paul.telecommande.ui.RequestApproveActivity::class.java).putExtra("device", d.id).putExtra("rid", rid)
                .putExtra("minutes", minutes).putExtra("what", what).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        nm.notify(nid(rid), NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("${d.name} : demande de temps")
            .setContentText((ev.optString("profileName").ifBlank { null } ?: "Quelqu'un") + " demande $what.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(0, "Accepter (+$minutes min)", accept)
            .addAction(0, "Refuser", action(false, 0))
            .build())
    }

    /** Diagnostic de la box : plantage d'appli, redémarrage, mise en veille automatique — avec le conseil adapté. */
    fun notifyDiag(ctx: Context, d: Device, ev: JSONObject) {
        DiagLog.log("BOX", "Diagnostic ${d.name} : ${ev.optString("kind")} ${ev.optString("text")}")
        val (title, text) = when (ev.optString("kind")) {
            "crash" -> "Une appli a planté sur ${d.name}" to "« ${ev.optString("text").take(80)} ». Si ça se répète : Paramètres ${d.words.de} › Applications › cette appli › Vider le cache."
            "reboot" -> "${d.name} a redémarré" to if (d.isChildDevice) "La protection est de nouveau active." else "La protection est de nouveau active. Si la box redémarre souvent, vérifiez son alimentation."
            "sleep" -> "${d.name} mise en veille" to "Personne n'a répondu à « Vous êtes toujours là ? »."
            "clock" -> "L'heure de ${d.name} a été changée" to ev.optString("text")
            "protection_off" -> "Protection désactivée sur ${d.name}" to ev.optString("text")
            "protection" -> "Protection de nouveau active sur ${d.name}" to ev.optString("text")
            else -> d.name to ev.optString("text")
        }
        notifyInfo(ctx, d, title, text, 7800 + (ev.optString("kind").hashCode() and 0x3F))
    }

    fun notifyInfo(ctx: Context, d: Device, title: String, text: String, id: Int) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel("box_info", "Informations des TV", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, id, Intent(ctx, fr.paul.telecommande.ui.BoxDashboardActivity::class.java)
            .putExtra(fr.paul.telecommande.ui.BoxDashboardActivity.EXTRA_ID, d.id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        runCatching {
            nm.notify(id, NotificationCompat.Builder(ctx, "box_info").setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open).setAutoCancel(true).build())
        }
    }

    fun cancel(ctx: Context, rid: String) {
        (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(nid(rid))
    }

    suspend fun respond(ctx: Context, d: Device, rid: String, accept: Boolean, minutes: Int): Result<Unit> = runCatching {
        BoxClient.of(ctx, d).call("respond", JSONObject().put("rid", rid).put("accept", accept).put("minutes", minutes))
        cancel(ctx, rid)
    }
}

/** Boutons « Accepter » / « Refuser » de la notification. */
class RequestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val d = DeviceStore(context).get(intent.getStringExtra("device") ?: return) ?: return
        val rid = intent.getStringExtra("rid") ?: return
        // Seul le refus passe par ici : accepter demande toujours le parent (RequestApproveActivity).
        if (intent.getBooleanExtra("accept", false)) return
        val pending = goAsync()
        DriverHub.scope.launch {
            val r = BoxLink.respond(context, d, rid, false, intent.getIntExtra("minutes", 15))
            if (r.isFailure) withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(context, "La TV ne répond pas : réponse non envoyée", android.widget.Toast.LENGTH_LONG).show()
            }
            pending.finish()
        }
    }
}

class GraceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val d = DeviceStore(context).get(intent.getStringExtra("device") ?: return) ?: return
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(7960)
        val pending = goAsync()
        DriverHub.scope.launch {
            val r = runCatching { BoxClient.of(context, d).call("end_grace") }
            withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(context, if (r.isSuccess) "TV coupée" else "La TV ne répond pas", android.widget.Toast.LENGTH_SHORT).show()
            }
            pending.finish()
        }
    }
}
