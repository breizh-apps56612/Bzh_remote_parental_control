package fr.paul.telecommande.enfant

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import fr.paul.telecommande.shared.BoxProtocol
import fr.paul.telecommande.shared.BoxRules
import fr.paul.telecommande.shared.PhonePins
import fr.paul.telecommande.shared.PinThrottle
import fr.paul.telecommande.shared.SelfSignedCert
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec

/**
 * Stockage chiffré (AES-256, clé dans le Keystore Android) de l'appareil de l'enfant : clé privée, téléphones des parents
 * appairés, codes parent (empreintes), règles, bonus, dérogations, demandes en attente. Même fonctionnement que la TV.
 */
class EnfantStore private constructor(context: Context) {
    /** Faux si le coffre chiffré d'Android est définitivement inutilisable sur cet appareil (stockage de secours). */
    var encrypted = true
        private set
    /** Résumé du démarrage du stockage (journal). */
    var startupInfo = ""
        private set

    /**
     * Le coffre chiffré peut refuser de s'ouvrir quelques secondes après un démarrage ou une mise à jour : on réessaie,
     * et le choix du stockage est définitif (jamais d'aller-retour entre deux identités, appris sur la TV).
     */
    private val prefs: SharedPreferences = run {
        val meta = context.getSharedPreferences(META, Context.MODE_PRIVATE)
        val backend = meta.getString("backend", "")
        val secureFile = java.io.File(context.applicationInfo.dataDir, "shared_prefs/enfant_secure.xml")
        fun fallback(): SharedPreferences = context.getSharedPreferences("enfant_fallback", Context.MODE_PRIVATE)
        if (backend == "fallback") { encrypted = false; startupInfo = "stockage de secours (choisi précédemment)"; return@run fallback() }
        var last: Throwable? = null
        val tries = if ((secureFile.exists() && secureFile.length() > 0) || backend == "secure") 12 else 3
        for (i in 1..tries) {
            val p = runCatching {
                EncryptedSharedPreferences.create(
                    "enfant_secure", MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC), context,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                ).also { it.all }   // lecture d'essai : une clé illisible échoue ici, pas plus tard
            }.onFailure { last = it }.getOrNull()
            if (p != null) {
                if (backend != "secure") meta.edit().putString("backend", "secure").apply()
                startupInfo = "stockage chiffré" + if (i > 1) " (ouvert au ${i}e essai)" else ""
                return@run p
            }
            SystemClock.sleep(minOf(250L * i, 1_000L))
        }
        encrypted = false
        meta.edit().putString("backend", "fallback").apply()
        startupInfo = "coffre chiffré illisible (${last?.javaClass?.simpleName ?: "?"}) : stockage de secours, réappairez le téléphone du parent"
        fallback()
    }

    // ---------- Identité TLS ----------

    @Synchronized
    fun identity(): Pair<PrivateKey, X509Certificate> {
        val k = prefs.getString("key", null); val c = prefs.getString("cert", null)
        if (k != null && c != null) runCatching {
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.decode(k, Base64.NO_WRAP)))
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(Base64.decode(c, Base64.NO_WRAP).inputStream()) as X509Certificate
            return key to cert
        }
        val (kp, cert) = SelfSignedCert.generate("contrat-parental-enfant")
        prefs.edit().putString("key", Base64.encodeToString(kp.private.encoded, Base64.NO_WRAP))
            .putString("cert", Base64.encodeToString(cert.encoded, Base64.NO_WRAP)).apply()
        return kp.private to cert
    }

    // ---------- Téléphones des parents (empreinte → nom) ----------

    @Synchronized
    fun phones(): Map<String, String> = runCatching {
        val o = JSONObject(prefs.getString("phones", "{}") ?: "{}")
        o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap())

    @Synchronized
    fun addPhone(fp: String, name: String) = savePhones(phones() + (fp to name.take(60)))

    @Synchronized
    fun removePhone(fp: String) {
        savePhones(phones() - fp)
        savePins(PhonePins.prune(phonePins(), phones().keys))
    }

    private fun savePhones(m: Map<String, String>) = prefs.edit().putString("phones", JSONObject(m).toString()).apply()

    // ---------- Code parent : un par téléphone (chaque parent garde le sien) ----------

    @Synchronized
    fun phonePins(): Map<String, String> = PhonePins.parse(prefs.getString("phonePins", "{}"))

    private fun savePins(m: Map<String, String>) = prefs.edit().putString("phonePins", PhonePins.serialize(m)).apply()

    @Synchronized
    fun setPhonePin(fp: String, pinHash: String): Boolean {
        if (pinHash.isBlank() || !phones().containsKey(fp)) return false
        val old = phonePins()[fp]
        savePins(PhonePins.set(phonePins(), fp, pinHash))
        val r = rules()
        if (r.pinHash.isNotBlank()) { r.pinHash = ""; saveRules(r) }
        return old != pinHash
    }

    /** Vrai si au moins un parent a un code : les actions protégées le demandent sur l'appareil. */
    @Synchronized
    fun hasPin(): Boolean = PhonePins.hasPin(PhonePins.prune(phonePins(), phones().keys), rules().pinHash)

    /** Code parent, avec pause après 5 essais faux (gardée sur le disque : un redémarrage ne la lève pas). */
    val pinThrottle = PinThrottle(
        load = { synchronized(this) { prefs.getInt("pinFails", 0) to prefs.getLong("pinLockUntil", 0L) } },
        save = { f, u -> synchronized(this) { prefs.edit().putInt("pinFails", f).putLong("pinLockUntil", u).apply() } }
    )

    /** Le code de n'importe quel parent appairé est accepté. */
    fun tryPin(pin: String): PinThrottle.Result = pinThrottle.attempt {
        val pins = synchronized(this) { PhonePins.prune(phonePins(), phones().keys) to rules().pinHash }
        PhonePins.matches(pins.first, pins.second, BoxProtocol.pinHash(pin))
    }

    // ---------- Règles ----------

    @Synchronized
    fun rules(): BoxRules = BoxRules.fromJson(runCatching { JSONObject(prefs.getString("rules", "{}") ?: "{}") }.getOrNull())

    @Synchronized
    fun saveRules(r: BoxRules) = prefs.edit().putString("rules", r.toJson().toString()).apply()

    // ---------- Bonus du jour (clé « jour|appli », « * » = temps total) et dérogations ----------

    @Synchronized fun bonusMs(day: Long, pkg: String): Long = prefs.getLong("bonus|$day|$pkg", 0L)

    @Synchronized fun addBonus(day: Long, pkg: String, ms: Long) { prefs.edit().putLong("bonus|$day|$pkg", bonusMs(day, pkg) + ms).apply() }

    /** Dérogation horaire jusqu'à [until] pour une appli (« * » = extinction du soir). */
    @Synchronized fun overrideUntil(pkg: String): Long = prefs.getLong("override|$pkg", 0L)

    @Synchronized fun setOverride(pkg: String, until: Long) = prefs.edit().putLong("override|$pkg", until).apply()

    /** Nettoyage des bonus des jours passés. */
    @Synchronized
    fun purge(today: Long) {
        val e = prefs.edit()
        prefs.all.keys.filter { it.startsWith("bonus|") && (it.split("|").getOrNull(1)?.toLongOrNull() ?: 0) < today }.forEach { e.remove(it) }
        e.apply()
    }

    // ---------- Profil (enfant qui utilise l'appareil) ----------

    /** Contrat déjà montré à l'enfant (empreinte de la version vue), pour ne pas le remontrer à chaque fois. */
    fun contractSeen(profile: String): String? = prefs.getString("contractSeen|$profile", null)
    fun setContractSeen(profile: String, signature: String) = prefs.edit().putString("contractSeen|$profile", signature).apply()

    @Synchronized fun activeProfile(): String? = prefs.getString("activeProfile", null)
    @Synchronized fun setActiveProfile(id: String?) {
        val e = prefs.edit().putString("activeProfile", id)
        if (id != null) e.putString("lastProfile", id)
        e.apply()
    }
    /** Dernier profil choisi : passer d'un enfant à l'autre demande le code parent. */
    @Synchronized fun lastProfile(): String? = prefs.getString("lastProfile", null)

    // ---------- Heure de confiance, signe de vie ----------

    @Synchronized fun clockOffset(): Long = prefs.getLong("clockOffset", 0L)
    @Synchronized fun setClockOffset(ms: Long) { if (prefs.getLong("clockOffset", 0L) != ms) prefs.edit().putLong("clockOffset", ms).apply() }

    @Synchronized fun aliveAt(): Long = prefs.getLong("aliveAt", 0L)
    @Synchronized fun setAliveAt(t: Long) = prefs.edit().putLong("aliveAt", t).apply()

    /** Vrai tant que la protection tourne : remis à faux seulement quand Android la coupe proprement (Paramètres). */
    @Synchronized fun guardRunning(): Boolean = prefs.getBoolean("guardRunning", false)
    @Synchronized fun setGuardRunning(on: Boolean) {
        if (prefs.getBoolean("guardRunning", false) != on) prefs.edit().putBoolean("guardRunning", on).commit()
    }

    // ---------- Diagnostic (30 derniers événements) ----------

    @Synchronized
    fun diag(): MutableList<JSONObject> = runCatching {
        val a = JSONArray(prefs.getString("diag", "[]") ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }.toMutableList()
    }.getOrDefault(mutableListOf())

    @Synchronized
    fun addDiag(e: JSONObject) {
        val a = JSONArray(); (diag() + e).takeLast(30).forEach { a.put(it) }
        prefs.edit().putString("diag", a.toString()).apply()
    }

    // ---------- Demandes de temps ----------

    @Synchronized
    fun requests(): MutableList<JSONObject> = runCatching {
        val a = JSONArray(prefs.getString("requests", "[]") ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }.toMutableList()
    }.getOrDefault(mutableListOf())

    @Synchronized
    fun saveRequests(list: List<JSONObject>) {
        val a = JSONArray(); list.takeLast(20).forEach { a.put(it) }
        prefs.edit().putString("requests", a.toString()).apply()
    }

    /** Famille (autres appareils protégés, temps du jour partagé) : voir FamilyHub. */
    @Synchronized fun family(key: String): String? = prefs.getString(key, null)
    @Synchronized fun setFamily(key: String, value: String) = prefs.edit().putString(key, value).apply()

    companion object {
        const val META = "enfant_meta"
        @Volatile private var inst: EnfantStore? = null
        fun get(c: Context): EnfantStore = inst ?: synchronized(this) { inst ?: EnfantStore(c.applicationContext).also { inst = it } }
    }
}
