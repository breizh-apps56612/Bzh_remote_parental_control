#!/usr/bin/env python3
"""Banc : appli « Contrat parental Enfant » (téléphone ou tablette d'un enfant) sur l'émulateur téléphone.

Prérequis (ci-emulateurs.sh, partie enfant) : appli enfant installée, protection activée (accessibilité), et
  BOX=127.0.0.1:7365 → port 7363 de l'émulateur (adb forward : vu par l'appli comme venant de 127.0.0.1)
  AUTRE=127.0.0.1:7366 → port 7363 de l'émulateur (redirection console : vu comme un autre appareil, 10.0.2.2)
  ID = dossier du certificat du téléphone de test (créé ici, effacé par le banc), PH = émulateur, OUT = résultats.
Affiche une ligne par vérification : « OK|nom|détail », « KO|nom|détail » ou « INFO|nom|détail ».

Les écrans de l'appli sont lus par le protocole (« status » → overlays) et jamais avec uiautomator : il suspendrait
le service d'accessibilité de l'appli (vu avec l'appli Box le 28/11/2026). Les boutons se pressent au clavier :
un toucher neutre remet l'écran en mode tactile, puis Entrée prend le bouton choisi d'office et Entrée l'appuie.
"""
import hashlib, json, os, socket, subprocess, sys, time, unicodedata
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import boxcli, lire_code  # noqa: E402  (outils du dépôt : téléphone de test, lecture du code d'appairage)

PH = os.environ.get("PH", "emulator-5554")
OUT = os.environ.get("OUT", ".")
AUTRE = os.environ.get("AUTRE", "127.0.0.1:7366")
PKG = "fr.paul.telecommande.enfant"
PIN = "1234"
PIN_HASH = hashlib.sha256(("telecommande-pin:" + PIN).encode()).hexdigest()
boxcli.ensure_id()


def ligne(etat, nom, detail=""):
    print("%s|%s|%s" % (etat, nom, str(detail).replace("|", "/").replace("\n", " ")[:170]), flush=True)


def ok(n, d=""): ligne("OK", n, d)
def ko(n, d=""): ligne("KO", n, d)
def info(n, d=""): ligne("INFO", n, d)
def verdict(cond, n, d_ok="", d_ko=""): ok(n, d_ok) if cond else ko(n, d_ko)


def adb(*a, t=30):
    try: return subprocess.run(["adb", "-s", PH, *a], capture_output=True, timeout=t).stdout
    except subprocess.TimeoutExpired: return b""


def sh(*a, t=30): return adb("shell", *a, t=t).decode(errors="replace").replace("\r", "").strip()


def touche(*k):
    for x in k: sh("input", "keyevent", "KEYCODE_" + x); time.sleep(0.6)


def bouton_par_defaut():
    """Presse le bouton choisi d'office de la fenêtre affichée (« Demander… », « J'arrive ! »…)."""
    sh("input", "tap", "5", "300"); time.sleep(0.8)   # marge de gauche : aucun bouton, l'écran repasse en tactile
    touche("ENTER", "ENTER")                          # 1re : prend le bouton choisi d'office ; 2e : l'appuie


def capture(nom):
    p = os.path.join(OUT, "captures", nom + ".png")
    with open(p, "wb") as f: f.write(adb("exec-out", "screencap", "-p"))
    return p


def _plat(t): return "".join(c for c in unicodedata.normalize("NFD", t.lower()) if not unicodedata.combining(c))


def _lignes_lues(png):
    """Lignes de texte lues (OCR) sur une capture : [(texte, x, y du centre)]. Trois lectures : gris, gris inversé,
    et le blanc pur seul (texte blanc sur un bouton en dégradé, ex. « J'arrive ! »). Vide si tesseract manque."""
    try:
        from PIL import Image, ImageOps
        g = ImageOps.grayscale(Image.open(png))
    except Exception:
        return []
    sortie = []
    for i, im in enumerate((g, ImageOps.invert(g), g.point(lambda v: 0 if v >= 250 else 255))):
        p = "%s.ocr%d.png" % (png, i)
        try:
            im.save(p)
            r = subprocess.run(["tesseract", p, "-", "--psm", "11", "tsv"], capture_output=True, timeout=60).stdout.decode(errors="replace")
        except Exception:
            r = ""
        finally:
            try: os.remove(p)
            except OSError: pass
        lignes = {}
        for l in r.splitlines()[1:]:
            c = l.split("\t")
            if len(c) < 12 or not c[11].strip(): continue
            x, y, w, h = (int(v) for v in c[6:10])
            k = next((k for k in lignes if abs(k - (y + h / 2)) < max(h, 12)), y + h / 2)
            lignes.setdefault(k, []).append((x, y, w, h, c[11]))
        for ws in lignes.values():
            ws.sort()
            sortie.append((" ".join(w[4] for w in ws), (min(w[0] for w in ws) + max(w[0] + w[2] for w in ws)) // 2,
                           (min(w[1] for w in ws) + max(w[1] + w[3] for w in ws)) // 2))
    return sortie


def texte_lu(png): return " · ".join(t for t, _, _ in _lignes_lues(png))


def toucher_bouton(nom, *mots):
    """Comme un humain : regarde l'écran (capture + OCR), trouve le bouton par son texte et appuie dessus au doigt.
    Bouton introuvable (OCR absent ou illisible) : repli sur la touche Entrée, écrit dans le résumé."""
    png = capture(nom)
    for t, x, y in _lignes_lues(png):
        if any(_plat(m) in _plat(t) for m in mots):
            sh("input", "tap", str(x), str(y)); time.sleep(0.8)
            return t
    info("Enfant : bouton « %s » pas lu à l'écran" % mots[0], "repli sur la touche Entrée (capture %s)" % nom)
    bouton_par_defaut()
    return None


def appel(cmd, **p):
    try: return boxcli.call(cmd, **p)
    except Exception as e: return {"ok": False, "error": "%s" % e}


def ecrans(s): return s.get("overlays") or {}


def attendre(cond, delai=15.0):
    """Interroge l'appli jusqu'à ce que [cond](status) soit vrai. Renvoie (status, vrai/faux)."""
    fin, s = time.time() + delai, {}
    while time.time() < fin:
        s = appel("status")
        try:
            if s.get("ok") and cond(s): return s, True
        except Exception: pass
        time.sleep(0.8)
    return s, False


ESSAI, ESSAI_NOM = "fr.paul.banc.essai", "Coloriage"   # appli d'essai du banc (module essai), installée par ci-emulateurs.sh
_chemin = None        # dernier chemin qui a marché jusqu'à l'icône : ("accueil" | "tiroir" | "bouton", x, y)
_repli_dit = False


def _premier_plan():
    """Juge : l'appli au premier plan. D'abord ce que lit la protection ; sur l'ordinateur Android (fenêtres libres)
    elle lit toujours l'accueil, alors on lit aussi l'activité reprise (dumpsys, jamais uiautomator)."""
    s = appel("status")
    if s.get("pkg") == ESSAI: return True
    # Un écran de l'appli enfant apparu juste après l'appui (blocage du couvre-feu, « Qui utilise… ? ») : Coloriage s'est
    # bien ouverte, la protection l'a aussitôt recouverte (ouvrir_au_doigt ne cherche que sur un accueil sans écran).
    if any(ecrans(s).values()): return True
    a = sh("dumpsys", "activity", "activities")
    return any(("ResumedActivity" in l or "mFocusedActivity" in l) and ESSAI + "/" in l for l in a.splitlines())


def _taille():
    try:
        w, h = sh("wm", "size").splitlines()[-1].split(":")[-1].strip().split("x")
        d = int(sh("wm", "density").splitlines()[-1].split(":")[-1].strip())
        return int(w), int(h), d / 160
    except Exception:
        return 1080, 1920, 2.625


def _mot_lu(png, mot, agrandir=1):
    """Centre du MOT lu (OCR) sur la capture, pas de toute la ligne : sur un lanceur, les étiquettes d'une même rangée
    d'icônes sont lues comme une seule ligne (« Coloriage Contacts Contrat… », essai du 04/12/2026)."""
    try:
        from PIL import Image, ImageOps
        g = ImageOps.grayscale(Image.open(png))
        if agrandir > 1:   # petit texte (bouton « GOT IT » de la tablette Android 6, nuit du 06/12) : lu sur l'image agrandie
            g = g.resize((g.width * agrandir, g.height * agrandir))
    except Exception:
        return None
    for i, im in enumerate((g, ImageOps.invert(g), g.point(lambda v: 0 if v >= 250 else 255))):
        p = "%s.mot%d.png" % (png, i)
        try:
            im.save(p)
            r = subprocess.run(["tesseract", p, "-", "--psm", "11", "tsv"], capture_output=True, timeout=60).stdout.decode(errors="replace")
        except Exception:
            r = ""
        finally:
            try: os.remove(p)
            except OSError: pass
        global _mots_vus
        _mots_vus = [c.split("\t")[11] for c in r.splitlines()[1:] if len(c.split("\t")) >= 12 and c.split("\t")[11].strip()]
        for l in r.splitlines()[1:]:
            c = l.split("\t")
            # Début du mot seulement : le lanceur coupe les noms longs (« Coloria… » sur Android 11, tests du 04/12/2026)
            if len(c) >= 12 and _plat(c[11]).strip(".…").startswith(_plat(mot)[:5]) and len(c[11].strip(".…")) >= min(5, len(mot)):
                x, y, w, h = (int(v) for v in c[6:10])
                return (x + w // 2) // agrandir, (y + h // 2) // agrandir
    return None


_n_capture = 0
_mots_vus = []   # mots lus sur la dernière capture (pour comprendre un échec sans la télécharger)


def _icone(geste):
    """Capture numérotée (une par tentative : les suivantes n'écrasent plus la première) et position de l'étiquette."""
    global _n_capture
    _n_capture += 1
    return _mot_lu(capture("eo%02d-ouvrir-coloriage-%s" % (_n_capture, geste)), ESSAI_NOM)


_astuce_vue = False


def fermer_astuce():
    """Première fois seulement : le lanceur d'Android 6 et 7 montre une astuce de bienvenue (« Welcome · Wallpapers, widgets,
    & settings · GOT IT ») qui couvre l'accueil et bloque les gestes (nuit du 05/12). Comme l'enfant : appui sur « GOT IT »."""
    global _astuce_vue
    if _astuce_vue: return
    _astuce_vue = True
    png = capture("eo00-accueil-astuce")
    # L'astuce est là si son titre se lit (« Welcome » / « Bienvenue ») ; elle est en haut sur le téléphone, au milieu sur
    # la tablette (nuit du 06/12 : « GOT IT » lu en 1498,814 sur 2560×1600, écarté à tort par un filtre « moitié haute »)
    if not (_mot_lu(png, "Welcome") or _mot_lu(png, "Bienvenue")): return
    for mot in ("GOT", "Compris"):   # pas « OK » : « OK Google » dans la barre de recherche de certains accueils
        pos = _mot_lu(png, mot) or _mot_lu(png, mot, agrandir=2)
        if pos:
            sh("input", "tap", str(pos[0]), str(pos[1])); time.sleep(1.2)
            info("Enfant : astuce du lanceur fermée au doigt", "« %s » (capture eo00-accueil-astuce)" % mot)
            return


def ouvrir_au_doigt():
    """Comme l'enfant : touche Accueil, cherche l'icône « Coloriage » à l'écran (capture + OCR), sinon ouvre la liste
    des applis (glisser vers le haut, ou le bouton du milieu des anciens lanceurs) et appuie sur l'icône.
    Renvoie True si Coloriage est arrivée au premier plan (juge : la protection / dumpsys)."""
    global _chemin
    w, h, dp = _taille()
    essais_tiroir = [0]
    def tiroir():
        # 1er essai : depuis le bas (Android 8 à 16) ; 2e : depuis le milieu de l'accueil (Android 17 : parti à 85 % de la
        # hauteur, le doigt tombait entre les icônes du bas et la barre de navigation, la liste ne s'ouvrait pas — nuit du 05/12)
        # 3e : un geste vif (Android 17 : ni le glisser lent du bas ni celui du milieu n'ouvraient la liste, nuit du 06/12)
        depart, duree = ((0.85, 400), (0.6, 400), (0.7, 120))[essais_tiroir[0] % 3]
        essais_tiroir[0] += 1
        sh("input", "swipe", str(w // 2), str(int(h * depart)), str(w // 2), str(int(h * 0.2)), str(duree)); time.sleep(1.5)
    def bouton(): sh("input", "tap", str(w // 2), str(int(h - 48 * dp - 40 * dp))); time.sleep(1.5)
    def appui(x, y):
        sh("input", "tap", str(x), str(y))
        for _ in range(8):
            time.sleep(0.8)
            if _premier_plan(): return True
        return False
    gestes = {"accueil": lambda: None, "tiroir": tiroir, "bouton": bouton}
    touche("HOME"); time.sleep(1)
    # Un écran de l'appli enfant recouvre l'accueil (« Qui utilise… ? », pavé du code, blocage) : l'enfant ne voit pas
    # les icônes, c'est cet écran qu'il a devant lui (tests de tests ciblés du 04/12 : « Qui utilise le téléphone ? »).
    if any(ecrans(appel("status")).values()): return False
    if _chemin:   # même chemin que la fois d'avant (les icônes ne bougent pas entre deux essais)
        gestes[_chemin[0]]()
        if appui(_chemin[1], _chemin[2]): return True
        touche("HOME"); time.sleep(1)
    time.sleep(1)   # le lanceur finit de revenir : un glisser trop tôt n'ouvrait pas la liste (tests ciblés du 04/12)
    fermer_astuce()
    for nom in ("accueil", "tiroir", "tiroir", "tiroir", "bouton"):   # le glisser vers le haut : trois façons, comme un enfant
        gestes[nom]()
        pos = _icone(nom)
        if pos and appui(*pos):
            _chemin = (nom, pos[0], pos[1])
            return True
        touche("HOME"); time.sleep(1)
    return False


_bilan = {"doigt": 0, "protocole": 0}


def _dire_bilan():
    if sum(_bilan.values()):
        info("Enfant : Coloriage ouverte au doigt %d fois sur %d" % (_bilan["doigt"], sum(_bilan.values())),
             "le reste par le protocole (icône introuvable ou écran de l'appli enfant devant)")


import atexit  # noqa: E402
atexit.register(_dire_bilan)


def ouvrir(pkg):
    """L'enfant ouvre l'appli. Coloriage : au doigt depuis l'accueil. Repli (icône introuvable, ou appli de l'émulateur) :
    lancement par `monkey`, écrit une fois en INFO « (par le protocole) »."""
    global _repli_dit
    if pkg == ESSAI:
        if ouvrir_au_doigt():
            _bilan["doigt"] += 1
            return
        _bilan["protocole"] += 1
    if pkg == ESSAI and not _repli_dit:
        info("Enfant : Coloriage ouverte (par le protocole)", "icône pas trouvée au doigt (captures eo*-ouvrir-coloriage-*)")
        _repli_dit = True
    sh("monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1", t=60)


def vivant():   # pidof absent des vieux Android : liste des processus en secours
    return bool(sh("pidof", PKG)) or any(l.split()[-1:] == [PKG] for l in sh("ps", "-A").splitlines() + sh("ps").splitlines())


def regles(**r):
    base = {"enabled": True, "protectSettings": True, "requestMinutes": 15, "graceMin": 0, "stillThereMin": 0, "showTimer": True}
    base.update(r)
    v = appel("get_rules").get("rules", {}).get("version", 0)
    return appel("set_rules", rules=dict(base, version=v + 1), base=v)


# ---------- 1. Sécurité avant appairage ----------
try:
    s, _ = boxcli.conn(False); f = s.makefile("rwb")
    f.write(b'{"id":"1","cmd":"status"}\n'); f.flush(); rep = f.readline()
    verdict(not rep, "Enfant : connexion sans certificat refusée", "", "réponse : %s" % rep[:80])
except Exception as e:
    ok("Enfant : connexion sans certificat refusée", str(e)[:60])
r = appel("status")
verdict(not r.get("ok"), "Enfant : téléphone inconnu refusé", r.get("error", "")[:80], json.dumps(r)[:120])

# ---------- 2. Appairage avec le code affiché sur l'appareil de l'enfant ----------
r = appel("pair_start")
verdict(r.get("ok") and r.get("kind") == "enfant" and r.get("spake"), "Enfant : se présente comme appareil d'enfant (SPAKE2)",
        r.get("box", ""), json.dumps(r)[:140])
appaire, faux_fait, code, rp = False, False, "", {}
ocr_absent = False
for essai in (1, 2, 3):
    if essai > 1: time.sleep(5.5); appel("pair_start")   # l'appli freine les demandes rapprochées (5 s)
    time.sleep(3)
    png = capture("e02-enfant-code-appairage" + ("" if essai == 1 else "-%d" % essai))
    try: code = lire_code.lire(png)
    except Exception as e:
        code = ""; info("Enfant : lecture du code", str(e)[:120])
        if "OCR absent" in str(e): ocr_absent = True; break
    if len(code) != 6: info("Enfant : code illisible, nouvel essai", "essai %d" % essai); continue
    if not faux_fait:
        faux_fait = True
        rf = boxcli.pair("%06d" % ((int(code) + 1) % 1000000))
        verdict(not rf.get("ok"), "Enfant : mauvais code d'appairage refusé", "", json.dumps(rf)[:120])
    rp = boxcli.pair(code, PIN_HASH)
    if rp.get("ok"): appaire = True; break
    info("Enfant : code mal lu, nouvel essai", "essai %d (lu : %s)" % (essai, code))
if not appaire:
    ko("Enfant : appairage avec le code affiché", "OCR absent du runner (bug du banc, pas de l'appli) : tests appairés non faits" if ocr_absent
       else "code illisible ou faux après 3 essais (captures e02-*) : tests appairés non faits")
    sys.exit(0)
verdict(rp.get("box_prouve_le_code") is True, "Enfant : appairage SPAKE2 avec le code affiché", "l'appareil prouve aussi le code", json.dumps(rp)[:120])
st, vu = attendre(lambda s: not ecrans(s).get("pairing"), 8)
verdict(st.get("ok") and st.get("kind") == "enfant", "Enfant : téléphone appairé accepté", "format : %s" % st.get("form"), json.dumps(st)[:140])
verdict(vu, "Enfant : code d'appairage retiré de l'écran", "", "toujours affiché après l'appairage")
gr = appel("get_rules")
verdict((rp.get("set_pin") or {}).get("ok") and gr.get("hasPin") and gr.get("myPin"), "Enfant : code parent reçu avec l'appairage",
        "Espace parent protégé dès la liaison", "réponse %s, get_rules hasPin=%s myPin=%s" % (json.dumps(rp)[:80], gr.get("hasPin"), gr.get("myPin")))

# ---------- 3. Résistance : un autre appareil du Wi-Fi ouvre 12 connexions muettes ----------
h, p = AUTRE.split(":")
try:
    muettes = [socket.create_connection((h, int(p)), timeout=10) for _ in range(12)]
    time.sleep(2)
    r = appel("status")
    verdict(r.get("ok"), "Enfant : parent servi malgré 12 connexions muettes d'un autre appareil", "", json.dumps(r)[:120])
    for m in muettes: m.close()
except Exception as e:
    info("Enfant : connexions muettes", "redirection indisponible : %s" % str(e)[:80])
try:
    s, _ = boxcli.conn(); f = s.makefile("rwb")
    f.write(('{"id":"1","cmd":"status","x":' + "[" * 5000 + "]" * 5000 + "}\n").encode()); f.flush(); f.readline(); s.close()
except Exception: pass
time.sleep(2)
verdict(vivant(), "Enfant : message JSON très imbriqué, appli toujours en marche", "", "appli arrêtée")

# ---------- 4. Appli de test (une vraie appli de l'émulateur), appels jamais dans la liste ----------
apps = [a.get("pkg") for a in appel("apps").get("apps", [])]
connues = ["com.android.calculator2", "com.android.calendar", "com.android.gallery3d", "com.android.camera2",
           "com.android.documentsui", "org.chromium.webview_shell", "com.android.music", "com.android.quicksearchbox"]
def s_ouvre(pkg):
    """Comme un enfant qui essaie l'appli avant le couvre-feu : elle s'ouvre et reste à l'écran (pas de plantage).
    Revue du 04/12/2026 : l'Agenda de la tablette Android 13 plante à l'ouverture (ClassCastException dans
    AllInOneActivity) : l'écran de blocage n'avait rien à recouvrir et « demande acceptée, l'appli se rouvre »
    retombait sur l'accueil. Juge : le journal des plantages d'Android, jamais uiautomator.
    Essai du 04/12 : lire la fenêtre au premier plan (dumpsys) ne marche pas sur Android 11, et ouvrir 5 applis
    d'affilée y faisait tomber l'appli enfant → une seule appli essayée à la fois, on garde la première qui ne plante pas."""
    def plantages():
        return sh("logcat", "-d", "-v", "brief", "-t", "3000").count("Process: %s," % pkg)
    avant = plantages()
    ouvrir(pkg)
    time.sleep(4)
    ok_ = plantages() <= avant   # pas de nouveau « Process: <appli>, PID » dans le journal des plantages
    touche("HOME"); time.sleep(1)
    return ok_


candidates = [a for a in connues if a in apps] + [a for a in apps if a not in connues and not a.startswith("fr.paul")]
test = None
if ESSAI in sh("pm", "list", "packages", ESSAI):
    # Coloriage (la même partout, rien qui plante) : l'appli enfant doit la proposer au parent, et l'enfant l'ouvre au doigt
    verdict(ESSAI in apps, "Enfant : appli installée après coup proposée au parent", "Coloriage dans les applis à régler",
            "Coloriage absente de la liste (%d applis)" % len(apps))
    test, candidates = ESSAI, []
    if ouvrir_au_doigt():
        ok("Enfant : Coloriage ouverte au doigt depuis l'accueil", "chemin : %s, appui en %d,%d" % _chemin)
    else:
        info("Enfant : Coloriage ouverte au doigt", "icône pas trouvée (captures eo*-ouvrir-coloriage-*) ; lu en dernier : %s" % " ".join(_mots_vus[:20]))
    touche("HOME"); time.sleep(1)
for c in candidates[:5]:
    if s_ouvre(c):
        test = c
        break
    info("Enfant : appli de test %s écartée" % c, "ne s'ouvre pas ou plante sur cet émulateur (pas l'appli enfant)")
if not test and candidates:   # aucune vue au premier plan (lecture impossible ?) : comme avant, la première connue
    test = candidates[0]
    info("Enfant : appli de test", "toutes plantent à l'ouverture, %s prise quand même" % test)
appels = [a for a in apps if a in ("com.android.dialer", "com.android.messaging", "com.android.deskclock", "com.android.contacts")]
verdict(not appels, "Enfant : appels, SMS et réveil jamais limités", "absents des applis à régler", "dans la liste : %s" % appels)
if not test:
    ko("Enfant : appli de test", "aucune appli ouvrable sur l'émulateur (%d applis)" % len(apps))
    sys.exit(0)
info("Enfant : appli de test", "%s (%d applis réglables)" % (test, len(apps)))

# ---------- 5. Couvre-feu : appli bloquée, appels toujours possibles, demande de temps ----------
hm = sh("date", "+%H:%M")
try: m = int(hm[:2]) * 60 + int(hm[3:5])
except ValueError: m = 12 * 60
r = regles(bedtimeEnabled=True, bedtimeStart=(m - 30) % 1440, bedtimeEnd=(m + 90) % 1440, profiles=[])
verdict(r.get("ok") and not r.get("conflict"), "Enfant : règles reçues (couvre-feu en cours)", "heure de l'émulateur %s" % hm, json.dumps(r)[:120])
ouvrir(test)
st, vu = attendre(lambda s: ecrans(s).get("block"), 15)
capture("e03-enfant-couvre-feu")
verdict(vu, "Enfant : couvre-feu, appli bloquée", "écran « C'est l'heure de dormir »", "pas d'écran de blocage : %s" % json.dumps(ecrans(st)))
def telephone_devant(s):
    """Juge : l'appli Téléphone est à l'écran et rien ne la recouvre. Sur l'ordinateur Android (fenêtres libres),
    l'appli lue par la protection reste l'accueil : on lit aussi l'activité au premier plan."""
    if ecrans(s).get("block"): return False
    if "dialer" in s.get("pkg", ""): return True
    w = sh("dumpsys", "window", "windows")
    return any("mCurrentFocus" in l and "dialer" in l for l in w.splitlines())


if vu:
    time.sleep(1.5)   # l'écran de blocage finit de s'afficher
    # 5a. Comme l'enfant : il appuie au doigt sur « Appeler un parent » (revue du 02/12/2026 ; avant : `am start DIAL`).
    # Pas de repli sur la touche Entrée ici : elle tomberait sur « Demander 15 min de plus ».
    # Même question que l'appli (SystemApps.canCall) : une appli répond-elle à « composer un numéro » ?
    r = sh("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.DIAL")
    if "Unknown command" in r or "Error" in r or not r:   # Android 6 : pas de « cmd package » ; liste en secours
        sait_appeler = bool(sh("pm", "list", "packages", "dialer"))
    else:
        sait_appeler = "No activity found" not in r
    # L'appli cache aussi le bouton sans téléphonie (SystemApps.canCall : FEATURE_TELEPHONY), par exemple sur
    # l'ordinateur Android (revue du 03/12/2026 : bouton absent de la capture e04a sur 12L, 13, 14 et 17, pas un bug).
    telephonie = "feature:android.hardware.telephony\n" in sh("pm", "list", "features") + "\n"
    png = capture("e04a-enfant-avant-appeler")
    pos = next(((x, y) for t, x, y in _lignes_lues(png) if "appeler un parent" in _plat(t)), None)
    if pos:
        sh("input", "tap", str(pos[0]), str(pos[1]))
        st, libre = attendre(telephone_devant, 12)
        capture("e04-enfant-appel-pendant-couvre-feu")
        verdict(libre, "Enfant : « Appeler un parent » ouvre l'appli Téléphone (couvre-feu)", "au doigt, écran de blocage retiré",
                "appli %s, blocage %s" % (st.get("pkg"), ecrans(st).get("block")))
    elif not sait_appeler:
        info("Enfant : « Appeler un parent »", "non testable : pas d'appli Téléphone sur cet émulateur (bouton caché, c'est voulu)")
    elif not telephonie:
        info("Enfant : « Appeler un parent »", "non testable : appareil sans téléphonie (bouton caché, c'est voulu)")
    else:
        ko("Enfant : « Appeler un parent » ouvre l'appli Téléphone (couvre-feu)", "bouton pas lu à l'écran (capture e04a)")
    # 5b. L'appli Téléphone ouverte d'ailleurs (raccourci, notification…) ne doit pas non plus être recouverte.
    # Pas encore manipulé : l'icône du lanceur diffère d'un Android à l'autre.
    if sait_appeler:
        touche("HOME"); time.sleep(1)
        ouvrir(test)
        st, vu2 = attendre(lambda s: ecrans(s).get("block"), 15)
        if vu2:
            sh("am", "start", "-a", "android.intent.action.DIAL")
            st, libre = attendre(telephone_devant, 12)
            capture("e04b-enfant-appel-ouvert-ailleurs")
            verdict(libre, "Enfant : appels jamais recouverts, Téléphone ouvert d'ailleurs (par le protocole)",
                    "appli Téléphone ouverte, écran de blocage retiré",
                    "appli %s, blocage %s" % (st.get("pkg"), ecrans(st).get("block")))
    touche("HOME"); time.sleep(1)
    ouvrir(test)
    st, vu = attendre(lambda s: ecrans(s).get("block"), 15)
if vu:
    time.sleep(1.5)   # l'écran de blocage finit de s'afficher (animation d'ouverture)
    # Au doigt sur « Demander… » : la double touche Entrée tombait parfois sur « Code parent : continuer » (30/11/2026)
    toucher_bouton("e05a-enfant-avant-demande", "Demander")
    st, envoyee = attendre(lambda s: len(s.get("pending") or []) > 0, 10)
    capture("e05-enfant-demande-envoyee")
    verdict(envoyee, "Enfant : demande de temps envoyée au parent", "depuis l'écran de blocage", "aucune demande en attente")
    if envoyee:
        rid = (st.get("pending") or [{}])[0].get("id", "")
        r = appel("respond", rid=rid, accept=True, minutes=15)
        st, rouvert = attendre(lambda s: not ecrans(s).get("block") and not ecrans(s).get("pin") and s.get("pkg") == test, 12)
        verdict(r.get("ok") and rouvert, "Enfant : demande acceptée, l'appli se rouvre", "+15 min",
                "réponse %s, appli %s, blocage %s, pavé %s" % (json.dumps(r)[:60], st.get("pkg"), ecrans(st).get("block"), ecrans(st).get("pin")))

# ---------- 6. Paramètres protégés par le code parent ----------
r = appel("set_pin", pinHash=PIN_HASH)
regles(profiles=[])   # plus de couvre-feu ; Paramètres protégés
touche("HOME"); time.sleep(1)
sh("am", "start", "-a", "android.settings.SETTINGS")
st, pave = attendre(lambda s: ecrans(s).get("pin"), 12)
time.sleep(0.8)
lu = texte_lu(capture("e06-enfant-parametres-proteges"))   # ce que l'humain voit : le titre du pavé
autre = pave and "param" not in _plat(lu) and "continuer" in _plat(lu)   # 30/11 : pavé « Continuer (+30 min) » resté ouvert
verdict(pave and not autre, "Enfant : Paramètres protégés par le code parent", "pavé « Paramètres protégés » affiché",
        "pavé d'une autre fenêtre à l'écran : %s" % lu[:100] if autre else "pas de pavé : %s" % json.dumps(ecrans(st)))
pave = pave and not autre
if pave:
    touche("0", "0", "0", "0", "ENTER")
    time.sleep(1.5)
    pad = appel("pin_pending").get("pad") or {}
    verdict(ecrans(appel("status")).get("pin") and pad.get("refusedCount", 0) >= 1, "Enfant : code parent faux refusé",
            pad.get("message", "")[:80], "pavé : %s" % json.dumps(pad)[:100])
    time.sleep(2.8)   # le message « Code refusé » s'efface
    touche(*list(PIN), "ENTER")
    st, ouvert = attendre(lambda s: not ecrans(s).get("pin") and "settings" in s.get("pkg", ""), 10)
    capture("e07-enfant-parametres-ouverts")
    verdict(ouvert, "Enfant : code parent juste, Paramètres ouverts", "", "appli %s, pavé %s" % (st.get("pkg"), ecrans(st).get("pin")))
touche("HOME"); time.sleep(1)

# ---------- 7. Tablette partagée : « Qui utilise la tablette ? » ----------
regles(profiles=[{"id": "leo", "name": "Léo", "emoji": "🦖", "dailyTotalMin": 60}, {"id": "zoe", "name": "Zoé", "emoji": "🦄", "dailyTotalMin": 45}],
       defaultProfile="", protectSettings=False)
ouvrir(test)
st, qui = attendre(lambda s: ecrans(s).get("who"), 15)
capture("e08-enfant-qui-utilise")
verdict(qui, "Enfant : tablette partagée, « Qui utilise la tablette ? »", "", "fenêtre absente : %s" % json.dumps(ecrans(st)))
if qui:
    appel("set_profile", id="zoe")
    st, choisi = attendre(lambda s: not ecrans(s).get("who") and (s.get("profile") or {}).get("id") == "zoe", 10)
    verdict(choisi, "Enfant : profil choisi depuis le téléphone du parent", "Zoé", "profil %s" % json.dumps(st.get("profile"))[:80])

# ---------- 8. Message du parent ----------
r = appel("message", emoji="🍽️", title="À table !", text="Le repas est prêt.")
st, msg = attendre(lambda s: ecrans(s).get("message"), 8)
capture("e09-enfant-message")
verdict(msg, "Enfant : message du parent affiché", "« À table ! »", "message absent")
if msg:
    toucher_bouton("e09a-enfant-message-avant-jarrive", "arrive")   # au doigt sur « J'arrive ! »
    st, ferme = attendre(lambda s: not ecrans(s).get("message"), 8)
    verdict(ferme, "Enfant : « J'arrive ! » referme le message", "", "message toujours affiché")

# ---------- 9. Retour au calme pour la suite du banc ----------
regles(enabled=False, profiles=[])
touche("HOME")
st = appel("status")
verdict(st.get("ok") and vivant(), "Enfant : appli toujours en marche après les tests", "erreurs rattrapées : %s" % st.get("errorsCaught"), "appli arrêtée")
