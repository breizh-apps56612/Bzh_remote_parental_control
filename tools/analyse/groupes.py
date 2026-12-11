#!/usr/bin/env python3
"""Veille de nuit : groupes d'appareils synchronisés, passés au crible.

Chaque groupe est une vraie maison en miniature : jusqu'à quatre émulateurs démarrés ensemble sur la même machine GitHub
(TV avec l'appli Box, tablette partagée, téléphone de Léo, téléphone de Zoé, avec l'appli enfant), reliés entre eux
comme sur un Wi-Fi (redirections 10.0.2.2:<port>), et un ou deux téléphones de parent (téléphones de test, boxcli).

    python3 -I groupes.py matrice [essai]   → JSON de la matrice GitHub (un groupe par machine) ; essai : 2 groupes
    python3 -I groupes.py                   → passe le groupe GROUPE au crible (lancé par groupes-emu.sh)

Entrées du crible (groupes-emu.sh) : GROUPE (clé), APPAREILS (JSON : role, serie, local = adb forward vers le 7363 de
l'appli, vu comme 127.0.0.1 ; port = redirection console, vue par les autres émulateurs à 10.0.2.2:<port>),
ID_A, ID_B (dossiers des certificats des téléphones de test des parents, effacés par le banc), OUT (résultats).
Affiche une ligne par vérification : « OK|nom|détail », « KO|… » ou « INFO|… ».

Le crible, sur chaque groupe : appairage (ordre propre au groupe), famille donnée par le parent, liaison directe de
chaque appareil avec chacun des autres, contrat changé depuis CHAQUE appareil et repris partout, téléphone d'un enfant
qui ne porte que lui, bonus, temps d'écran cumulé (quota global), quota épuisé partout, demande de temps en plus
accordée par le parent, deux enfants séparés, appareil coupé du réseau puis revenu, appli arrêtée puis relancée,
appareil redémarré, deux parents qui modifient en même temps, appareil intrus refusé, passage de minuit.
Après chaque étape, ce qui doit TOUJOURS tenir : tous les appareils répondent, le temps du jour ne recule jamais.
"""
import hashlib, html, json, os, re, shutil, subprocess, sys, threading, time

# ---------- Les groupes ----------
# Rôles : tv (appli Box), tablette (appli enfant, écran partagé : tous les enfants), tel-leo / tel-zoe (appli enfant,
# téléphone d'un enfant : il ne porte que lui). « parents » : 1 ou 2 téléphones de test. L'ordre des appareils est
# l'ordre d'appairage (varié exprès d'un groupe à l'autre).
GROUPES = [
    {"cle": "g1-leo", "nom": "Parent + téléphone de Léo", "appareils": ["tel-leo"], "parents": 1},
    {"cle": "g2-tablette", "nom": "Parent + tablette partagée", "appareils": ["tablette"], "parents": 1},
    {"cle": "g3-tv", "nom": "Parent + TV", "appareils": ["tv"], "parents": 1},
    {"cle": "g4-tv-tablette", "nom": "Parent + TV + tablette", "appareils": ["tablette", "tv"], "parents": 1},
    {"cle": "g5-tv-leo", "nom": "Parent + TV + téléphone de Léo", "appareils": ["tv", "tel-leo"], "parents": 1},
    {"cle": "g6-tablette-leo", "nom": "Parent + tablette + téléphone de Léo (sans TV)", "appareils": ["tel-leo", "tablette"], "parents": 1},
    {"cle": "g7-famille", "nom": "Parent + TV + tablette + téléphone de Léo", "appareils": ["tv", "tablette", "tel-leo"], "parents": 1},
    {"cle": "g8-deux-parents", "nom": "Deux parents + TV + téléphone de Léo", "appareils": ["tel-leo", "tv"], "parents": 2},
    {"cle": "g9-deux-enfants", "nom": "Parent + TV + téléphones de Léo et de Zoé", "appareils": ["tv", "tel-leo", "tel-zoe"], "parents": 1},
]
ESSAI = ("g5-tv-leo", "g7-famille")   # branches veille/… : essai réduit


def matrice(essai=False):
    g = [x for x in GROUPES if not essai or x["cle"] in ESSAI]
    return {"include": [{"cle": x["cle"], "nom": x["nom"], "appareils": ",".join(x["appareils"]), "parents": x["parents"]} for x in g]}


if __name__ == "__main__" and sys.argv[1:2] == ["matrice"]:
    print(json.dumps(matrice(sys.argv[2:3] == ["essai"]), ensure_ascii=False)); sys.exit(0)

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import boxcli, lire_code  # noqa: E402  (outils du dépôt : téléphone de test, lecture du code d'appairage)

OUT = os.environ.get("OUT", ".")
GROUPE = next((g for g in GROUPES if g["cle"] == os.environ.get("GROUPE")), None)
APPAREILS = json.loads(os.environ.get("APPAREILS") or "[]")
PARENT = json.loads(os.environ.get("PARENT") or "null")          # émulateur du téléphone du parent (vraie appli), ou rien
WIFI = os.environ.get("WIFI_PARTAGE") == "1"                       # Wi-Fi partagé entre émulateurs (émulateur 36.5+)
PARENTS = {"A": os.environ.get("ID_A", "/tmp/id-parent-a"), "B": os.environ.get("ID_B", "/tmp/id-parent-b")}
INTRUS = PARENTS["A"] + "-intrus"
PIN_HASH = hashlib.sha256(b"telecommande-pin:1234").hexdigest()   # code parent du banc
NOMS = {"tv": "TV du salon", "tablette": "Tablette partagée", "tel-leo": "Téléphone de Léo", "tel-zoe": "Téléphone de Zoé"}
ENFANTS = {"leo": ("Léo", "🦖", 60), "zoe": ("Zoé", "🦄", 45)}
APPLIS = ("com.android.calendar", "com.android.calculator2", "com.android.gallery3d", "com.android.documentsui",
          "com.google.android.youtube.tv", "com.android.tv", "com.android.tv.settings")


PROTOCOLE = [False]   # étape pas encore manipulée comme un humain : « (par le protocole) » ajouté au nom (carnet des bancs)


def ligne(etat, nom, detail=""):
    if PROTOCOLE[0] and etat in ("OK", "KO") and "(par le protocole)" not in nom: nom += " (par le protocole)"
    print("%s|%s|%s" % (etat, nom, str(detail).replace("|", "/").replace("\n", " ")[:170]), flush=True)


def ok(n, d=""): ligne("OK", n, d)
def ko(n, d=""): ligne("KO", n, d)
def info(n, d=""): ligne("INFO", n, d)
def verdict(cond, n, d_ok="", d_ko=""): ok(n, d_ok) if cond else ko(n, d_ko)


# ---------- Les appareils du groupe ----------
class Appareil:
    def __init__(self, a):
        self.role, self.serie, self.local, self.port = a["role"], a.get("serie", ""), a.get("local", ""), int(a.get("port", 0))
        self.ip = a.get("ip", "")
        self.nom = NOMS.get(self.role, self.role)
        self.tv = self.role == "tv"
        self.pkg = "fr.paul.telecommande.box" if self.tv else "fr.paul.telecommande.enfant"
        self.fp = ""
        self.parents = set()   # parents appairés

    # Enfants portés : la TV et la tablette sont des écrans de famille (tous les enfants du groupe) ; le téléphone d'un
    # enfant ne porte que lui.
    def enfants(self, du_groupe):
        if self.role in ("tv", "tablette"): return list(du_groupe)
        return [self.role.split("-", 1)[1]]

    def partage(self): return self.role in ("tv", "tablette")

    def __repr__(self): return self.nom


APP = [Appareil(a) for a in APPAREILS]
def _enfants_du_groupe():
    e = set()
    for a in APP:
        if a.role == "tablette": e |= {"leo", "zoe"}
        elif a.role.startswith("tel-"): e.add(a.role.split("-", 1)[1])
    return sorted(e or {"leo"})


ENFANTS_GROUPE = _enfants_du_groupe()


def vers(a, qui="A"):
    boxcli.HOST, p = a.local.split(":"); boxcli.PORT = int(p)
    ident = INTRUS if qui == "intrus" else PARENTS[qui]
    boxcli.ID = ident; boxcli.CERT, boxcli.KEY = os.path.join(ident, "c.pem"), os.path.join(ident, "k.pem")
    boxcli.ensure_id()


VERROU = threading.Lock()


def appel(a, cmd, qui="A", **p):
    with VERROU:   # boxcli garde l'appareil et le parent dans des variables globales
        vers(a, qui)
        try:
            s, _ = boxcli.conn()
        except Exception as e:
            return {"ok": False, "error": "connexion : %s" % e}
    try:
        f = s.makefile("rwb")
        return boxcli.send(f, cmd, **p)
    except Exception as e:
        return {"ok": False, "error": "%s" % e}
    finally:
        s.close()


def empreinte(a):
    with VERROU:
        vers(a)
        try:
            s, fp = boxcli.conn(); s.close(); return fp
        except Exception: return ""


def adb(a, *args, t=30):
    try: return subprocess.run(["adb", "-s", a.serie, *args], capture_output=True, timeout=t).stdout
    except (subprocess.TimeoutExpired, OSError): return b""


def sh(a, *args, t=30): return adb(a, "shell", *args, t=t).decode(errors="replace").replace("\r", "").strip()


def capture(a, nom):
    p = os.path.join(OUT, "captures", "%s-%s.png" % (a.role, nom))
    try:
        with open(p, "wb") as f: f.write(adb(a, "exec-out", "screencap", "-p"))
    except OSError: pass
    return p


def attendre(cond, delai=30.0, pas=1.0):
    fin, dernier = time.time() + delai, None
    while time.time() < fin:
        try:
            dernier = cond()
            if dernier: return dernier
        except Exception: pass
        time.sleep(pas)
    return dernier


def status(a): return appel(a, "status")


def regles_de(a): return appel(a, "get_rules").get("rules") or {}


def profil(a, pid):
    return next((p for p in regles_de(a).get("profiles") or [] if p.get("id") == pid), {})


def usage(a, pid, s=None):
    s = s or status(a)
    return (s.get("profileUsage") or {}).get(pid) or {}


def poser_regles(a, profils, qui="A", **r):
    base = {"enabled": True, "protectSettings": False, "requestMinutes": 15, "graceMin": 0, "stillThereMin": 0, "showTimer": True,
            "profiles": profils, "defaultProfile": "" if a.partage() else (profils[0]["id"] if profils else "")}
    base.update(r)
    v = regles_de(a).get("version", 0)
    return appel(a, "set_rules", qui=qui, rules=dict(base, version=v + 1), base=v)


def changer_contrat(a, pid, minutes, qui="A"):
    """Comme le parent (ou l'écran lui-même) : la durée d'un enfant change, avec un « rev » plus récent."""
    r = regles_de(a)
    profils = r.get("profiles") or []
    for p in profils:
        if p.get("id") == pid: p.update(dailyTotalMin=minutes, rev=int(time.time() * 1000))
    v = r.get("version", 0)
    return appel(a, "set_rules", qui=qui, rules=dict(r, profiles=profils, version=v + 1), base=v)


def famille(a):
    """Comme l'appli du parent (BoxLink.syncFamily) : tous les autres écrans. Wi-Fi partagé : leur vraie adresse, port 7363 ;
    sinon la redirection 10.0.2.2:<port> de chacun."""
    if WIFI: return [{"fp": b.fp, "name": b.nom, "host": b.ip, "port": 7363} for b in APP if b is not a and b.fp]
    return [{"fp": b.fp, "name": b.nom, "host": "10.0.2.2", "port": b.port} for b in APP if b is not a and b.fp]


def donner_famille():
    """Comme BoxLink.syncFamily : chaque écran reçoit tous les autres ; renvoyé aussi pour forcer un échange tout de suite."""
    return {a.nom: appel(a, "set_family", members=famille(a)) for a in APP}


def reveiller():
    for a in APP:
        sh(a, "input", "keyevent", "KEYCODE_WAKEUP"); sh(a, "svc", "power", "stayon", "true")


def ouvrir_appli(a, pid):
    """L'enfant [pid] utilise l'écran [a] : profil choisi (écran partagé), puis une vraie appli ouverte."""
    if a.partage(): appel(a, "set_profile", id=pid)
    apps = [x.get("pkg") for x in appel(a, "apps").get("apps", [])]
    app = next((x for x in APPLIS if x in apps), next((x for x in apps if x and not x.startswith("fr.paul") and "settings" not in x), None))
    if not app: return None
    if a.tv: appel(a, "launch", pkg=app)
    else: sh(a, "monkey", "-p", app, "-c", "android.intent.category.LAUNCHER", "1", t=60)
    return app


def accueil(a): sh(a, "input", "keyevent", "KEYCODE_HOME")


# ---------- Ce qui doit toujours tenir ----------
MAX_MS = {}   # (appareil, enfant) → plus grand temps du jour vu
ARRETE = set()   # appareils dont la protection n'est pas revenue après l'arrêt forcé (rouge déjà écrit par l'étape)


def invariants(etape, apres_minuit=False):
    for a in APP:
        if a.nom in ARRETE: continue   # revue du 03/12/2026 : sinon 2 rouges « Toujours : … répond » de plus, même cause
        s = status(a)
        if not s.get("ok"):
            ko("Toujours : %s répond" % a.nom, "après « %s » : %s" % (etape, s.get("error", "")[:100])); continue
        for pid in a.enfants(ENFANTS_GROUPE):
            ms = usage(a, pid, s).get("ms")
            if ms is None: continue
            cle = (a.nom, pid)
            if apres_minuit: MAX_MS[cle] = ms; continue
            if ms + 5_000 < MAX_MS.get(cle, 0):   # 5 s de marge : arrondi des compteurs
                ko("Toujours : le temps du jour ne recule pas", "%s, %s : %d s puis %d s (après « %s »)" % (
                    a.nom, ENFANTS[pid][0], MAX_MS[cle] // 1000, ms // 1000, etape))
            MAX_MS[cle] = max(ms, MAX_MS.get(cle, 0))


# ---------- 1. Appairage ----------
def appairer(a, qui="A"):
    """Le parent [qui] demande l'appairage ; code lu sur l'écran de l'appareil (OCR). Second parent : validé par le
    premier (pin_pending / pin_approve), comme sur la TV aujourd'hui."""
    for essai in (1, 2, 3):
        if essai > 1: time.sleep(6)   # l'appareil freine les demandes rapprochées (5 s)
        r = appel(a, "pair_start", qui=qui)
        if r.get("approval"):
            pad = attendre(lambda: (lambda x: x if x.get("pin") else None)(appel(a, "pin_pending")), 12, 0.5)
            if not pad: info("Appairage du parent %s sur %s" % (qui, a.nom), "validation non affichée, essai %d" % essai); continue
            if not appel(a, "pin_approve", id=pad["pin"], title=pad.get("title", "")).get("ok"):
                info("Appairage du parent %s sur %s" % (qui, a.nom), "validation refusée, essai %d" % essai); continue
        elif not r.get("ok"):
            info("Appairage du parent %s sur %s" % (qui, a.nom), "demande refusée : %s" % json.dumps(r)[:90]); continue
        time.sleep(4)
        png = capture(a, "code-%s-%d" % (qui, essai))
        try: code = lire_code.lire(png)
        except Exception as e: code = ""; info("Code non lu sur %s" % a.nom, str(e)[:120])
        if len(code) != 6: info("Code illisible sur %s" % a.nom, "essai %d" % essai); continue
        with VERROU:
            vers(a, qui)
            try: rp = boxcli.pair(code, PIN_HASH if qui == "A" else None)
            except Exception as e: rp = {"ok": False, "error": str(e)}
        if rp.get("ok") and rp.get("box_prouve_le_code"):
            a.parents.add(qui); return True
        info("Code mal lu sur %s" % a.nom, "essai %d (lu : %s)" % (essai, code))
    return False


def etape_appairage():
    for a in APP:
        r = appel(a, "status", qui="intrus")
        verdict(not r.get("ok"), "%s : téléphone inconnu refusé" % a.nom, "", json.dumps(r)[:100])
    for a in APP:   # ordre du groupe
        verdict(appairer(a), "Appairage : parent → %s" % a.nom, "code lu à l'écran, SPAKE2 prouvé des deux côtés",
                "code illisible ou faux après 3 essais (captures %s-code-*)" % a.role)
        a.fp = empreinte(a)
    if GROUPE["parents"] > 1:
        for a in APP:
            if "A" in a.parents:
                verdict(appairer(a, "B"), "Appairage : second parent → %s" % a.nom, "validé à distance par le premier parent",
                        "code illisible ou validation impossible")


# ---------- 1b. La vraie appli du parent, pilotée par ses écrans ----------
# Sur le téléphone du parent, aucun service de protection : lire l'écran avec uiautomator y est permis.
class Ecran:
    def __init__(self, serie): self.serie, self.xml = serie, ""

    def sh(self, *a, t=30):
        try: return subprocess.run(["adb", "-s", self.serie, "shell", *a], capture_output=True, timeout=t).stdout.decode(errors="replace")
        except (subprocess.TimeoutExpired, OSError): return ""

    def lire(self):
        self.sh("uiautomator", "dump", "/sdcard/ui.xml")
        self.xml = self.sh("cat", "/sdcard/ui.xml")
        # Écrans vus, pour la revue du matin (carnet des bancs › Écrans connus) : les textes de l'écran, dans l'ordre
        textes = [t for t, _, _ in self.noeuds() if t.strip()]
        if textes:
            try:
                with open(os.path.join(OUT, "journaux", "ecrans-parent.jsonl"), "a", encoding="utf-8") as f:
                    f.write(json.dumps({"t": int(time.time()), "textes": textes[:60]}, ensure_ascii=False) + "\n")
            except OSError: pass
        return self.xml

    def noeuds(self):
        for m in re.finditer(r"<node [^>]*>", self.xml):
            n = m.group(0)
            t = re.search(r' text="([^"]*)"', n); h = re.search(r' hint="([^"]*)"', n)
            b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
            if b: yield html.unescape(t.group(1) if t else ""), html.unescape(h.group(1) if h else ""), list(map(int, b.groups()))

    def voit(self, texte): return texte.lower() in html.unescape(self.xml).lower()

    def toucher(self, texte, exact=True, lire=True, n=0):
        """Touche le [n]-ième élément dont le texte vaut (ou contient) [texte], casse ignorée. Vrai s'il a été trouvé."""
        if lire: self.lire()
        tl = texte.lower(); vus = 0
        for t, h, b in self.noeuds():
            v = t.lower()
            if (v == tl) if exact else (tl in v or (h and tl in h.lower())):
                if vus == n:
                    self.sh("input", "tap", str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)); time.sleep(1.5); return True
                vus += 1
        return False

    def attendre(self, texte, delai=20):
        fin = time.time() + delai
        while time.time() < fin:
            if self.voit(texte) if self.lire() else False: return True
            time.sleep(1)
        return False

    def taper(self, chiffres): self.sh("input", "text", chiffres); time.sleep(0.8)

    def capture(self, nom):
        p = os.path.join(OUT, "captures", "parent-%s.png" % nom)
        try:
            with open(p, "wb") as f: f.write(subprocess.run(["adb", "-s", self.serie, "exec-out", "screencap", "-p"], capture_output=True, timeout=30).stdout)
        except (subprocess.TimeoutExpired, OSError): pass


PARENT_PIN = "1234"


def ouvrir_appli_parent(e):
    e.sh("monkey", "-p", "fr.paul.telecommande", "-c", "android.intent.category.LAUNCHER", "1", t=60); time.sleep(6)
    for _ in range(3):   # visite guidée de la première ouverture
        if e.toucher("Passer"): break
        time.sleep(2)
    e.capture("accueil")
    return e.voit("Ajouter")


def creer_code_parent(e):
    """« Créer le code parent » (première liaison) : deux champs, puis « Créer »."""
    if not e.voit("Créer le code parent"): return
    e.toucher("Nouveau code", exact=False, lire=False); e.taper(PARENT_PIN)
    e.toucher("Confirmer le code", exact=False); e.taper(PARENT_PIN)
    e.toucher("Créer")


def valider_pour_le_parent(candidats, fin):
    """L'appareil, déjà relié au téléphone de test, demande de valider le nouveau téléphone (celui du parent) : le
    téléphone de test valide, comme un premier parent le ferait. Renvoie l'appareil qui a demandé (ou None)."""
    while time.time() < fin:
        for a in candidats:
            p = appel(a, "pin_pending")
            if p.get("pin"):
                appel(a, "pin_approve", id=p["pin"], title=p.get("title", "")); return a
        time.sleep(0.7)
    return None


def relier_par_l_appli(e, candidats):
    """Dans la vraie appli : Ajouter un écran › Le téléphone ou la tablette d'un enfant › appareil trouvé sur le Wi-Fi ›
    code parent › code lu sur l'appareil de l'enfant › Relier. Renvoie l'appareil relié (ou None)."""
    for _ in range(4):   # retour à l'accueil (après une liaison, l'appli ouvre le tableau de bord de l'enfant)
        e.lire()
        if e.voit("Ajouter ma TV") or e.voit("Ajouter un écran"): break
        e.sh("input", "keyevent", "KEYCODE_BACK"); time.sleep(1.5)
    e.toucher("Ajouter ma TV", lire=False) or e.toucher("Ajouter un écran", lire=False)
    if not e.toucher("Le téléphone ou la tablette d'un enfant"):
        info("Vraie appli : « Ajouter un écran »", "choix « l'appareil d'un enfant » introuvable"); e.capture("ajouter"); return None
    if not e.attendre("Appareils d'enfant trouvés", 25):
        e.capture("aucun-trouve"); info("Vraie appli : recherche sur le Wi-Fi", "aucun appareil d'enfant trouvé"); e.sh("input", "keyevent", "KEYCODE_BACK"); return None
    e.capture("trouves")
    if not e.toucher("Appli Contrat parental Enfant", exact=False, lire=False): return None
    time.sleep(2); e.lire(); creer_code_parent(e)
    a = valider_pour_le_parent(candidats, time.time() + 20)
    if not a:
        e.capture("sans-validation"); info("Vraie appli : liaison", "aucun appareil n'a demandé de valider le téléphone du parent"); return None
    time.sleep(4)
    code = ""
    for essai in (1, 2, 3):
        try: code = lire_code.lire(capture(a, "code-appli-parent-%d" % essai))
        except Exception: code = ""
        if len(code) == 6: break
        time.sleep(2)
    if len(code) != 6:
        info("Vraie appli : code sur %s" % a.nom, "illisible"); return None
    e.toucher("Code à 6 chiffres", exact=False); e.taper(code)
    e.capture("code-saisi-%s" % a.role)
    e.toucher("Relier")
    time.sleep(5); e.lire(); e.capture("apres-%s" % a.role)
    return a


def etape_appli_parent():
    """La vraie appli du parent trouve les appareils des enfants sur le Wi-Fi, s'y relie par ses écrans, puis distribue
    elle-même la famille (BoxLink.syncFamily) : c'est elle, pas le banc, qui dit à chaque écran qui sont les autres."""
    if not PARENT:
        info("Vraie appli du parent", "pas d'émulateur du parent dans ce passage"); return
    if not WIFI:
        info("Vraie appli du parent", "non testable : pas de Wi-Fi partagé entre émulateurs (émulateur trop ancien ?)"); return
    enfants = [a for a in APP if not a.tv]
    if not enfants:
        info("Vraie appli du parent", "pas d'appareil d'enfant dans ce groupe (la TV par l'appli : étape suivante)"); return
    e = Ecran(PARENT["serie"])
    verdict(ouvrir_appli_parent(e), "Vraie appli du parent : ouverte, visite passée", "", "accueil non atteint (capture parent-accueil)")
    restants = list(enfants)
    for _ in range(len(enfants) + 1):
        if not restants: break
        a = relier_par_l_appli(e, restants)
        if a:
            restants.remove(a)
            ok("Vraie appli : %s trouvé sur le Wi-Fi et relié" % a.nom, "par ses écrans, code lu sur l'appareil")
    for a in restants: ko("Vraie appli : %s relié" % a.nom, "pas relié par l'appli du parent (captures parent-*)")
    # La famille, envoyée par l'appli : chaque appareil d'enfant relié reçoit les autres, avec leur adresse Wi-Fi
    relies = [a for a in enfants if a not in restants]
    if len(relies) > 1:
        for a in relies:
            attendus = {b.fp for b in relies if b is not a}
            vu = attendre(lambda: attendus <= {m.get("fp") for m in (status(a).get("family") or {}).get("members", [])}, 60, 2)
            verdict(vu, "Vraie appli : famille envoyée à %s" % a.nom, "les %d autres appareils d'enfant, par l'appli du parent" % len(attendus),
                    "membres reçus : %s" % json.dumps((status(a).get("family") or {}).get("members", []))[:110])
    e.capture("fin-liaisons")


# ---------- 2. Règles et famille ----------
def profils_de(a, now):
    return [{"id": pid, "name": ENFANTS[pid][0], "emoji": ENFANTS[pid][1], "dailyTotalMin": ENFANTS[pid][2], "rev": now - 60_000}
            for pid in a.enfants(ENFANTS_GROUPE)]


def etape_famille():
    now = int(time.time() * 1000)
    for a in APP:
        r = poser_regles(a, profils_de(a, now))
        verdict(r.get("ok") and not r.get("conflict"), "Règles : contrat posé sur %s" % a.nom,
                ", ".join("%s %d min" % (ENFANTS[p][0], ENFANTS[p][2]) for p in a.enfants(ENFANTS_GROUPE)), json.dumps(r)[:110])
    if len(APP) < 2:
        info("Famille", "un seul écran dans ce groupe : pas de partage entre appareils (contrat, temps et redémarrage testés quand même)")
        return
    rep = donner_famille()
    for a in APP:
        r = rep[a.nom]
        verdict(r.get("ok") and r.get("members") == len(APP) - 1, "Famille : %s reçoit les %d autres" % (a.nom, len(APP) - 1), "",
                json.dumps(r)[:110])
    for a in APP:
        for b in APP:
            if a is b: continue
            vu = attendre(lambda: any(m.get("fp") == b.fp and m.get("last", 0) > 0 for m in (status(a).get("family") or {}).get("members", [])), 45)
            verdict(vu, "Liaison : %s joint %s directement" % (a.nom, b.nom), "TLS des deux côtés, empreintes vérifiées", "aucun échange réussi en 45 s")
    # Le téléphone d'un enfant ne porte que lui, même après les échanges avec les écrans de famille
    time.sleep(5)
    for a in APP:
        ids = sorted(p.get("id") for p in regles_de(a).get("profiles") or [])
        attendu = sorted(a.enfants(ENFANTS_GROUPE))
        verdict(ids == attendu, "Contrat : %s porte %s" % (a.nom, " et ".join(ENFANTS[i][0] for i in attendu)),
                "" if a.partage() else "le téléphone d'un enfant ne porte que lui", "porte : %s" % ids)


def porteurs(pid): return [a for a in APP if pid in a.enfants(ENFANTS_GROUPE)]


# ---------- 3. Contrat changé depuis chaque appareil ----------
def etape_contrats():
    for pid in ENFANTS_GROUPE:
        ps = porteurs(pid)
        if len(ps) < 2: continue
        for i, src in enumerate(ps):
            m = 30 + 5 * i + (0 if pid == "leo" else 2)
            r = changer_contrat(src, pid, m)
            if not r.get("ok"):
                ko("Contrat de %s changé sur %s" % (ENFANTS[pid][0], src.nom), json.dumps(r)[:110]); continue
            for b in ps:
                if b is src: continue
                vu = attendre(lambda: profil(b, pid).get("dailyTotalMin") == m, 35)
                verdict(vu, "Contrat de %s changé sur %s, repris par %s" % (ENFANTS[pid][0], src.nom, b.nom), "%d min par jour" % m,
                        "%s : %s min" % (b.nom, profil(b, pid).get("dailyTotalMin")))
        invariants("contrat de %s" % ENFANTS[pid][0])
        changer_contrat(ps[0], pid, ENFANTS[pid][2])   # retour à la normale pour la suite
        attendre(lambda: all(profil(b, pid).get("dailyTotalMin") == ENFANTS[pid][2] for b in ps), 35)
    # Un enfant changé ne touche pas l'autre
    if len(ENFANTS_GROUPE) > 1 and len(APP) > 1:
        a = porteurs("zoe")[0]
        changer_contrat(a, "zoe", 41)
        time.sleep(12)
        leo_ok = all(profil(b, "leo").get("dailyTotalMin") == ENFANTS["leo"][2] for b in porteurs("leo"))
        verdict(leo_ok, "Deux enfants : le contrat de Zoé changé ne touche pas celui de Léo", "",
                "Léo : %s" % [(b.nom, profil(b, "leo").get("dailyTotalMin")) for b in porteurs("leo")])
        changer_contrat(a, "zoe", ENFANTS["zoe"][2])


# ---------- 4. Temps d'écran : un seul quota pour tous les écrans ----------
def source_leo():
    ps = porteurs("leo")
    return ps, next((a for a in ps if not a.tv), ps[0])


def etape_temps():
    ps, src = source_leo()
    app = ouvrir_appli(src, "leo")
    if not app:
        info("Temps d'écran partagé", "non testable : aucune appli ouvrable sur %s" % src.nom); return
    time.sleep(45); accueil(src)
    for b in ps:
        if b is src: continue
        donner_famille()
        vu = attendre(lambda: usage(b, "leo").get("family", 0) >= 25_000, 40)
        verdict(vu, "Temps de Léo sur %s compté sur %s" % (src.nom, b.nom), "%d s (%s)" % (usage(b, "leo").get("family", 0) // 1000, app),
                json.dumps(usage(b, "leo"))[:120])
    if len(ps) > 1:   # quota global : le même temps restant partout (à la minute près)
        donner_famille(); time.sleep(8)
        restes = {b.nom: usage(b, "leo").get("left", -1) for b in ps}
        v = [x for x in restes.values() if x >= 0]
        verdict(len(v) == len(ps) and max(v) - min(v) <= 90_000, "Quota global : même temps restant pour Léo sur tous les écrans",
                ", ".join("%s %d min" % (k, x // 60_000) for k, x in restes.items()), json.dumps(restes))
    invariants("temps d'écran")
    # Deux enfants : le temps de Zoé ne touche pas celui de Léo
    if "zoe" in ENFANTS_GROUPE and len(APP) > 1:
        zs = porteurs("zoe"); z = next((a for a in zs if not a.tv), zs[0])
        avant = {b.nom: usage(b, "leo").get("ms", 0) + usage(b, "leo").get("family", 0) for b in ps}
        if ouvrir_appli(z, "zoe"):
            time.sleep(30); accueil(z); donner_famille(); time.sleep(10)
            apres = {b.nom: usage(b, "leo").get("ms", 0) + usage(b, "leo").get("family", 0) for b in ps}
            verdict(all(apres[k] - avant[k] < 15_000 for k in avant), "Deux enfants : le temps de Zoé sur %s n'est pas compté à Léo" % z.nom,
                    "", "Léo avant %s · après %s" % (avant, apres))
            if z.partage(): appel(z, "set_profile", id="leo")
        invariants("temps de Zoé")


def etape_quota_epuise():
    """Contrat de Léo réduit à 1 min (déjà presque consommée) : bloqué ; il demande du temps, le parent accorde en un clic."""
    ps, src = source_leo()
    changer_contrat(src, "leo", 1)
    attendre(lambda: all(profil(b, "leo").get("dailyTotalMin") == 1 for b in ps), 35)
    ecran = next((a for a in ps if not a.tv), None)   # écran lu par le protocole (overlays) : appli enfant
    if not ecran:   # TV seule : Léo continue de regarder, le temps restant doit tomber à zéro
        ouvrir_appli(ps[0], "leo"); time.sleep(70); accueil(ps[0]); donner_famille()
        verdict(all(usage(b, "leo").get("left", 1) <= 0 for b in ps), "Quota épuisé : plus de temps pour Léo sur %s" % ps[0].nom, "",
                json.dumps(usage(ps[0], "leo"))[:110])
        changer_contrat(src, "leo", ENFANTS["leo"][2]); return
    app = ouvrir_appli(ecran, "leo")
    bloque = attendre(lambda: (status(ecran).get("overlays") or {}).get("block"), 75, 2)
    capture(ecran, "quota-epuise")
    verdict(bool(bloque), "Quota épuisé : %s bloque l'appli de Léo" % ecran.nom, app or "", json.dumps(usage(ecran, "leo"))[:110])
    if bloque and len(ps) > 1:
        donner_famille(); time.sleep(8)
        restes = {b.nom: usage(b, "leo").get("left", -1) for b in ps}
        verdict(all(x == 0 for x in restes.values()), "Quota épuisé : plus de temps pour Léo sur tous ses écrans", "", json.dumps(restes))
    if bloque:
        sh(ecran, "input", "tap", "5", "300"); time.sleep(0.8)   # bouton « Demander… » choisi d'office (comme test_enfant.py)
        sh(ecran, "input", "keyevent", "KEYCODE_ENTER"); time.sleep(0.6); sh(ecran, "input", "keyevent", "KEYCODE_ENTER")
        s = attendre(lambda: (lambda x: x if (x.get("pending") or []) else None)(status(ecran)), 12)
        capture(ecran, "demande-envoyee")
        verdict(bool(s), "Demande de temps : envoyée depuis %s" % ecran.nom, "depuis l'écran de blocage", "aucune demande en attente")
        if s:
            avant = {b.nom: usage(b, "leo").get("familyBonus", 0) for b in ps}
            r = appel(ecran, "respond", rid=s["pending"][0].get("id", ""), accept=True, minutes=15)
            rouvert = attendre(lambda: not (status(ecran).get("overlays") or {}).get("block"), 15)
            verdict(r.get("ok") and rouvert, "Demande de temps : accordée par le parent en un clic, l'appli se rouvre", "+15 min",
                    json.dumps(r)[:100])
            for b in ps:
                if b is ecran: continue
                donner_famille()
                vu = attendre(lambda: usage(b, "leo").get("familyBonus", 0) >= avant[b.nom] + 14 * 60_000, 40)
                verdict(vu, "Demande accordée sur %s, comptée sur %s" % (ecran.nom, b.nom), "+15 min pour Léo", json.dumps(usage(b, "leo"))[:110])
    accueil(ecran)
    changer_contrat(src, "leo", ENFANTS["leo"][2])
    attendre(lambda: all(profil(b, "leo").get("dailyTotalMin") == ENFANTS["leo"][2] for b in ps), 35)
    invariants("quota épuisé")


def etape_bonus():
    """Récompense accordée sur un écran : comptée sur tous les autres."""
    ps, src = source_leo()
    if src.partage(): appel(src, "set_profile", id="leo")
    avant = {b.nom: usage(b, "leo").get("familyBonus", 0) for b in ps}
    r = appel(src, "bonus", pkg="*", minutes=20, reason="Bonne note")
    verdict(r.get("ok"), "Récompense : +20 min pour Léo sur %s" % src.nom, "« Bonne note »", json.dumps(r)[:100])
    for b in ps:
        if b is src: continue
        donner_famille()
        vu = attendre(lambda: usage(b, "leo").get("familyBonus", 0) >= avant[b.nom] + 20 * 60_000, 40)
        verdict(vu, "Récompense accordée sur %s, comptée sur %s" % (src.nom, b.nom), "+20 min pour Léo", json.dumps(usage(b, "leo"))[:120])
    invariants("récompense")


# ---------- 5. Coupé du réseau, puis revenu ----------
def reseau(a, coupe):
    sh(a, "cmd", "connectivity", "airplane-mode", "enable" if coupe else "disable")
    if not coupe: sh(a, "svc", "wifi", "enable")


def etape_hors_ligne():
    if len(APP) < 2: return
    x = APP[-1]; y = next(a for a in APP if a is not x and set(a.enfants(ENFANTS_GROUPE)) & set(x.enfants(ENFANTS_GROUPE)))
    pid = sorted(set(x.enfants(ENFANTS_GROUPE)) & set(y.enfants(ENFANTS_GROUPE)))[0]
    reseau(x, True); time.sleep(5)
    info("Hors ligne : %s coupé du réseau" % x.nom, "mode avion (le banc lui parle toujours par adb)")
    changer_contrat(y, pid, 27)                    # changé ailleurs pendant la coupure
    if x.partage(): appel(x, "set_profile", id=pid)
    appel(x, "bonus", pkg="*", minutes=5)          # bonus accordé sur l'appareil coupé
    time.sleep(10)
    garde = profil(x, pid).get("dailyTotalMin") != 27
    verdict(garde, "Hors ligne : %s garde ses règles et compte seul" % x.nom, "rien reçu pendant la coupure (normal)",
            "a reçu le contrat malgré le mode avion : coupure non effective sur l'émulateur")
    avant = usage(y, pid).get("familyBonus", 0)
    reseau(x, False); time.sleep(5); donner_famille()
    vu = attendre(lambda: profil(x, pid).get("dailyTotalMin") == 27, 60)
    verdict(vu, "Retour sur le réseau : %s reprend le contrat changé pendant son absence" % x.nom, "27 min pour %s" % ENFANTS[pid][0],
            "%s : %s min" % (x.nom, profil(x, pid).get("dailyTotalMin")))
    vu = attendre(lambda: usage(y, pid).get("familyBonus", 0) >= avant + 5 * 60_000, 60)
    verdict(vu, "Retour sur le réseau : le bonus accordé hors ligne sur %s arrive sur %s" % (x.nom, y.nom), "+5 min, rien de perdu",
            json.dumps(usage(y, pid))[:110])
    changer_contrat(y, pid, ENFANTS[pid][2])
    invariants("coupure réseau")


# ---------- 6. Appli arrêtée puis relancée, appareil redémarré ----------
def relancer(a):
    if a.tv: sh(a, "monkey", "-p", a.pkg, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1", t=60)
    else: sh(a, "monkey", "-p", a.pkg, "-c", "android.intent.category.LAUNCHER", "1", t=60)


def photo(a):
    r = regles_de(a)
    return {"version": r.get("version"), "profils": sorted((p.get("id"), p.get("dailyTotalMin")) for p in r.get("profiles") or []),
            "famille": sorted(m.get("fp", "") for m in (status(a).get("family") or {}).get("members", []))}


def redemarrer(a):
    """Redémarre l'appareil (bouton marche/arrêt maintenu, comme un humain) ; vrai quand Android a fini de démarrer."""
    adb(a, "reboot", t=30)
    time.sleep(20)
    if not attendre(lambda: sh(a, "getprop", "sys.boot_completed") == "1", 240, 3): return False
    sh(a, "input", "keyevent", "KEYCODE_WAKEUP")
    adb(a, "forward", "tcp:%s" % a.local.split(":")[1], "tcp:7363")   # adb forward perdu au redémarrage (la redirection console reste)
    return True


def lire_ecran(a, nom):
    """Ce qu'un humain lit sur l'écran (capture + OCR) : jamais uiautomator sur la TV ou l'appareil d'un enfant."""
    png = capture(a, nom)
    try:
        r = subprocess.run(["tesseract", png, "-", "-l", "fra+eng", "--psm", "3"], capture_output=True, timeout=60)
        if r.returncode != 0:   # paquet français absent : lecture en anglais (les accents se perdent, les mots restent)
            r = subprocess.run(["tesseract", png, "-", "--psm", "3"], capture_output=True, timeout=60)
        texte = r.stdout.decode(errors="replace")
    except Exception: texte = ""
    try:
        with open(os.path.join(OUT, "journaux", "ecrans-%s.jsonl" % a.role), "a", encoding="utf-8") as f:
            f.write(json.dumps({"t": int(time.time()), "capture": os.path.basename(png), "ocr": " ".join(texte.split())[:600]}, ensure_ascii=False) + "\n")
    except OSError: pass
    return texte


def etape_relance():
    """Arrêt forcé de l'appli (Paramètres › Forcer l'arrêt) : Android ne la relance jamais tout seul (règle du système).
    Comme un humain : on rouvre l'appli ; si elle dit que la protection est arrêtée et qu'il faut redémarrer, on redémarre."""
    a = APP[0]
    avant = photo(a)
    sh(a, "am", "force-stop", a.pkg); time.sleep(3)
    relancer(a)
    revenu = attendre(lambda: status(a).get("ok"), 30, 2)
    if not revenu:
        time.sleep(4)
        texte = lire_ecran(a, "apres-arret-force").lower()
        dit = "protection" in texte and ("arrêt" in texte or "arret" in texte or "activez" in texte)
        verdict(dit, "Arrêt forcé : %s dit que la protection ne tourne plus" % a.nom, "message lu à l'écran",
                "message attendu absent (capture %s-apres-arret-force) : %s" % (a.role, " ".join(texte.split())[:90]))
        info("Arrêt forcé : %s ne repart pas seul" % a.nom, "règle d'Android ; on suit l'écran : redémarrage")
        revenu = redemarrer(a) and attendre(lambda: status(a).get("ok"), 150, 3)
        verdict(revenu, "Arrêt forcé : %s protégé de nouveau après le redémarrage" % a.nom, "comme le demande l'écran",
                "ne répond pas 150 s après le redémarrage")
        if not revenu:
            ARRETE.add(a.nom)
            info("Toujours : %s répond" % a.nom, "pas vérifié après l'arrêt forcé (protection pas revenue, rouge ci-dessus)")
    else:
        ok("Arrêt forcé : %s répond de nouveau après relance" % a.nom)
    if revenu:
        apres = photo(a)
        verdict(apres["profils"] == avant["profils"] and apres["famille"] == avant["famille"], "Arrêt forcé : %s garde contrat et famille" % a.nom,
                "règles v%s" % apres["version"], "avant %s · après %s" % (json.dumps(avant)[:70], json.dumps(apres)[:70]))
    invariants("arrêt forcé")


def etape_redemarrage():
    a = APP[-1]
    avant = photo(a)
    if not redemarrer(a):
        ko("Redémarrage : %s redémarre" % a.nom, "pas revenu en 4 min"); return
    vu = attendre(lambda: status(a).get("ok"), 150, 3)
    verdict(vu, "Redémarrage : %s repart tout seul" % a.nom, "protection relancée au démarrage, sans ouvrir l'appli",
            "ne répond pas 150 s après le démarrage")
    if not vu: relancer(a); attendre(lambda: status(a).get("ok"), 60, 2)
    apres = photo(a)
    verdict(apres == avant, "Redémarrage : %s garde contrat et famille" % a.nom, "règles v%s" % apres["version"],
            "avant %s · après %s" % (json.dumps(avant)[:70], json.dumps(apres)[:70]))
    if len(APP) > 1:
        b = next(x for x in APP if x is not a)
        vu = attendre(lambda: any(m.get("fp") == b.fp and m.get("last", 0) > time.time() * 1000 - 60_000
                                  for m in (status(a).get("family") or {}).get("members", [])), 60)
        verdict(vu, "Redémarrage : %s rejoint la famille" % a.nom, "échange avec %s" % b.nom, "aucun échange depuis le redémarrage")
    invariants("redémarrage")


# ---------- 7. Deux parents, intrus ----------
def etape_deux_parents():
    if GROUPE["parents"] < 2: return
    ps = [a for a in porteurs("leo") if "B" in a.parents]
    if not ps:
        info("Deux parents", "second parent appairé sur aucun écran : étape non faite"); return
    a = ps[0]
    # B change le contrat : A le voit en relisant les règles (comme son appli à la connexion suivante)
    changer_contrat(a, "leo", 52, qui="B")
    vu = attendre(lambda: all(profil(b, "leo").get("dailyTotalMin") == 52 for b in porteurs("leo")), 40)
    verdict(vu, "Deux parents : contrat changé par le second parent, repris partout", "52 min", "")
    g = appel(a, "get_rules", qui="A")
    verdict(next((p for p in (g.get("rules") or {}).get("profiles", []) if p.get("id") == "leo"), {}).get("dailyTotalMin") == 52,
            "Deux parents : le premier parent relit le changement du second", "", json.dumps(g)[:100])
    # Les deux modifient en même temps sur deux écrans différents : à la fin, tout le monde est d'accord
    b2 = next((x for x in porteurs("leo") if x is not a), a)
    t = [threading.Thread(target=changer_contrat, args=(a, "leo", 34, "A")), threading.Thread(target=changer_contrat, args=(b2, "leo", 36, "B"))]
    [x.start() for x in t]; [x.join(60) for x in t]
    donner_famille()
    fin = attendre(lambda: (lambda v: v if len(set(v)) == 1 else None)([profil(b, "leo").get("dailyTotalMin") for b in porteurs("leo")]), 60)
    verdict(bool(fin) and fin[0] in (34, 36), "Deux parents en même temps : tous les écrans finissent d'accord",
            "%s min retenu partout" % (fin[0] if fin else "?"), "valeurs : %s" % [(b.nom, profil(b, "leo").get("dailyTotalMin")) for b in porteurs("leo")])
    changer_contrat(a, "leo", ENFANTS["leo"][2])
    invariants("deux parents")


def etape_intrus():
    for a in APP:
        r = appel(a, "status", qui="intrus")
        verdict(not r.get("ok"), "Intrus : %s refuse un téléphone non appairé" % a.nom, "", json.dumps(r)[:100])
        r = appel(a, "family_sync", qui="intrus", shared={"profiles": [{"id": "leo", "dailyTotalMin": 999, "rev": 9 * 10**12}]})
        verdict(not r.get("ok"), "Intrus : %s refuse un faux échange de famille" % a.nom, "", json.dumps(r)[:100])
        r = appel(a, "set_family", qui="intrus", members=[])
        verdict(not r.get("ok"), "Intrus : %s refuse qu'on change sa famille" % a.nom, "", json.dumps(r)[:100])
    time.sleep(3)
    verdict(all(profil(a, "leo").get("dailyTotalMin", 0) != 999 for a in porteurs("leo")), "Intrus : aucun contrat touché", "", "")


# ---------- 8. Minuit : tous les compteurs repartent de zéro ensemble ----------
def heure(a, ms):
    for c in (["cmd", "alarm", "set-time", str(ms)], ["date", "@%d" % (ms // 1000)]):
        sh(a, *c)
        t = sh(a, "date", "+%s")
        if t.isdigit() and abs(int(t) * 1000 - ms) < 30_000: return True
    return False


def etape_minuit():
    """Horloges avancées à 23 h 59 puis minuit passé. Avancer l'heure est aussi une triche d'enfant (l'appli peut s'en
    défendre) : on ne dit pas ce que doit valoir le compteur, seulement que tous les écrans restent d'accord et répondent."""
    import datetime
    cible = int(datetime.datetime.now().replace(hour=23, minute=59, second=15, microsecond=0).timestamp() * 1000)
    # Comme une vraie mise à l'heure par le réseau : « heure automatique » activée partout. Sinon l'appli traite le saut
    # comme une heure changée à la main par l'enfant et l'ignore (protection voulue) : la TV, en heure automatique, passait
    # minuit et le téléphone non (faux rouge du 30/11/2026, carnet des bancs).
    for a in APP: sh(a, "settings", "put", "global", "auto_time", "1")
    if not all(heure(a, cible) for a in APP):
        info("Minuit", "non testable : heure non réglable sur un des émulateurs")
    else:
        time.sleep(75); donner_famille(); time.sleep(15)
        for pid in ENFANTS_GROUPE:
            ps = porteurs(pid)
            if len(ps) < 2: continue
            restes = {b.nom: usage(b, pid).get("left", -1) for b in ps}
            v = [x for x in restes.values() if x >= 0]
            verdict(len(v) == len(ps) and max(v) - min(v) <= 90_000, "Minuit passé : tous les écrans d'accord sur le temps de %s" % ENFANTS[pid][0],
                    ", ".join("%s %d min" % (k, x // 60_000) for k, x in restes.items()), json.dumps(restes))
        for a in APP: verdict(status(a).get("ok"), "Minuit passé : %s répond" % a.nom, "", "ne répond plus")
    for a in APP: heure(a, int(time.time() * 1000))   # retour à l'heure de GitHub
    time.sleep(5)
    invariants("minuit", apres_minuit=True)


# ---------- Le crible ----------
def main():
    if not GROUPE or not APP:
        ko("Groupe", "groupe inconnu ou aucun appareil : GROUPE=%s" % os.environ.get("GROUPE")); return
    info("Groupe", "%s — appareils : %s ; enfants : %s ; parents : %d" % (
        GROUPE["nom"], ", ".join(a.nom for a in APP), ", ".join(ENFANTS[e][0] for e in ENFANTS_GROUPE), GROUPE["parents"]))
    reveiller()
    PROTOCOLE[0] = True; etape_appairage(); PROTOCOLE[0] = False   # téléphone de test : l'observateur, relié en premier
    if not all("A" in a.parents for a in APP):
        ko("Groupe", "un appareil n'est pas appairé : la suite du crible n'est pas faite"); return
    etapes = [("famille", etape_famille), ("vraie appli du parent", etape_appli_parent), ("contrats", etape_contrats), ("temps", etape_temps), ("quota épuisé", etape_quota_epuise), ("récompense", etape_bonus),
              ("hors ligne", etape_hors_ligne), ("deux parents", etape_deux_parents), ("intrus", etape_intrus),
              ("redémarrage", etape_redemarrage), ("minuit", etape_minuit),
              ("arrêt forcé", etape_relance)]   # en dernier : sur la TV, la protection ne revient pas (carnet, 30/11/2026)
    par_protocole = {"famille", "contrats", "temps", "quota épuisé", "récompense", "deux parents"}   # à rendre humain
    for nom, f in etapes:
        t0 = time.time(); PROTOCOLE[0] = nom in par_protocole
        try: f()
        except Exception as e: ko("Étape « %s »" % nom, "erreur du banc : %s" % str(e)[:140])
        info("Durée de l'étape « %s »" % nom, "%d s" % (time.time() - t0))
        invariants(nom, apres_minuit=nom == "minuit")


if __name__ == "__main__":
    try: main()
    finally:
        for d in list(PARENTS.values()) + [INTRUS]: shutil.rmtree(d, ignore_errors=True)   # les clés de test ne quittent pas le runner
