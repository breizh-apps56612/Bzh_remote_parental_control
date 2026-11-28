#!/usr/bin/env python3
"""Banc : code parent refusé → la TV doit l'afficher (Box 1.4.58).

Prérequis : téléphone de test déjà appairé (boxcli.py pair), TV = emulator-5556, OUT = dossier des résultats.
Affiche une ligne par vérification : « OK|nom|détail », « KO|nom|détail » ou « INFO|nom|détail ».
Code parent de test : 1234 (posé pour le test, puis la protection des réglages est remise comme avant).
"""
import hashlib, json, os, subprocess, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import boxcli  # noqa: E402  (outil du dépôt : téléphone de test)

TV = os.environ.get("TV", "emulator-5556")
OUT = os.environ.get("OUT", ".")
boxcli.ensure_id()

def adb(*a, t=30):
    try: return subprocess.run(["adb", "-s", TV, *a], capture_output=True, timeout=t).stdout
    except subprocess.TimeoutExpired: return b""

def touches(*k):
    for x in k: adb("shell", "input", "keyevent", "KEYCODE_" + x); time.sleep(0.4)

def capture(nom):
    with open(os.path.join(OUT, "captures", nom + ".png"), "wb") as f: f.write(adb("exec-out", "screencap", "-p"))
    return os.path.join(OUT, "captures", nom + ".png")

def textes_ecran(png=None):
    """Textes visibles : arbre d'accessibilité de la Box (toutes fenêtres) + lecture de la capture (OCR) en secours."""
    t = []
    try:
        r = boxcli.call("dev_screen", max=1500)
        for w in r.get("windows", []):
            for n in w.get("nodes", []): t += [n.get("text", ""), n.get("desc", "")]
    except Exception as e: t.append("(dev_screen : %s)" % e)
    if png:
        # Deux lectures : le bandeau blanc sur rouge « Code refusé » n'est lu qu'en mode bloc (psm 6) ;
        # sur Android 9 l'arbre d'accessibilité de nos fenêtres n'est pas rafraîchi, la capture fait foi
        for psm in ("6", "11"):
            try: t.append(subprocess.run(["tesseract", png, "-", "-l", "eng", "--psm", psm], capture_output=True, timeout=60).stdout.decode(errors="replace"))
            except Exception: pass
    return " ".join(x for x in t if x)

def ligne(etat, nom, detail=""): print("%s|%s|%s" % (etat, nom, str(detail).replace("|", "/").replace("\n", " ")[:160]), flush=True)

def pad_ouvert():
    try: return boxcli.call("pin_pending")
    except Exception as e: return {"erreur": str(e)}

# Pavé de la TV (Box 1.4.63) : 1 2 3 / 4 5 6 / 7 8 9 / ⌫ 0 OK, « Annuler » à gauche.
# On lit la touche sélectionnée dans l'état du pavé et on avance d'une flèche à la fois, en attendant que la
# sélection ait bougé : plus de délai fixe (avant : le test ratait une fois sur 4 quand la machine était chargée).
GRILLE = {k: (i // 3, i % 3) for i, k in enumerate(["1", "2", "3", "4", "5", "6", "7", "8", "9", "⌫", "0", "OK"])}

def etat_pave():
    return (pad_ouvert().get("pad") or {})

def attendre(cond, delai=5.0):
    fin = time.time() + delai
    while time.time() < fin:
        e = etat_pave()
        if cond(e): return e
        time.sleep(0.25)
    return etat_pave()

def aller(cible):
    """Sélectionne la touche [cible] du pavé avec les flèches. Renvoie True si elle est sélectionnée."""
    for _ in range(14):
        f = etat_pave().get("focus", "")
        if f == cible: return True
        if f == "Annuler" or f not in GRILLE: k = "DPAD_RIGHT"
        else:
            (l, c), (l2, c2) = GRILLE[f], GRILLE[cible]
            k = "DPAD_DOWN" if l2 > l else "DPAD_UP" if l2 < l else "DPAD_RIGHT" if c2 > c else "DPAD_LEFT"
        adb("shell", "input", "keyevent", "KEYCODE_" + k)
        attendre(lambda e: e.get("focus", "") != f, 3.0)
    return etat_pave().get("focus") == cible

regles = boxcli.call("get_rules").get("rules") or {}
avant = (regles.get("protectSettings", True), regles.get("enabled", False))
regles["pinHash"] = hashlib.sha256(b"telecommande-pin:1234").hexdigest()
regles["protectSettings"] = True
regles["enabled"] = True   # contrôle parental actif : sinon la TV ne protège rien
r = boxcli.call("set_rules", rules=regles)
if not r.get("ok"): ligne("KO", "Code parent de test posé sur la TV", r); sys.exit(0)

try:
    # Les réglages de la TV sont protégés : leur ouverture fait apparaître le pavé du code parent
    adb("shell", "am", "start", "-a", "android.settings.SETTINGS"); time.sleep(5)
    p = pad_ouvert()
    if not p.get("pin"):
        adb("shell", "am", "start", "-n", "com.android.tv.settings/.MainSettings"); time.sleep(5); p = pad_ouvert()
    if not p.get("pin"): ligne("KO", "Pavé du code parent ouvert (réglages protégés)", p); sys.exit(0)
    ligne("OK", "Pavé du code parent ouvert (réglages protégés)", p.get("title", ""))
    pid = p["pin"]

    if "pad" not in p: ligne("KO", "État du pavé lisible par le banc", p); sys.exit(0)
    # 1) Code faux tapé avec les chiffres de la télécommande, puis OK du pavé
    touches("9", "9", "9", "9")
    e = attendre(lambda e: e.get("entered") == 4)
    t = textes_ecran()
    # L'état du pavé (4 chiffres reçus) fait foi ; les points ●●●● ne se lisent pas sur l'écran de tous les Android (6.0)
    ok = e.get("entered") == 4
    ligne("OK" if ok else "KO", "Chiffres de la télécommande pris en compte",
          ("" if "●●●●" in t else "4 chiffres reçus (points non lus sur l'écran de cette version)") if ok else "%s %s" % (e, t[:100]))
    avant_refus = e.get("refusedCount", 0)
    if not aller("OK"): ligne("KO", "Touche OK du pavé atteinte aux flèches", etat_pave())
    adb("shell", "input", "keyevent", "KEYCODE_DPAD_CENTER")
    # Le bandeau rouge « Code refusé » ne reste que 2,5 s ; le message rouge « Code incorrect, réessayez. » reste affiché.
    # Exigé : le refus compté par la TV et le message qui reste. Le bandeau est noté s'il a été vu.
    e = attendre(lambda e: e.get("refusedCount", 0) > avant_refus)
    bandeau = False; ok = False
    for i in range(5):
        t = textes_ecran(capture("05-tv-code-faux"))
        bandeau = bandeau or "Code refusé" in t or "Code refuse" in t
        ok = e.get("refusedCount", 0) > avant_refus and "incorrect" in t
        if ok: break
        time.sleep(0.8)
    ligne("OK" if ok else "KO", "Code faux sur la TV : refus affiché",
          ("« Code incorrect » + bandeau « Code refusé »" if bandeau else "« Code incorrect » (bandeau de 2,5 s déjà parti)") if ok else "%s %s" % (e, t[:100]))

    # 2) Code faux tapé sur le téléphone du parent pour cette demande
    r = boxcli.call("pin_failed", id=pid); time.sleep(1)
    t = textes_ecran(capture("06-tv-code-faux-telephone"))
    ok = r.get("shown") is True and ("téléphone du parent" in t or "refusé sur le" in t or "refuse sur le" in t)
    ligne("OK" if ok else "KO", "Code faux sur le téléphone : refus affiché sur la TV", r)

    # 3) Validation du téléphone refusée (demande inconnue) alors que le pavé est à l'écran
    r = boxcli.call("pin_approve", id="demande-inconnue", title="Autre demande"); time.sleep(1)
    t = textes_ecran(capture("07-tv-validation-refusee"))
    ok = r.get("ok") is False and ("Validation du téléphone refusée" in t or "Validation du" in t)
    ligne("OK" if ok else "KO", "Validation du téléphone refusée : affiché sur la TV", r)

    # 4) Le bon code, tapé touche par touche sur le pavé à l'écran avec les flèches, puis OK
    time.sleep(2.8)   # le bandeau rouge du refus précédent s'efface
    tape = 0
    for chiffre in "1234":
        if aller(chiffre):
            adb("shell", "input", "keyevent", "KEYCODE_DPAD_CENTER")
            if attendre(lambda e, n=tape + 1: e.get("entered", 0) >= n, 3.0).get("entered", 0) >= tape + 1: tape += 1
    if tape != 4: ligne("KO", "Bon code tapé aux flèches sur le pavé", "%d chiffre(s) pris sur 4 : %s" % (tape, etat_pave()))
    if aller("OK"): adb("shell", "input", "keyevent", "KEYCODE_DPAD_CENTER")
    fin = time.time() + 5
    while time.time() < fin and pad_ouvert().get("pin"): time.sleep(0.25)
    p = pad_ouvert()
    ligne("OK" if not p.get("pin") else "KO", "Bon code après refus : pavé fermé", "" if not p.get("pin") else p)

    # 4b) Paramètres quittés après le bon code : ils se reverrouillent tout de suite (Box 1.4.63)
    adb("shell", "input", "keyevent", "KEYCODE_HOME"); time.sleep(3)
    adb("shell", "am", "start", "-a", "android.settings.SETTINGS")
    fin = time.time() + 8; p = {}
    while time.time() < fin:
        p = pad_ouvert()
        if p.get("pin"): break
        time.sleep(0.5)
    if not p.get("pin"):   # diagnostic : ce que la Box a vu (appli au premier plan, code) pendant ce passage
        try:
            log = boxcli.call("box_log", max=30000).get("log") or ""
            garde = [l for l in log.splitlines() if any(m in l for m in ("[APPLI]", "[CODE]", "Premier plan"))][-40:]
            with open(os.path.join(OUT, "journaux", "parametres-rouverts.txt"), "w") as j: j.write("\n".join(garde))
        except Exception as e: garde = ["journal illisible : %s" % e]
    ligne("OK" if p.get("pin") else "KO", "Paramètres quittés puis rouverts : code redemandé",
          "" if p.get("pin") else "Paramètres ouverts sans code (journal : journaux/parametres-rouverts.txt)")
    if p.get("pin"): adb("shell", "input", "keyevent", "KEYCODE_BACK"); time.sleep(1)

    # 5) Journal : le refus est noté, jamais les chiffres
    j = json.dumps(boxcli.call("diag"), ensure_ascii=False)
    ok = "Code parent faux tapé sur la TV" in j and "9999" not in j
    ligne("OK" if ok else "KO", "Journal TV : refus noté sans les chiffres")
finally:
    regles["protectSettings"], regles["enabled"] = avant
    boxcli.call("set_rules", rules=regles)
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
