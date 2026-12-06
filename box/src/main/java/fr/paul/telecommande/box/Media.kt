package fr.paul.telecommande.box

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Autorisation « accès aux notifications » (facultative) : sert uniquement à lire le titre en cours. */
class MediaListener : NotificationListenerService()

object Media {
    fun allowed(ctx: Context): Boolean =
        Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
            ?.contains(ctx.packageName) == true

    /** Titre, artiste/chaîne, image et progression de ce qui est lu (si l'appli le publie). */
    fun nowPlaying(ctx: Context): JSONObject? {
        if (!allowed(ctx)) return null
        val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return null
        val sessions = runCatching { msm.getActiveSessions(ComponentName(ctx, MediaListener::class.java)) }.getOrNull() ?: return null
        val c = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: sessions.firstOrNull() ?: return null
        val md = c.metadata ?: return null
        val title = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: return null
        val o = JSONObject().put("pkg", c.packageName).put("title", title)
            .put("subtitle", md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "")
            .put("duration", md.getLong(MediaMetadata.METADATA_KEY_DURATION))
            .put("position", c.playbackState?.position ?: 0L)
            .put("playing", c.playbackState?.state == PlaybackState.STATE_PLAYING)
        val art = md.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        art?.let { o.put("art", thumb(it)) }
        return o
    }

    /** Temps restant de ce que lit [pkg], d'après sa session multimédia (durée et position publiées). */
    data class Left(val ms: Long, val title: String?)

    fun remaining(ctx: Context, pkg: String): Left? {
        if (!allowed(ctx)) return null
        val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return null
        val sessions = runCatching { msm.getActiveSessions(ComponentName(ctx, MediaListener::class.java)) }.getOrNull() ?: return null
        val c = sessions.filter { it.packageName == pkg }.let { s ->
            s.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: s.firstOrNull()
        } ?: return null
        val md = c.metadata ?: return null
        val st = c.playbackState ?: return null
        val ms = fr.paul.telecommande.shared.EpisodeEnd.remainingMs(md.getLong(MediaMetadata.METADATA_KEY_DURATION), st.position,
            st.lastPositionUpdateTime, android.os.SystemClock.elapsedRealtime(), st.playbackSpeed, st.state == PlaybackState.STATE_PLAYING) ?: return null
        return Left(ms, md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: md.getString(MediaMetadata.METADATA_KEY_TITLE))
    }

    /**
     * Avance / recule de [seconds] dans ce qui est lu, via la session multimédia de l'appli (YouTube, Netflix…).
     * Renvoie une description de ce qui a été fait, ou null si aucune session n'est pilotable.
     */
    fun seekBy(ctx: Context, seconds: Long): String? {
        if (!allowed(ctx)) return null
        val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return null
        val sessions = runCatching { msm.getActiveSessions(ComponentName(ctx, MediaListener::class.java)) }.getOrNull() ?: return null
        val c = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PAUSED } ?: return null
        val st = c.playbackState ?: return null
        if (st.actions and PlaybackState.ACTION_SEEK_TO != 0L && st.position >= 0) {
            val elapsed = if (st.state == PlaybackState.STATE_PLAYING)
                ((android.os.SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong() else 0L
            val dur = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0 } ?: Long.MAX_VALUE
            val target = (st.position + elapsed + seconds * 1000).coerceIn(0L, dur)
            c.transportControls.seekTo(target)
            return "${c.packageName} seekTo ${target / 1000}s"
        }
        if (seconds > 0 && st.actions and PlaybackState.ACTION_FAST_FORWARD != 0L) { c.transportControls.fastForward(); return "${c.packageName} fastForward" }
        if (seconds < 0 && st.actions and PlaybackState.ACTION_REWIND != 0L) { c.transportControls.rewind(); return "${c.packageName} rewind" }
        return null
    }

    /** Tous les textes publiés par l'appli sur ce qui est lu (titre, chaîne, description, classification éventuelle). */
    fun allText(ctx: Context, pkg: String): List<String> {
        if (!allowed(ctx)) return emptyList()
        val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return emptyList()
        val c = runCatching { msm.getActiveSessions(ComponentName(ctx, MediaListener::class.java)) }.getOrNull()
            ?.firstOrNull { it.packageName == pkg } ?: return emptyList()
        val out = mutableListOf<String>()
        c.metadata?.let { md -> md.keySet().forEach { k -> runCatching { md.getText(k)?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { out += it } } }
        c.metadata?.description?.let { d -> listOfNotNull(d.title, d.subtitle, d.description).forEach { out += it.toString() } }
        c.playbackState?.extras?.let { e -> e.keySet().forEach { k -> (e.get(k) as? CharSequence)?.toString()?.let { out += it } } }
        return out.distinct()
    }

    /** Noms des informations publiées (pour le diagnostic). */
    fun keys(ctx: Context, pkg: String): List<String> = runCatching {
        if (!allowed(ctx)) return emptyList()
        val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        msm.getActiveSessions(ComponentName(ctx, MediaListener::class.java)).firstOrNull { it.packageName == pkg }
            ?.metadata?.keySet()?.map { it.substringAfterLast('.') }?.sorted() ?: emptyList()
    }.getOrDefault(emptyList())

    private fun thumb(b: Bitmap): String {
        val w = 240; val h = (b.height * w / b.width.coerceAtLeast(1)).coerceIn(1, 400)
        val s = Bitmap.createScaledBitmap(b, w, h, true)
        val out = ByteArrayOutputStream()
        s.compress(Bitmap.CompressFormat.JPEG, 75, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}

/** Administrateur de l'appareil (facultatif) : empêche la désinstallation directe de l'appli. */
class AdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "Le contrôle parental de cette TV ne fonctionnera plus. Le parent sera prévenu sur son téléphone."
}
