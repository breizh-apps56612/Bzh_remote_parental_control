package fr.paul.telecommande.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import fr.paul.telecommande.shared.HistSession
import fr.paul.telecommande.shared.HistoryReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * L'historique sur le téléphone parent (fiche du 29/11/2026, option A) : les séances de chaque écran (TV, appareils des
 * enfants) sont récupérées ici, confirmées à l'écran (qui peut alors les effacer 24 h plus tard) et gardées 13 mois.
 * L'onglet Activité les lit ici, même TV éteinte ou tablette à l'école. Rien ne quitte le téléphone.
 */
class HistoryStore private constructor(context: Context) : SQLiteOpenHelper(context, "history.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE h (device TEXT NOT NULL, rid INTEGER NOT NULL, pkg TEXT NOT NULL, label TEXT NOT NULL DEFAULT '', " +
            "start INTEGER NOT NULL, end INTEGER NOT NULL, profile TEXT NOT NULL DEFAULT '', PRIMARY KEY(device, rid, start))")
        db.execSQL("CREATE INDEX h_end ON h(end)")
    }

    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {}

    @Synchronized
    fun add(device: String, list: List<HistSession>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            list.forEach { s ->
                db.insertWithOnConflict("h", null, ContentValues().apply {
                    put("device", device); put("rid", s.id); put("pkg", s.pkg); put("label", s.label)
                    put("start", s.start); put("end", s.end); put("profile", s.profile)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Séances entre [from] et [to] : d'un écran ([device]) ou de tous (null), d'un enfant ([profile]) ou de tous. */
    @Synchronized
    fun sessions(device: String?, from: Long, to: Long, profile: String? = null): List<HistSession> {
        val where = StringBuilder("end>? AND start<?")
        val args = mutableListOf(from.toString(), to.toString())
        if (device != null) { where.append(" AND device=?"); args += device }
        if (profile != null) { where.append(" AND profile=?"); args += profile }
        val out = mutableListOf<HistSession>()
        readableDatabase.rawQuery("SELECT rid,pkg,label,start,end,profile FROM h WHERE $where ORDER BY start", args.toTypedArray()).use { c ->
            while (c.moveToNext()) out += HistSession(c.getLong(0), c.getString(1), c.getString(2) ?: "", c.getLong(3), c.getLong(4), c.getString(5) ?: "")
        }
        return out
    }

    @Synchronized
    fun first(device: String?): Long? = readableDatabase.rawQuery(
        "SELECT MIN(start) FROM h" + if (device != null) " WHERE device=?" else "", device?.let { arrayOf(it) }).use {
        if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
    }

    @Synchronized fun prune(before: Long) { writableDatabase.delete("h", "end<?", arrayOf(before.toString())) }
    @Synchronized fun forget(device: String) { writableDatabase.delete("h", "device=?", arrayOf(device)) }

    /** Réponse d'une collecte : la séance en cours sur l'écran (pas encore gardée ici, elle s'allonge encore). */
    data class Collected(val open: HistSession?, val received: Int)

    companion object {
        @Volatile private var inst: HistoryStore? = null
        fun get(c: Context) = inst ?: synchronized(this) { inst ?: HistoryStore(c.applicationContext).also { inst = it } }
        private val lock = Mutex()
        private fun prefs(c: Context) = c.getSharedPreferences("history", Context.MODE_PRIVATE)
        fun cursor(c: Context, device: String) = prefs(c).getLong("cursor|$device", 0L)

        /** L'écran a déjà envoyé des séances à ce téléphone (appli de l'écran assez récente). */
        fun has(c: Context, device: String) = prefs(c).contains("cursor|$device")

        /**
         * Récupère tout ce que l'écran a depuis la dernière séance reçue, puis le confirme. Renvoie null si l'écran
         * ne connaît pas l'historique (ancienne appli) ; lève une exception s'il ne répond pas.
         */
        suspend fun collect(ctx: Context, d: Device): Collected? = lock.withLock {
            withContext(Dispatchers.IO) {
                val c = ctx.applicationContext
                val store = get(c)
                val client = BoxClient.of(c, d)
                var cursor = cursor(c, d.id)
                var open: HistSession? = null
                var n = 0
                var reset = false
                var pages = 0
                while (pages++ < 40) {
                    val res = client.call("history", JSONObject().put("after", cursor))
                    if (!res.optBoolean("ok")) return@withContext null   // « Commande inconnue » : ancienne appli de l'écran
                    // Écran réinstallé (il ne connaît plus nos accusés, ses numéros repartent de 1) : on reprend depuis le
                    // début ; une séance est repérée par son numéro ET son début, rien n'écrase l'historique déjà gardé
                    if (cursor > 0 && res.optLong("acked", -1L) == 0L && !reset) { reset = true; cursor = 0; continue }
                    val a = res.optJSONArray("sessions")
                    val list = if (a == null) emptyList() else (0 until a.length()).mapNotNull { HistSession.fromJson(a.optJSONArray(it)) }
                    if (list.isNotEmpty()) {
                        store.add(d.id, list)
                        cursor = maxOf(cursor, list.maxOf { it.id }); n += list.size
                        client.call("history_ack", JSONObject().put("upto", cursor))
                    }
                    prefs(c).edit().putLong("cursor|${d.id}", cursor).apply()
                    open = HistSession.fromJson(res.optJSONArray("open"))
                    noteLost(c, d, res.optLong("lost"))
                    if (!res.optBoolean("more")) break
                }
                store.prune(HistoryReport.keepFrom(System.currentTimeMillis()))
                if (n > 0) DiagLog.log("HISTORIQUE", "$n séance(s) reçue(s) de ${d.name}")
                Collected(open, n)
            }
        }

        /** Séances effacées sur l'écran sans avoir été reçues (téléphone absent plus de 7 jours) : signalé une fois. */
        private fun noteLost(c: Context, d: Device, lost: Long) {
            if (lost <= 0 || lost <= prefs(c).getLong("lost|${d.id}", 0L)) return
            prefs(c).edit().putLong("lost|${d.id}", lost).apply()
            val day = java.text.SimpleDateFormat("EEEE d MMMM", java.util.Locale.FRANCE).format(java.util.Date(lost))
            BoxLink.notifyInfo(c, d, "Historique incomplet ${d.words.sur}",
                "Ce téléphone n'est pas passé à la maison pendant plus de 7 jours : les séances jusqu'au $day n'ont pas pu être gardées.", 7_960)
        }

        /** Même réponse que la commande « usage » de l'écran, lue sur ce téléphone (avec la séance en cours, si connue). */
        fun usage(c: Context, device: String, from: Long, to: Long, profile: String?, open: HistSession?): JSONObject {
            val s = get(c)
            val list = s.sessions(device, from, to, profile) + listOfNotNull(open?.takeIf { profile == null || it.profile == profile })
            return HistoryReport.usage(list.distinctBy { it.id to it.start }, from, to, profile, since = s.first(device))
        }

        /** Historique d'un enfant sur tous les écrans (demandé par l'appareil de l'enfant, « Ma semaine »). */
        fun childReport(c: Context, profile: String, from: Long, to: Long): JSONObject =
            HistoryReport.usage(get(c).sessions(null, from, to, profile), from, to, profile)
    }
}
