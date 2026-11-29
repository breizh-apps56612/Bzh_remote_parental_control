#!/usr/bin/env python3
"""Banc : la famille. La TV (appli Box) et la tablette d'un enfant (appli enfant, sur l'émulateur téléphone) partagent
directement entre elles le contrat et le temps du jour de l'enfant, sans le téléphone du parent.

Prérequis (ci-emulateurs.sh, zone famille) : les deux applis installées et appairées, chacune avec son téléphone de test :
  TV=127.0.0.1:7363 avec ID_TV, ENFANT=127.0.0.1:7365 avec ID_ENFANT (adb forward), PH = émulateur téléphone, OUT = résultats.
Entre elles, les deux applis se joignent par les redirections console des émulateurs : 10.0.2.2:7364 → TV et
10.0.2.2:7366 → appli enfant. Affiche une ligne par vérification : « OK|nom|détail », « KO|… » ou « INFO|… ».
"""
import json, os, subprocess, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import boxcli  # noqa: E402  (client de test du dépôt)

PH = os.environ.get("PH", "emulator-5554")
APPAREILS = {
    "tv": (os.environ.get("TV", "127.0.0.1:7363"), os.environ.get("ID_TV", "")),
    "enfant": (os.environ.get("ENFANT", "127.0.0.1:7365"), os.environ.get("ID_ENFANT", "")),
}
LEO = "leo-famille"


def ligne(etat, nom, detail=""):
    print("%s|%s|%s" % (etat, nom, str(detail).replace("|", "/").replace("\n", " ")[:170]), flush=True)


def ok(n, d=""): ligne("OK", n, d)
def ko(n, d=""): ligne("KO", n, d)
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


def sh(*a, t=30):
    try: return subprocess.run(["adb", "-s", PH, "shell", *a], capture_output=True, timeout=t).stdout.decode(errors="replace").strip()
    except subprocess.TimeoutExpired: return ""


# ---------- 0. Les deux applis sont appairées ----------
if not (appel("tv", "status").get("ok") and appel("enfant", "status").get("ok")):
    info("Famille", "non testable : la TV ou l'appli enfant n'est pas appairée dans ce passage")
    sys.exit(0)
fp_tv, fp_enfant = empreinte("tv"), empreinte("enfant")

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
apps = [a.get("pkg") for a in appel("enfant", "apps").get("apps", [])]
test = next((a for a in ("com.android.calendar", "com.android.calculator2", "com.android.gallery3d", "com.android.documentsui") if a in apps),
            next((a for a in apps if not a.startswith("fr.paul")), None))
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

# ---------- 4. Sécurité : un appareil hors famille ne s'invite pas ----------
vers("tv")   # téléphone de test de la TV : inconnu de l'appli enfant
hote, port = APPAREILS["enfant"][0].split(":"); boxcli.HOST, boxcli.PORT = hote, int(port)
try:
    s, _ = boxcli.conn(); f = s.makefile("rwb")
    r = boxcli.send(f, "family_sync", state={"v": 1, "counters": {"day": 0, "devices": {}}, "shared": {"profiles": []}}); s.close()
except Exception as e:
    r = {"ok": False, "error": str(e)}
verdict(not r.get("ok"), "Famille : synchro refusée à un appareil hors famille", r.get("error", "")[:60], json.dumps(r)[:120])

# ---------- 5. Appareil retiré de la famille : chacun reprend son propre temps ----------
appel("enfant", "set_family", members=[])
st, seul = attendre("enfant", lambda s: not (s.get("family") or {}).get("members") and usage("enfant", s).get("family", 0) == 0, 10)
verdict(seul, "Famille : appareil retiré, son temps ne compte plus", "", "tablette : %s" % json.dumps(usage("enfant", st))[:120])
appel("tv", "set_family", members=[])
regles("enfant", [], enabled=False, defaultProfile="")
regles("tv", [], enabled=False, defaultProfile="")
