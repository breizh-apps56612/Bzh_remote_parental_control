#!/usr/bin/env python3
"""Banc : la famille. La TV (appli Box) et la tablette d'un enfant (appli enfant, sur l'émulateur téléphone) partagent
directement entre elles le contrat et le temps du jour de l'enfant, sans le téléphone du parent.

Prérequis (ci-emulateurs.sh, zone famille) : les deux applis installées et appairées, chacune avec son téléphone de test :
  TV=127.0.0.1:7363 avec ID_TV, ENFANT=127.0.0.1:7365 avec ID_ENFANT (adb forward), PH = émulateur téléphone, OUT = résultats.
Entre elles, les deux applis se joignent par les redirections console des émulateurs : 10.0.2.2:7364 → TV et
10.0.2.2:7366 → appli enfant. Affiche une ligne par vérification : « OK|nom|détail », « KO|… » ou « INFO|… ».

« test_famille.py vitrine » (branches vitrine/…) : prend à la place les captures du site, la TV et la tablette de Léo
affichant le même temps restant (ADB_TV = émulateur TV, CAPTURES = dossier des captures).
"""
import hashlib, json, os, subprocess, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import boxcli  # noqa: E402  (client de test du dépôt)

PH = os.environ.get("PH", "emulator-5554")
ADB_TV = os.environ.get("ADB_TV", "emulator-5556")
APPAREILS = {
    "tv": (os.environ.get("TV", "127.0.0.1:7363"), os.environ.get("ID_TV", "")),
    "enfant": (os.environ.get("ENFANT", "127.0.0.1:7365"), os.environ.get("ID_ENFANT", "")),
}
LEO = "leo-famille"
APPLIS_TABLETTE = ("com.android.calendar", "com.android.calculator2", "com.android.gallery3d", "com.android.documentsui")


def ligne(etat, nom, detail=""):
    print("%s|%s|%s" % (etat, nom, str(detail).replace("|", "/").replace("\n", " ")[:170]), flush=True)


ROUGES = []


def ok(n, d=""): ligne("OK", n, d)
def ko(n, d=""): ROUGES.append(n); ligne("KO", n, d)
def info(n, d=""): ligne("INFO", n, d)
def verdict(cond, n, d_ok="", d_ko=""): ok(n, d_ok) if cond else ko(n, d_ko)


def vers(qui):
    """Le client de test parle à la TV ou à l'appli enfant, avec le bon téléphone de test."""
    hote, ident = APPAREILS[qui]
    boxcli.HOST, port = hote.split(":"); boxcli.PORT = int(port)
    boxcli.CERT, boxcli.KEY = os.path.join(ident, "c.pem"), os.path.join(ident, "k.pem")


def appel(qui, cmd, **p):
    vers(qui)
    try: return boxcli.call(cmd, **p)
    except Exception as e: return {"ok": False, "error": "%s" % e}


def empreinte(qui):
    vers(qui)
    try:
        s, fp = boxcli.conn(); s.close(); return fp
    except Exception: return ""


def attendre(qui, cond, delai=25.0):
    fin, s = time.time() + delai, {}
    while time.time() < fin:
        s = appel(qui, "status")
        try:
            if s.get("ok") and cond(s): return s, True
        except Exception: pass
        time.sleep(1)
    return s, False


def regles(qui, profils, **r):
    base = {"enabled": True, "protectSettings": False, "requestMinutes": 15, "graceMin": 0, "stillThereMin": 0, "showTimer": True,
            "profiles": profils, "defaultProfile": LEO}
    base.update(r)
    v = appel(qui, "get_rules").get("rules", {}).get("version", 0)
    return appel(qui, "set_rules", rules=dict(base, version=v + 1), base=v)


def leo(qui):
    return next((p for p in appel(qui, "get_rules").get("rules", {}).get("profiles", []) if p.get("id") == LEO), {})


def usage(qui, s=None):
    s = s or appel(qui, "status")
    return (s.get("profileUsage") or {}).get(LEO) or {}


def minutes_poussees(qui, delai=15.0, cond=lambda e: True):
    """Abonné comme le téléphone du parent : premier événement « minutes » qui remplit [cond] (ou None)."""
    import select
    vers(qui)
    fin = time.time() + delai; buf = b""
    try:
        s, _ = boxcli.conn(); s.sendall(b'{"id":"1","cmd":"subscribe"}\n')
        while time.time() < fin:
            if not s.pending() and not select.select([s], [], [], 1.0)[0]: continue
            d = s.recv(65536)
            if not d: break
            buf += d
            while b"\n" in buf:
                l, buf = buf.split(b"\n", 1)
                try: e = json.loads(l)
                except ValueError: continue
                if e.get("event") == "minutes" and cond(e): s.close(); return e
        s.close()
    except Exception: pass
    return None


def adb(serie, *a, t=30):
    try: return subprocess.run(["adb", "-s", serie, "shell", *a], capture_output=True, timeout=t).stdout.decode(errors="replace").strip()
    except subprocess.TimeoutExpired: return ""


def sh(*a, t=30): return adb(PH, *a, t=t)


def appli_test(apps, preferees):
    """Une appli ouvrable qui compte comme du temps d'écran (pas les nôtres, ni les réglages)."""
    return next((a for a in preferees if a in apps), next((a for a in apps if not a.startswith("fr.paul") and "settings" not in a), None))


def reveiller():
    """Écrans allumés pendant la famille : un appareil en veille n'échange qu'au réveil (voulu), le banc attendrait."""
    adb(ADB_TV, "input", "keyevent", "KEYCODE_WAKEUP")
    sh("input", "keyevent", "KEYCODE_WAKEUP"); sh("svc", "power", "stayon", "true")


def capture(serie, nom):
    chemin = os.path.join(os.environ.get("CAPTURES", "."), nom + ".png")
    try:
        with open(chemin, "wb") as f: subprocess.run(["adb", "-s", serie, "exec-out", "screencap", "-p"], stdout=f, timeout=30)
    except (OSError, subprocess.TimeoutExpired): return ""
    return nom if os.path.getsize(chemin) > 10_000 else ""


def vitrine():
    """Captures du site : Léo a regardé la TV puis pris sa tablette ; les deux affichent le même temps restant."""
    tv = ADB_TV
    if not (appel("tv", "status").get("ok") and appel("enfant", "status").get("ok")):
        info("Vitrine", "non faite : la TV ou l'appli enfant n'est pas appairée dans ce passage"); return
    reveiller()
    fp_tv, fp_enfant = empreinte("tv"), empreinte("enfant")
    now = int(time.time() * 1000)
    leo = {"id": "leo", "name": "Léo", "emoji": "🦖", "dailyTotalMin": 60, "rev": now}
    profils = [leo, {"id": "zoe", "name": "Zoé", "emoji": "🦄", "dailyTotalMin": 45, "rev": now},
               {"id": "parents", "name": "Parents", "emoji": "👑", "unlimited": True, "rev": now}]
    h = adb(tv, "date", "+%H")
    heure = int(h) if h.isdigit() else 12
    soir = {"bedtimeEnabled": True, "bedtimeStart": 21 * 60, "bedtimeEnd": 7 * 60} if 7 <= heure < 20 else {}
    pin = hashlib.sha256(b"telecommande-pin:1234").hexdigest()   # code parent du banc (comme test_code_parent.py)
    appel("tv", "set_profile", id="leo")   # avant les règles : sinon « Qui regarde ? » s'ouvrirait tout de suite, avec le temps d'avant
    regles("tv", profils, showTimer=False, defaultProfile="", pinHash=pin, **soir)
    regles("enfant", [leo], showTimer=False, defaultProfile="leo", **soir)
    famille_tv = [{"fp": fp_enfant, "name": "Tablette de Léo", "host": "10.0.2.2", "port": 7366}]
    famille_enfant = [{"fp": fp_tv, "name": "TV du salon", "host": "10.0.2.2", "port": 7364}]
    appel("tv", "set_family", members=famille_tv); appel("enfant", "set_family", members=famille_enfant)
    attendre("enfant", lambda s: any(m.get("last", 0) > 0 for m in (s.get("family") or {}).get("members", [])))
    # Léo regarde la TV, puis joue sur sa tablette (en même temps ici, pour gagner du temps)
    app_tv = appli_test([a.get("pkg") for a in appel("tv", "apps").get("apps", [])], ("com.google.android.youtube.tv", "com.android.tv"))
    if app_tv: appel("tv", "launch", pkg=app_tv)
    app = appli_test([a.get("pkg") for a in appel("enfant", "apps").get("apps", [])], APPLIS_TABLETTE)
    if app: sh("monkey", "-p", app, "-c", "android.intent.category.LAUNCHER", "1", t=60)
    time.sleep(150)
    adb(tv, "input", "keyevent", "KEYCODE_HOME"); sh("input", "keyevent", "KEYCODE_HOME")
    appel("tv", "set_family", members=famille_tv); appel("enfant", "set_family", members=famille_enfant)   # échange tout de suite
    minutes = lambda ms: (ms + 59_999) // 60_000   # comme RulesEngine.fmt
    reste = lambda qui: ((appel(qui, "status").get("profileUsage") or {}).get("leo") or {})
    fin, u_tv, u_en = time.time() + 40, {}, {}
    while time.time() < fin:
        u_tv, u_en = reste("tv"), reste("enfant")
        if u_tv.get("left", -1) > 0 and minutes(u_tv["left"]) == minutes(u_en.get("left", -1)) and u_tv.get("family", 0) > 0 and u_en.get("family", 0) > 0: break
        time.sleep(2)
    info("Vitrine : temps de Léo", "TV %d s (%s) · tablette %d s (%s)" % (u_tv.get("ms", 0) // 1000, app_tv, u_en.get("ms", 0) // 1000, app))
    # La TV demande « Qui regarde ? » (aucun profil actif) ; la tablette montre « Mon contrat », en format tablette
    appel("tv", "set_profile", id="")
    _, qui = attendre("tv", lambda s: (s.get("badge") or {}).get("who"), 15)
    hhmm = adb(tv, "date", "+%H%M") or "1730"
    sh("wm", "size", "1080x1728"); sh("wm", "density", "320")
    sh("cmd", "overlay", "enable", "com.android.internal.systemui.navbar.gestural")   # barre de gestes, comme une tablette récente
    sh("settings", "put", "global", "sysui_demo_allowed", "1")
    for c in (["enter"], ["clock", "-e", "hhmm", hhmm], ["battery", "-e", "level", "100", "-e", "plugged", "false"],
              ["network", "-e", "wifi", "show", "-e", "level", "4", "-e", "mobile", "hide"], ["notifications", "-e", "visible", "false"]):
        sh("am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", *c)
    sh("monkey", "-p", "fr.paul.telecommande.enfant", "-c", "android.intent.category.LAUNCHER", "1", t=60)
    time.sleep(6)
    noms = [n for n in (capture(tv, "vitrine-tv"), capture(PH, "vitrine-tablette")) if n]
    l_tv, l_en = reste("tv").get("left", -1), reste("enfant").get("left", -1)
    verdict(qui and l_tv > 0 and minutes(l_tv) == minutes(l_en) and len(noms) == 2, "Vitrine : même temps restant sur la TV et la tablette",
            "Encore %d min des deux côtés · captures %s" % (minutes(l_tv), ", ".join(noms)),
            "« Qui regarde ? » %s · TV %d ms · tablette %d ms · captures %s" % (qui, l_tv, l_en, noms))
    sh("am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "exit")
    sh("cmd", "overlay", "enable", "com.android.internal.systemui.navbar.threebutton")
    sh("wm", "size", "reset"); sh("wm", "density", "reset"); sh("input", "keyevent", "KEYCODE_HOME"); sh("svc", "power", "stayon", "false")
    appel("tv", "set_family", members=[]); appel("enfant", "set_family", members=[])
    regles("enfant", [], enabled=False, defaultProfile=""); regles("tv", [], enabled=False, defaultProfile="")


if sys.argv[1:] == ["vitrine"]:
    vitrine(); sys.exit(0)


# ---------- 0. Les deux applis sont appairées ----------
if not (appel("tv", "status").get("ok") and appel("enfant", "status").get("ok")):
    info("Famille", "non testable : la TV ou l'appli enfant n'est pas appairée dans ce passage")
    sys.exit(0)
fp_tv, fp_enfant = empreinte("tv"), empreinte("enfant")
reveiller()

# ---------- 1. Même enfant des deux côtés, puis la famille donnée par le parent ----------
now = int(time.time() * 1000)
profil = {"id": LEO, "name": "Léo", "emoji": "🦖", "dailyTotalMin": 60, "rev": now - 60_000}
r1 = regles("tv", [profil]); r2 = regles("enfant", [profil])
appel("tv", "set_profile", id=LEO)
verdict(r1.get("ok") and r2.get("ok"), "Famille : Léo réglé sur la TV et sur sa tablette", "60 min par jour", "%s / %s" % (json.dumps(r1)[:60], json.dumps(r2)[:60]))
f1 = appel("tv", "set_family", members=[{"fp": fp_enfant, "name": "Tablette de Léo", "host": "10.0.2.2", "port": 7366}])
f2 = appel("enfant", "set_family", members=[{"fp": fp_tv, "name": "TV du salon", "host": "10.0.2.2", "port": 7364}])
verdict(f1.get("members") == 1 and f2.get("members") == 1, "Famille : chaque appareil reçoit l'autre", "",
        "%s / %s" % (json.dumps(f1)[:70], json.dumps(f2)[:70]))
_, joint1 = attendre("enfant", lambda s: any(m.get("last", 0) > 0 for m in (s.get("family") or {}).get("members", [])))
verdict(joint1, "Famille : la tablette joint la TV directement", "TLS des deux côtés, empreintes vérifiées", "aucun échange réussi")
_, joint2 = attendre("tv", lambda s: any(m.get("last", 0) > 0 for m in (s.get("family") or {}).get("members", [])))
verdict(joint2, "Famille : la TV joint la tablette directement", "", "aucun échange réussi")
# « last » compte aussi les échanges lancés par l'autre appareil : la tablette pouvait paraître jointe alors que ses
# propres envois à la TV échouaient tous (tests ciblés rouges depuis le 02/12). « out » : échange lancé par l'appareil
# lui-même et réussi ; « error » : étape et cause du dernier échec (correction du 12/12/2026).
def envoi_reussi(qui):
    return lambda s: any(m.get("out", 0) > 0 for m in (s.get("family") or {}).get("members", []))
def derniere_erreur(s):
    return "; ".join("%s : %s" % (m.get("name"), m.get("error") or "pas d'erreur notée") for m in (s.get("family") or {}).get("members", []))
st, out1 = attendre("enfant", envoi_reussi("enfant"))
verdict(out1, "Famille : la tablette envoie elle-même à la TV", "échange lancé par la tablette, réussi",
        "aucun échange lancé par la tablette n'a abouti (%s)" % derniere_erreur(st)[:160])
st, out2 = attendre("tv", envoi_reussi("tv"))
verdict(out2, "Famille : la TV envoie elle-même à la tablette", "échange lancé par la TV, réussi",
        "aucun échange lancé par la TV n'a abouti (%s)" % derniere_erreur(st)[:160])

# ---------- 2. Contrat : changé d'un côté, repris de l'autre (le plus récent gagne) ----------
v = appel("tv", "get_rules").get("rules", {})
p = leo("tv"); p.update(dailyTotalMin=45, rev=int(time.time() * 1000))
appel("tv", "set_rules", rules=dict(v, profiles=[p], version=v.get("version", 0) + 1), base=v.get("version", 0))
fin = time.time() + 25
while time.time() < fin and leo("enfant").get("dailyTotalMin") != 45: time.sleep(1)
verdict(leo("enfant").get("dailyTotalMin") == 45, "Famille : contrat changé pour la TV, repris par la tablette", "45 min par jour",
        "tablette : %s min" % leo("enfant").get("dailyTotalMin"))
v = appel("enfant", "get_rules").get("rules", {})
p = leo("enfant"); p.update(dailyTotalMin=50, rev=int(time.time() * 1000))
appel("enfant", "set_rules", rules=dict(v, profiles=[p], version=v.get("version", 0) + 1), base=v.get("version", 0))
fin = time.time() + 25
while time.time() < fin and leo("tv").get("dailyTotalMin") != 50: time.sleep(1)
verdict(leo("tv").get("dailyTotalMin") == 50, "Famille : contrat changé pour la tablette, repris par la TV", "50 min par jour",
        "TV : %s min" % leo("tv").get("dailyTotalMin"))

# ---------- 3. Temps du jour : un seul temps d'écran ----------
appel("enfant", "bonus", pkg="*", minutes=20)
st, vu = attendre("tv", lambda s: usage("tv", s).get("familyBonus", 0) >= 20 * 60_000)
verdict(vu, "Famille : bonus accordé sur la tablette, compté sur la TV", "+20 min pour Léo", "TV : %s" % json.dumps(usage("tv", st))[:120])
test = appli_test([a.get("pkg") for a in appel("enfant", "apps").get("apps", [])], APPLIS_TABLETTE)
if test:
    sh("monkey", "-p", test, "-c", "android.intent.category.LAUNCHER", "1", t=60)
    time.sleep(40)
    appel("enfant", "set_family", members=[{"fp": fp_tv, "name": "TV du salon", "host": "10.0.2.2", "port": 7364}])   # échange tout de suite
    st, vu = attendre("tv", lambda s: usage("tv", s).get("family", 0) >= 20_000)
    u = usage("tv", st)
    verdict(vu, "Famille : temps passé sur la tablette compté sur la TV", "%d s sur la tablette · %s" % (u.get("family", 0) // 1000, json.dumps(u.get("familyDetail"))),
            "TV : %s" % json.dumps(u)[:120])
    sh("input", "keyevent", "KEYCODE_HOME")
else:
    info("Famille : temps passé sur la tablette", "non testable : aucune appli ouvrable sur l'émulateur")

# ---------- 3b. En direct : la TV pousse ses minutes au téléphone abonné, total de la famille compris ----------
ev = minutes_poussees("tv", 15, lambda e: (e.get("usage") or {}).get(LEO) is not None)
verdict(ev is not None, "Direct : la TV pousse ses minutes dès l'abonnement", "événement « minutes » en moins de 15 s", "aucun événement « minutes »")
if ev:
    u = ev["usage"][LEO]
    verdict(u.get("familyBonus", 0) >= 20 * 60_000 and u.get("left", -1) >= 0, "Direct : total de la famille juste",
            "bonus de la tablette compris · encore %d min" % (u.get("left", 0) // 60_000), json.dumps(u)[:120])
ev = minutes_poussees("enfant", 15, lambda e: (e.get("usage") or {}).get(LEO) is not None)
verdict(ev is not None, "Direct : la tablette pousse ses minutes dès l'abonnement", "", "aucun événement « minutes »")

# ---------- 3c. Historique : séances depuis le curseur, accusé de réception, rien d'envoyé deux fois ----------
for qui, nom in (("tv", "la TV"), ("enfant", "la tablette")):
    h = appel(qui, "history", after=0)
    seances = h.get("sessions") or []
    verdict(h.get("ok") and isinstance(h.get("sessions"), list), "Historique : %s donne ses séances au téléphone" % nom,
            "%d séance(s) finie(s)%s" % (len(seances), " + 1 en cours" if h.get("open") else ""), json.dumps(h)[:120])
    if seances:
        upto = max(x[0] for x in seances)
        appel(qui, "history_ack", upto=upto)
        h2 = appel(qui, "history", after=upto)
        verdict(h2.get("acked") == upto and all(x[0] > upto for x in h2.get("sessions") or []),
                "Historique : %s garde l'accusé, rien de renvoyé deux fois" % nom, "jusqu'à la séance %d" % upto, json.dumps(h2)[:120])

# ---------- 4. Sécurité : un appareil hors famille ne s'invite pas ----------
vers("tv")   # téléphone de test de la TV : inconnu de l'appli enfant
hote, port = APPAREILS["enfant"][0].split(":"); boxcli.HOST, boxcli.PORT = hote, int(port)
try:
    s, _ = boxcli.conn(); f = s.makefile("rwb")
    r = boxcli.send(f, "family_sync", state={"v": 1, "counters": {"day": 0, "devices": {}}, "shared": {"profiles": []}}); s.close()
except Exception as e:
    r = {"ok": False, "error": str(e)}
verdict(not r.get("ok"), "Famille : synchro refusée à un appareil hors famille", r.get("error", "")[:60], json.dumps(r)[:120])

# ---------- 4b. Enfant ajouté sur la TV : il arrive sur la tablette partagée, et son retrait aussi ----------
v = appel("enfant", "get_rules").get("rules", {})
appel("enfant", "set_rules", rules=dict(v, defaultProfile="", version=v.get("version", 0) + 1), base=v.get("version", 0))   # tablette partagée
v = appel("tv", "get_rules").get("rules", {})
zoe = {"id": "zoe", "name": "Zoé", "emoji": "🦄", "dailyTotalMin": 45, "rev": int(time.time() * 1000)}
appel("tv", "set_rules", rules=dict(v, profiles=[leo("tv"), zoe], version=v.get("version", 0) + 1), base=v.get("version", 0))
appel("tv", "set_family", members=[{"fp": fp_enfant, "name": "Tablette de Léo", "host": "10.0.2.2", "port": 7366}])   # échange tout de suite
a_zoe = lambda: any(p.get("id") == "zoe" for p in appel("enfant", "get_rules").get("rules", {}).get("profiles", []))
fin = time.time() + 25
while time.time() < fin and not a_zoe(): time.sleep(1)
verdict(a_zoe(), "Famille : enfant ajouté sur la TV, présent sur la tablette", "Zoé reçue sans « À qui est cet appareil ? »",
        "tablette : %s" % [p.get("id") for p in appel("enfant", "get_rules").get("rules", {}).get("profiles", [])])
v = appel("tv", "get_rules").get("rules", {})
appel("tv", "set_rules", rules=dict(v, profiles=[leo("tv")], removedProfiles={"zoe": int(time.time() * 1000)},
                                     version=v.get("version", 0) + 1), base=v.get("version", 0))
appel("tv", "set_family", members=[{"fp": fp_enfant, "name": "Tablette de Léo", "host": "10.0.2.2", "port": 7366}])
fin = time.time() + 25
while time.time() < fin and a_zoe(): time.sleep(1)
verdict(not a_zoe(), "Famille : enfant retiré sur la TV, retiré de la tablette", "", "Zoé toujours sur la tablette")

journal_tv = appel("tv", "box_log", max=400_000).get("log", "")
verdict("Annoncée sur le Wi-Fi" in journal_tv, "Famille : la TV s'annonce sur le Wi-Fi", "retrouvée par son empreinte si son adresse change",
        "pas d'annonce au journal de la TV")

# Un rouge : les derniers échanges de la famille notés par chaque appareil (joint, injoignable, contrat repris), pour la cause
if ROUGES:
    for qui, nom in (("tv", "TV"), ("enfant", "tablette")):
        # FAMILLE : échanges (joint, injoignable avec l'étape et la cause) ; RÉSEAU : connexions refusées ou coupées côté serveur
        lignes = [l.strip() for l in appel(qui, "box_log", max=400_000).get("log", "").splitlines()
                  if "amille" in l or "FAMILLE" in l or "[RÉSEAU] Connexion de" in l]
        for l in lignes[-12:] or ["rien au journal"]: info("Famille : journal (%s)" % nom, l)

# ---------- 5. Appareil retiré de la famille : chacun reprend son propre temps ----------
appel("enfant", "set_family", members=[])
st, seul = attendre("enfant", lambda s: not (s.get("family") or {}).get("members") and usage("enfant", s).get("family", 0) == 0, 10)
verdict(seul, "Famille : appareil retiré, son temps ne compte plus", "", "tablette : %s" % json.dumps(usage("enfant", st))[:120])
appel("tv", "set_family", members=[])
regles("enfant", [], enabled=False, defaultProfile="")
regles("tv", [], enabled=False, defaultProfile="")
sh("svc", "power", "stayon", "false")
