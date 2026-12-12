package fr.paul.telecommande.shared

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** Famille : une TV et la tablette d'un enfant partagent son contrat et son temps du jour, sans le téléphone du parent. */
class FamilySyncTest {
    private fun leo(min: Int, rev: Long) = Profile(id = "leo", name = "Léo", emoji = "🦖", dailyTotalMin = min, rev = rev)

    @Test fun stampOnlyChangedProfilesAndSchedule() {
        val before = BoxRules(profiles = mutableListOf(leo(60, 5), Profile(id = "zoe", name = "Zoé", rev = 7)), bedtimeStart = 21 * 60, scheduleRev = 3)
        val after = BoxRules.fromJson(before.toJson()).apply { profiles[0].dailyTotalMin = 45 }
        FamilySync.stamp(before, after, 1_000)
        assertEquals(1_000L, after.profiles[0].rev)        // changé : heure du changement
        assertEquals(7L, after.profiles[1].rev)            // inchangé : révision gardée
        assertEquals(3L, after.scheduleRev)                // horaires inchangés
        val later = BoxRules.fromJson(after.toJson()).apply { bedtimeStart = 20 * 60 + 30 }
        FamilySync.stamp(after, later, 900)                // horloge du téléphone en retard : la révision monte quand même
        assertEquals(1_000L, later.profiles[0].rev)
        assertEquals(900L, later.scheduleRev)
        val again = BoxRules.fromJson(later.toJson()).apply { bedtimeStart = 20 * 60 }
        FamilySync.stamp(later, again, 100)
        assertEquals(901L, again.scheduleRev)
    }

    @Test fun adoptNewerProfileOnlyForKnownChildren() {
        val tablet = BoxRules(enabled = true, profiles = mutableListOf(leo(60, 10)), requestMinutes = 15, defaultProfile = "leo")
        val tv = BoxRules(profiles = mutableListOf(leo(45, 20), Profile(id = "zoe", name = "Zoé", rev = 99)), bedtimeEnabled = true,
            bedtimeStart = 20 * 60, scheduleRev = 50, requestMinutes = 30)
        val out = FamilySync.adopt(tablet, FamilySync.shared(tv))
        assertNotNull(out)
        assertEquals(1, out!!.profiles.size)               // tablette de Léo : Zoé n'y est pas ajoutée
        assertEquals(45, out.profiles[0].dailyTotalMin)
        assertEquals(20L, out.profiles[0].rev)
        assertTrue(out.bedtimeEnabled)
        assertEquals(20 * 60, out.bedtimeStart)
        assertEquals(30, out.requestMinutes)
        assertEquals(50L, out.scheduleRev)
        assertTrue(out.enabled)                            // l'interrupteur de l'appareil n'est pas touché
        assertNull(FamilySync.adopt(out, FamilySync.shared(tv)))   // déjà à jour : rien
        assertNull(FamilySync.adopt(tv, FamilySync.shared(out)))   // plus ancien : rien
    }

    @Test fun newChildReachesSharedScreensAndRemovalFollows() {
        val tv = BoxRules(profiles = mutableListOf(leo(60, 10)))
        val tablet = BoxRules(enabled = true, profiles = mutableListOf(leo(60, 10)))      // tablette partagée
        val leoPhone = BoxRules(enabled = true, profiles = mutableListOf(leo(60, 10)), defaultProfile = "leo")
        // Le parent ajoute Zoé sur la TV
        val tv2 = BoxRules.fromJson(tv.toJson()).apply { profiles += Profile(id = "zoe", name = "Zoé") }
        FamilySync.stamp(tv, tv2, 2_000)
        val tab2 = FamilySync.adopt(tablet, FamilySync.shared(tv2))!!
        assertEquals(listOf("leo", "zoe"), tab2.profiles.map { it.id })
        assertNull(FamilySync.adopt(leoPhone, FamilySync.shared(tv2)))    // le téléphone de Léo ne porte que Léo
        // Puis il retire Zoé : la tablette la retire aussi, et ne la rend pas à la TV
        val tv3 = BoxRules.fromJson(tv2.toJson()).apply { profiles.removeAll { it.id == "zoe" } }
        FamilySync.stamp(tv2, tv3, 3_000)
        assertTrue(tv3.removedProfiles.containsKey("zoe"))
        val tab3 = FamilySync.adopt(tab2, FamilySync.shared(tv3))!!
        assertEquals(listOf("leo"), tab3.profiles.map { it.id })
        assertFalse(FamilySync.adopt(tv3, FamilySync.shared(tab2))?.profiles.orEmpty().any { it.id == "zoe" })
        // Zoé rajoutée plus tard : elle revient partout
        val tv4 = BoxRules.fromJson(tv3.toJson()).apply { profiles += Profile(id = "zoe", name = "Zoé") }
        FamilySync.stamp(tv3, tv4, 4_000)
        assertTrue(FamilySync.adopt(tab3, FamilySync.shared(tv4))!!.profiles.any { it.id == "zoe" })
        // Survit à l'aller-retour JSON
        assertEquals(tv3.removedProfiles, BoxRules.fromJson(tv3.toJson()).removedProfiles)
    }

    @Test fun scheduleValuesAreChecked() {
        val local = BoxRules(scheduleRev = 1)
        val bad = JSONObject().put("schedule", JSONObject().put("rev", 5).put("bedtimeStart", 99_999).put("dailyTotalMin", -40).put("requestMinutes", 9_000))
        val out = FamilySync.adopt(local, bad)
        assertNotNull(out)
        assertTrue(out!!.bedtimeStart in 0 until 1440)
        assertEquals(0, out.dailyTotalMin)
        assertEquals(120, out.requestMinutes)
    }

    @Test fun countersMergeKeepsMaximumAndIgnoresStrangers() {
        val c = FamilyCounters()
        val day = 20261129
        c.setOwn("tv", day, mapOf("leo" to longArrayOf(10 * 60_000, 0)))
        val fromTablet = JSONObject().put("day", day).put("devices", JSONObject()
            .put("tablette", JSONObject().put("leo", org.json.JSONArray().put(20 * 60_000).put(15 * 60_000)))
            .put("tv", JSONObject().put("leo", org.json.JSONArray().put(999_999_999).put(0)))        // la TV ne se laisse pas réécrire
            .put("inconnu", JSONObject().put("leo", org.json.JSONArray().put(50 * 60_000).put(0))))  // hors famille : ignoré
        assertTrue(c.merge(fromTablet, "tv", setOf("tablette"), day))
        assertArrayEquals(longArrayOf(20 * 60_000, 15 * 60_000), c.others("tv", day, "leo"))
        val older = JSONObject().put("day", day).put("devices", JSONObject().put("tablette", JSONObject().put("leo", org.json.JSONArray().put(5 * 60_000).put(0))))
        assertFalse(c.merge(older, "tv", setOf("tablette"), day))                                  // plus petit : gardé tel quel
        assertArrayEquals(longArrayOf(20 * 60_000, 15 * 60_000), c.others("tv", day, "leo"))
        assertFalse(c.merge(JSONObject(fromTablet.toString()).put("day", day - 1), "tv", setOf("tablette"), day))   // autre jour
        assertArrayEquals(longArrayOf(0, 0), c.others("tv", day + 1, "leo"))                      // lendemain : on repart de zéro
    }

    @Test fun relayThroughThirdDevice() {
        // La tablette ne joint pas le téléphone de Zoé, mais la TV transmet ce qu'elle sait des deux
        val day = 20261129
        val tv = FamilyCounters().apply { setOwn("tv", day, mapOf("leo" to longArrayOf(1, 0))) }
        tv.merge(JSONObject().put("day", day).put("devices", JSONObject().put("tel", JSONObject().put("leo", org.json.JSONArray().put(7 * 60_000).put(0)))),
            "tv", setOf("tel", "tablette"), day)
        val tablet = FamilyCounters()
        tablet.merge(tv.toJson(), "tablette", setOf("tv", "tel"), day)
        assertEquals(7 * 60_000 + 1L, tablet.others("tablette", day, "leo")[0])
    }

    @Test fun membersParsing() {
        val ok = FamilyMember.fromJson(JSONObject().put("fp", "A".repeat(64)).put("name", "TV").put("host", "192.168.1.20"))
        assertNotNull(ok); assertEquals("a".repeat(64), ok!!.fp); assertEquals(BoxProtocol.PORT, ok.port)
        assertNull(FamilyMember.fromJson(JSONObject().put("fp", "pas-une-empreinte").put("host", "1.2.3.4")))
        assertNull(FamilyMember.fromJson(JSONObject().put("fp", "b".repeat(64))))   // sans adresse
    }

    // ---------- Échange réel en TLS entre deux appareils ----------

    private class FakePort(name: String, val rulesRef: Array<BoxRules>, val usage: Map<String, Long>) : FamilyHub.Port {
        val id = SelfSignedCert.generate(name).let { (kp, c) -> kp.private to c }
        val prefs = HashMap<String, String>()
        var changed = 0
        override fun identity(): Pair<PrivateKey, X509Certificate> = id
        override fun load(key: String) = prefs[key]
        override fun save(key: String, value: String) { prefs[key] = value }
        override fun now() = System.currentTimeMillis()
        override fun ownUsage(now: Long) = usage
        override fun rules() = rulesRef[0]
        override fun updateRules(from: String, transform: (BoxRules) -> BoxRules?) { transform(rulesRef[0])?.let { rulesRef[0] = it } }
        override fun countersChanged() { changed++ }
        override fun log(msg: String) {}
    }

    @Test fun tvAndTabletExchangeOverTls() {
        val tvRules = arrayOf(BoxRules(enabled = true, profiles = mutableListOf(leo(45, 2_000))))
        val tabRules = arrayOf(BoxRules(enabled = true, profiles = mutableListOf(leo(60, 1_000))))
        val tvPort = FakePort("tv", tvRules, mapOf("leo" to 30 * 60_000L))
        val tabPort = FakePort("tablette", tabRules, mapOf("leo" to 20 * 60_000L))
        val tvFp = BoxProtocol.fingerprint(tvPort.id.second); val tabFp = BoxProtocol.fingerprint(tabPort.id.second)
        val tv = FamilyHub(tvPort); val tab = FamilyHub(tabPort)

        // Serveur de la TV : n'accepte que la tablette de la famille
        val server = BoxProtocol.sslContext(tvPort.id.first, tvPort.id.second).serverSocketFactory.createServerSocket() as SSLServerSocket
        server.bind(InetSocketAddress("127.0.0.1", 0)); server.needClientAuth = true
        val t = thread {
            repeat(2) {
                runCatching {
                    (server.accept() as SSLSocket).use { s ->
                        s.startHandshake()
                        val from = BoxProtocol.fingerprint(s.session.peerCertificates[0] as X509Certificate)
                        val req = BoxProtocol.LineReader(s.inputStream).next()!!
                        val res = if (tv.isMember(from) && req.optString("cmd") == "family_sync") tv.handle(req, from, "127.0.0.1")
                            else JSONObject().put("ok", false).put("error", "Téléphone non appairé")
                        BoxProtocol.write(s.outputStream, res)
                    }
                }
            }
        }
        tv.setMembers(listOf(FamilyMember(tabFp, "Tablette de Léo", "127.0.0.1", 1)))
        // 1er essai : la tablette ne connaît pas encore la TV comme membre → rien
        assertEquals(0, tab.maybeSync(true))
        // Le parent donne la TV à la tablette, avec une mauvaise empreinte d'abord : refusée (pas la bonne TV)
        tab.setMembers(listOf(FamilyMember("c".repeat(64), "Fausse TV", "127.0.0.1", server.localPort)))
        assertEquals(0, tab.maybeSync(true))
        Thread.sleep(FamilyHub.MIN_GAP_MS + 100)
        tab.setMembers(listOf(FamilyMember(tvFp, "TV", "127.0.0.1", server.localPort)))
        assertEquals(1, tab.maybeSync(true))
        t.join(5000); server.close()

        // Temps : chacun voit celui de l'autre ; contrat : le plus récent (TV, 45 min) gagne partout
        assertEquals(30 * 60_000L, tab.others("leo", System.currentTimeMillis())[0])
        assertEquals(20 * 60_000L, tv.others("leo", System.currentTimeMillis())[0])
        assertEquals(45, tabRules[0].profiles[0].dailyTotalMin)
        assertEquals(45, tvRules[0].profiles[0].dailyTotalMin)
        assertTrue(tabPort.changed > 0 && tvPort.changed > 0)
        assertEquals(mapOf("TV" to 30 * 60_000L), tab.detail("leo", System.currentTimeMillis()))
    }

    @Test fun bonusIsShared() {
        val rules = arrayOf(BoxRules(profiles = mutableListOf(leo(60, 1))))
        val p = FakePort("tel", rules, emptyMap())
        val hub = FamilyHub(p)
        hub.addBonus("leo", 15 * 60_000)
        hub.addBonus("", 99)                 // sans profil : rien
        val st = hub.state()
        val mine = st.getJSONObject("counters").getJSONObject("devices").getJSONObject(BoxProtocol.fingerprint(p.id.second)).getJSONArray("leo")
        assertEquals(15 * 60_000L, mine.getLong(1))
        // Relu après redémarrage de l'appli
        val again = FamilyHub(FakePort("tel2", rules, emptyMap()).apply { prefs.putAll(p.prefs) })
        assertEquals(1, again.state().getJSONObject("counters").getJSONObject("devices").length())
    }

    @Test fun failedExchangeIsRetriedEvenAtRest() {
        // Le contrat change sur la tablette au repos alors que la TV ne répond pas encore : l'échange est retenté seul
        val tvRules = arrayOf(BoxRules(enabled = true, profiles = mutableListOf(leo(45, 1_000))))
        val tabRules = arrayOf(BoxRules(enabled = true, profiles = mutableListOf(leo(50, 2_000))))
        val tvPort = FakePort("tv", tvRules, emptyMap()); val tabPort = FakePort("tablette", tabRules, emptyMap())
        val tvFp = BoxProtocol.fingerprint(tvPort.id.second); val tabFp = BoxProtocol.fingerprint(tabPort.id.second)
        val tv = FamilyHub(tvPort); val tab = FamilyHub(tabPort)
        tv.setMembers(listOf(FamilyMember(tabFp, "Tablette de Léo", "127.0.0.1", 1)))
        val port = java.net.ServerSocket(0).use { it.localPort }   // port libre, rien n'écoute encore
        tab.setMembers(listOf(FamilyMember(tvFp, "TV", "127.0.0.1", port)))
        assertEquals(0, tab.maybeSync(false))                       // TV pas encore là : raté
        // Échec noté avec son étape (pour le journal et l'état lu par le banc), aucun envoi réussi
        assertTrue(tab.lastError(tvFp), tab.lastError(tvFp).startsWith("connexion : "))
        assertTrue(tab.lastError(tvFp).contains(" ms"))
        assertEquals(0L, tab.lastOut(tvFp))
        val server = BoxProtocol.sslContext(tvPort.id.first, tvPort.id.second).serverSocketFactory.createServerSocket() as SSLServerSocket
        server.reuseAddress = true; server.bind(InetSocketAddress("127.0.0.1", port)); server.needClientAuth = true
        val t = thread {
            runCatching {
                (server.accept() as SSLSocket).use { s ->
                    s.startHandshake()
                    val from = BoxProtocol.fingerprint(s.session.peerCertificates[0] as X509Certificate)
                    BoxProtocol.write(s.outputStream, tv.handle(BoxProtocol.LineReader(s.inputStream).next()!!, from, "127.0.0.1"))
                }
            }
        }
        assertEquals(0, tab.maybeSync(false))                       // trop tôt : on attend le délai de nouvel essai
        Thread.sleep(FamilyHub.MIN_GAP_MS + 200)
        assertEquals(1, tab.maybeSync(false))                       // au repos, sans nouveau changement : retenté et joint
        t.join(5000); server.close()
        assertEquals(50, tvRules[0].profiles[0].dailyTotalMin)
        // Envoi lancé par la tablette compté à part ; côté TV, l'échange reçu ne compte pas comme un envoi de la TV
        assertTrue(tab.lastOut(tvFp) > 0); assertEquals("", tab.lastError(tvFp))
        assertTrue(tv.lastOk(tabFp) > 0); assertEquals(0L, tv.lastOut(tabFp))
        Thread.sleep(FamilyHub.MIN_GAP_MS + 200)
        assertEquals(0, tab.maybeSync(false))                       // réussi : plus de nouvel essai
    }

    @Test fun connTraceSkipsLoopbackAndThrottles() {
        val lines = mutableListOf<String>()
        val t = ConnTrace({ lines += it }, gapMs = 10_000)
        t.note("127.0.0.1", "fermée pendant la poignée de main : SSLException", 0)    // adb, câble : jamais noté
        t.note("::ffff:127.0.0.1", "fermée pendant la poignée de main : x", 0)
        t.note(null, "refusée : trop de connexions", 0)
        assertTrue(lines.isEmpty())
        repeat(12) { t.note("10.0.2.2", "fermée pendant la poignée de main : SocketTimeoutException", 1_000L + it) }
        assertEquals(1, lines.size)                                                   // 12 connexions muettes : une ligne
        t.note("10.0.2.2", "refusée : trop de connexions (6 de cette adresse, 6 en tout)", 2_000)   // autre sorte : notée
        t.note("192.168.1.30", "fermée pendant la poignée de main : SSLException", 2_000)        // autre adresse : notée
        t.note("10.0.2.2", "fermée pendant la poignée de main : SSLException", 11_001)           // 10 s plus tard : notée
        assertEquals(4, lines.size)
        assertEquals("Connexion de 10.0.2.2 fermée pendant la poignée de main : SocketTimeoutException", lines[0])
    }
}
