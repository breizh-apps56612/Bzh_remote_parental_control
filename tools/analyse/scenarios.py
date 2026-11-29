#!/usr/bin/env python3
"""Veille de nuit : scénarios tirés au sort. La TV (appli Box) et la tablette d'un enfant (appli enfant, émulateur
téléphone) vivent une soirée de famille au hasard : contrats changés d'un côté ou de l'autre, bonus, profils, applis
ouvertes, messages, couvre-feu, appels, appareil intrus, écran mis en veille. Après chaque action, les règles qui
doivent TOUJOURS tenir sont vérifiées :
  1. les deux applis répondent (aucun plantage, protection en route) ;
  2. le temps du jour ne recule jamais ;
  3. la TV et la tablette se mettent d'accord : temps et bonus de la tablette comptés sur la TV, contrat identique ;
  4. pendant le couvre-feu, l'appli du téléphone (appels) n'est jamais recouverte ;
  5. un appareil hors famille est refusé ;
  6. la mémoire des deux applis ne s'emballe pas.

Même installation que test_famille.py (ci-emulateurs.sh, SCENARIOS=1) : TV=127.0.0.1:7363 avec ID_TV,
ENFANT=127.0.0.1:7365 avec ID_ENFANT, PH = émulateur téléphone, ADB_TV = émulateur TV.
SUITES (défaut 3) suites de ACTIONS (défaut 50) actions ; GRAINE (défaut : l'heure) : la graine de chaque suite est
écrite au journal, « GRAINE=<n> SUITES=1 » rejoue une suite rouge à l'identique.
Affiche une ligne par vérification : « OK|nom|détail », « KO|… » ou « INFO|… ».
"""
import json, os, random, re, subprocess, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import boxcli  # noqa: E402  (client de test du dépôt)

# Mêmes réglages et petits outils que test_famille.py (qu'on n'importe pas : il se lance dès qu'on l'importe)
PH = os.environ.get("PH", "emulator-5554")
ADB_TV = os.environ.get("ADB_TV", "emulator-5556")
APPAREILS = {
    "tv": (os.environ.get("TV", "127.0.0.1:7363"), os.environ.get("ID_TV", "")),
    "enfant": (os.environ.get("ENFANT", "127.0.0.1:7365"), os.environ.get("ID_ENFANT", "")),
}
APPLIS_TABLETTE = ("com.android.calendar", "com.android.calculator2", "com.android.gallery3d", "com.android.documentsui")


def ligne(etat, nom, detail=""):
    print("%s|%s|%s" % (etat, nom, str(detail).replace("|", "/").replace("\n", " ")[:170]), flush=True)


def ok(n, d=""): ligne("OK", n, d)
def ko(n, d=""): ligne("KO", n, d)
def info(n, d=""): ligne("INFO", n, d)


def vers(qui):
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


def adb(serie, *a, t=30):
    try: return subprocess.run(["adb", "-s", serie, "shell", *a], capture_output=True, timeout=t).stdout.decode(errors="replace").strip()
    except subprocess.TimeoutExpired: return ""


def sh(*a, t=30): return adb(PH, *a, t=t)


def appli_test(apps, preferees):
    return next((a for a in preferees if a in apps), next((a for a in apps if not a.startswith("fr.paul") and "settings" not in a), None))


def reveiller():
    adb(ADB_TV, "input", "keyevent", "KEYCODE_WAKEUP")
    sh("input", "keyevent", "KEYCODE_WAKEUP"); sh("svc", "power", "stayon", "true")

LEO, ZOE = "leo-scen", "zoe-scen"
SUITES = int(os.environ.get("SUITES", "3"))
ACTIONS = int(os.environ.get("ACTIONS", "50"))
GRAINE0 = int(os.environ.get("GRAINE", str(int(time.time()) % 1_000_000)))
PKG = {"tv": "fr.paul.telecommande.box", "enfant": "fr.paul.telecommande.enfant"}
SERIE = {"tv": ADB_TV, "enfant": PH}
MAX_KO = 12
echecs = []          # (graine, étape, action, règle, détail)


class Etat:
    def __init__(self):
        self.profils = {LEO: {"id": LEO, "name": "Léo", "emoji": "🦖", "dailyTotalMin": 60},
                        ZOE: {"id": ZOE, "name": "Zoé", "emoji": "🦄", "dailyTotalMin": 45}}
        self.bonus_tablette = 0      # ms de bonus accordés sur la tablette pour Léo
        self.vu = {"tv": 0, "enfant": 0}   # dernier temps du jour vu pour Léo sur chaque appareil
        self.jour = None


def statut(qui):
    return appel(qui, "status")


def usage(s, pid=LEO):
    return (s.get("profileUsage") or {}).get(pid) or {}


def ecrans(s):
    return s.get("overlays") or {}


def attendre(qui, cond, delai=20.0):
    fin, s = time.time() + delai, {}
    while time.time() < fin:
        s = statut(qui)
        try:
            if s.get("ok") and cond(s): return s, True
        except Exception: pass
        time.sleep(1)
    return s, False


def regles(qui, etat, **r):
    base = {"enabled": True, "protectSettings": False, "requestMinutes": 15, "graceMin": 0, "stillThereMin": 0,
            "showTimer": True, "profiles": list(etat.profils.values()), "defaultProfile": LEO if qui == "enfant" else ""}
    base.update(r)
    v = appel(qui, "get_rules").get("rules", {}).get("version", 0)
    return appel(qui, "set_rules", rules=dict(base, version=v + 1), base=v)


def forcer_echange():
    """Le téléphone du parent renvoie la liste de la famille : échange tout de suite (comme test_famille.py)."""
    appel("enfant", "set_family", members=[{"fp": FP["tv"], "name": "TV du salon", "host": "10.0.2.2", "port": 7364}])


def memoire(qui):
    """Mémoire de l'appli (Ko, PSS total), 0 si illisible."""
    t = adb(SERIE[qui], "dumpsys", "meminfo", PKG[qui], t=40)
    m = re.search(r"TOTAL(?: PSS)?:?\s+(\d+)", t)
    return int(m.group(1)) if m else 0


# ---------- Les actions ----------
def a_contrat(rnd, etat):
    qui = rnd.choice(["tv", "enfant"]); autre = "enfant" if qui == "tv" else "tv"
    p = dict(etat.profils[LEO]); p.update(dailyTotalMin=rnd.choice([30, 45, 60, 75, 90, 120]), rev=int(time.time() * 1000))
    etat.profils[LEO] = p
    v = appel(qui, "get_rules").get("rules", {})
    autres = [x for x in v.get("profiles", []) if x.get("id") != LEO]
    appel(qui, "set_rules", rules=dict(v, profiles=autres + [p], version=v.get("version", 0) + 1), base=v.get("version", 0))
    lire = lambda s: next((x for x in (appel(autre, "get_rules").get("rules", {}).get("profiles") or []) if x.get("id") == LEO), {})
    fin = time.time() + 25
    while time.time() < fin and lire(None).get("dailyTotalMin") != p["dailyTotalMin"]: time.sleep(1)
    return "contrat de Léo à %d min sur %s" % (p["dailyTotalMin"], qui), \
        None if lire(None).get("dailyTotalMin") == p["dailyTotalMin"] else "contrat pas repris par %s (%s)" % (autre, lire(None).get("dailyTotalMin"))


def a_bonus(rnd, etat):
    m = rnd.choice([5, 10, 15, 20])
    r = appel("enfant", "bonus", pkg="*", minutes=m)
    if r.get("ok"): etat.bonus_tablette += m * 60_000
    return "bonus +%d min sur la tablette" % m, None if r.get("ok") else "bonus refusé : %s" % json.dumps(r)[:80]


def a_profil(rnd, etat):
    pid = rnd.choice([LEO, ZOE, ""])
    r = appel("tv", "set_profile", id=pid)
    return "profil TV : %s" % (pid or "aucun"), None if r.get("ok") else "set_profile : %s" % json.dumps(r)[:80]


def a_appli(rnd, etat):
    apps = [a.get("pkg") for a in appel("enfant", "apps").get("apps", [])]
    test = appli_test(apps, APPLIS_TABLETTE)
    if not test: return "aucune appli ouvrable", None
    sh("monkey", "-p", test, "-c", "android.intent.category.LAUNCHER", "1", t=60)
    d = rnd.choice([5, 15, 30])
    time.sleep(d)
    sh("input", "keyevent", "KEYCODE_HOME")
    return "%s ouverte %d s sur la tablette" % (test, d), None


def a_message(rnd, etat):
    qui = rnd.choice(["tv", "enfant"])
    r = appel(qui, "message", title="À table !", text="Message du banc", pause=False)
    time.sleep(2)
    adb(SERIE[qui], "input", "keyevent", "KEYCODE_ENTER")   # « J'arrive ! »
    return "message sur %s" % qui, None if r.get("ok") else "message refusé : %s" % json.dumps(r)[:80]


def a_couvre_feu(rnd, etat):
    hm = sh("date", "+%H:%M")
    try: m = int(hm[:2]) * 60 + int(hm[3:5])
    except ValueError: return "heure illisible", None
    p = dict(etat.profils[LEO]); p.update(bedtimeEnabled=True, bedtimeStart=(m - 30) % 1440, bedtimeEnd=(m + 60) % 1440, rev=int(time.time() * 1000))
    etat.profils[LEO] = p
    regles("enfant", etat)
    sh("am", "start", "-a", "android.intent.action.DIAL")
    st, libre = attendre("enfant", lambda s: "dialer" in s.get("pkg", "") and not ecrans(s).get("block"), 12)
    sh("input", "keyevent", "KEYCODE_HOME")
    p = dict(p); p.update(bedtimeEnabled=False, rev=int(time.time() * 1000)); etat.profils[LEO] = p
    regles("enfant", etat)
    return "couvre-feu puis appel", None if libre else "appel recouvert pendant le couvre-feu (appli %s, blocage %s)" % (st.get("pkg"), ecrans(st).get("block"))


def a_intrus(rnd, etat):
    vers("tv")   # le téléphone de test de la TV : inconnu de la famille côté tablette
    hote, port = APPAREILS["enfant"][0].split(":"); boxcli.HOST, boxcli.PORT = hote, int(port)
    try:
        s, _ = boxcli.conn(); f = s.makefile("rwb")
        r = boxcli.send(f, "family_sync", state={"v": 1, "counters": {"day": 0, "devices": {}}, "shared": {"profiles": []}}); s.close()
    except Exception as e:
        r = {"ok": False, "error": str(e)}
    return "appareil intrus", None if not r.get("ok") else "synchro acceptée d'un appareil hors famille"


def a_veille(rnd, etat):
    sh("svc", "power", "stayon", "false"); sh("input", "keyevent", "KEYCODE_SLEEP")
    time.sleep(rnd.choice([5, 20]))
    reveiller()
    return "tablette mise en veille puis réveillée", None


ACTIONS_TIRAGE = [(a_contrat, 3), (a_bonus, 2), (a_profil, 2), (a_appli, 4), (a_message, 1), (a_couvre_feu, 1), (a_intrus, 1), (a_veille, 1)]


# ---------- Les règles qui doivent toujours tenir ----------
def verifier(etat, complet):
    """Renvoie la liste des règles cassées (texte)."""
    casse = []
    st = {q: statut(q) for q in ("tv", "enfant")}
    for q in ("tv", "enfant"):
        if not st[q].get("ok"): casse.append("%s ne répond plus : %s" % (q, json.dumps(st[q])[:80]))
    if casse: return casse
    jour = time.strftime("%Y%m%d", time.gmtime())
    if jour != etat.jour: etat.jour, etat.vu = jour, {"tv": 0, "enfant": 0}
    for q in ("tv", "enfant"):
        ms = usage(st[q]).get("ms", 0)
        if ms + 1000 < etat.vu[q]: casse.append("temps de Léo recule sur %s : %d → %d ms" % (q, etat.vu[q], ms))
        etat.vu[q] = max(etat.vu[q], ms)
    if complet:
        forcer_echange()
        tab = lambda s: usage(statut("enfant")).get("ms", 0)
        cible = tab(None)
        s, accord = attendre("tv", lambda s: usage(s).get("family", 0) + 90_000 >= cible
                             and usage(s).get("familyBonus", 0) >= etat.bonus_tablette, 25)
        if not accord:
            casse.append("TV pas d'accord avec la tablette : tablette %d ms, bonus %d ms ; TV voit %s"
                         % (cible, etat.bonus_tablette, json.dumps({k: usage(s).get(k) for k in ("family", "familyBonus")})))
    return casse


def suite(graine, n):
    rnd = random.Random(graine)
    etat = Etat()
    regles("tv", etat); regles("enfant", etat); appel("tv", "set_profile", id=LEO)
    appel("tv", "set_family", members=[{"fp": FP["enfant"], "name": "Tablette de Léo", "host": "10.0.2.2", "port": 7366}])
    forcer_echange()
    actions = [a for a, w in ACTIONS_TIRAGE for _ in range(w)]
    faites = {}
    for i in range(1, n + 1):
        action = rnd.choice(actions)
        try:
            quoi, defaut = action(rnd, etat)
        except Exception as e:
            quoi, defaut = action.__name__, "exception %s" % e
        faites[action.__name__] = faites.get(action.__name__, 0) + 1
        casse = ([defaut] if defaut else []) + verifier(etat, complet=(i % 5 == 0 or i == n))
        for c in casse: echecs.append((graine, i, quoi, c))
    return faites


# ---------- Déroulé ----------
if not APPAREILS["tv"][1] or not APPAREILS["enfant"][1]:
    info("Scénarios", "non testable : la TV ou l'appli enfant n'est pas appairée dans ce passage"); sys.exit(0)
FP = {"tv": empreinte("tv"), "enfant": empreinte("enfant")}
reveiller()
mem0 = {q: memoire(q) for q in ("tv", "enfant")}
t0, total, bilan = time.time(), 0, {}
graines = [GRAINE0 + k for k in range(SUITES)]
for g in graines:
    faites = suite(g, ACTIONS)
    total += ACTIONS
    for k, v in faites.items(): bilan[k] = bilan.get(k, 0) + v
mem1 = {q: memoire(q) for q in ("tv", "enfant")}
duree = int(time.time() - t0)
info("Scénarios : actions jouées", ", ".join("%s %d" % (k[2:], v) for k, v in sorted(bilan.items())))
if not echecs:
    ok("Scénarios tirés au sort : toutes les règles tiennent", "%d actions en %d min, graines %s" % (total, duree // 60, "/".join(map(str, graines))))
else:
    for g, i, quoi, c in echecs[:MAX_KO]:
        ko("Scénario graine %d, étape %d (%s)" % (g, i, quoi), c)
    if len(echecs) > MAX_KO: info("Scénarios", "%d autres règles cassées (voir journaux/scenarios.txt)" % (len(echecs) - MAX_KO))
for q in ("tv", "enfant"):
    if mem0[q] and mem1[q]:
        juge = ok if mem1[q] <= max(mem0[q] * 1.6, mem0[q] + 30_000) else ko
        juge("Mémoire de l'appli %s après %d actions" % ("TV" if q == "tv" else "enfant", total), "%d Mo → %d Mo" % (mem0[q] // 1024, mem1[q] // 1024))
    else:
        info("Mémoire de l'appli %s" % q, "illisible sur cet émulateur")
regles("tv", Etat(), enabled=False, profiles=[]); regles("enfant", Etat(), enabled=False, profiles=[], defaultProfile="")
appel("tv", "set_family", members=[]); appel("enfant", "set_family", members=[])
sh("svc", "power", "stayon", "false")
