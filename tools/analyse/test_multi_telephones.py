#!/usr/bin/env python3
"""Banc : plusieurs téléphones sur une même TV (Box 1.4.63).

  - les règles sont les mêmes sur tous les téléphones : la TV les garde et les partage ;
  - un nouveau téléphone récupère les règles depuis la TV ;
  - chaque téléphone garde son propre code parent ; la TV accepte celui de chacun.

Prérequis : téléphone de test A déjà appairé (ID), avec le code parent 1234 posé par test_code_parent.py.
Crée deux téléphones de test de plus (B, C) dans des dossiers à côté de ID ; leurs clés sont effacées à la fin.
Affiche une ligne par vérification : « OK|nom|détail », « KO|nom|détail » ou « INFO|nom|détail ».
"""
import hashlib, json, os, shutil, subprocess, sys, threading, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import boxcli  # noqa: E402  (outil du dépôt : téléphone de test)
import lire_code  # noqa: E402  (lecture du code d'appairage sur une capture)

TV = os.environ.get("TV", "emulator-5556")
OUT = os.environ.get("OUT", ".")
ID_A = boxcli.ID
ID_B, ID_C = ID_A + "-b", ID_A + "-c"
pin = lambda c: hashlib.sha256(("telecommande-pin:" + c).encode()).hexdigest()

def ligne(etat, nom, detail=""): print("%s|%s|%s" % (etat, nom, str(detail).replace("|", "/").replace("\n", " ")[:160]), flush=True)
def verif(cond, nom, detail=""): ligne("OK" if cond else "KO", nom, detail)

def tel(ident):
    """Change le téléphone de test utilisé par boxcli (certificat différent = autre téléphone pour la TV)."""
    boxcli.ID = ident; boxcli.CERT, boxcli.KEY = os.path.join(ident, "c.pem"), os.path.join(ident, "k.pem")
    boxcli.ensure_id()

def appel(ident, cmd, **p):
    tel(ident)
    try: return boxcli.call(cmd, **p)
    except Exception as e: return {"ok": False, "error": "exception : %s" % e}

def adb(*a, t=30):
    try: return subprocess.run(["adb", "-s", TV, *a], capture_output=True, timeout=t).stdout
    except subprocess.TimeoutExpired: return b""

def touches(*k):
    for x in k: adb("shell", "input", "keyevent", "KEYCODE_" + x); time.sleep(0.4)

def capture(nom):
    p = os.path.join(OUT, "captures", nom + ".png")
    with open(p, "wb") as f: f.write(adb("exec-out", "screencap", "-p"))
    return p

def code_tv(nom):
    """Code d'appairage lu sur l'écran de la TV (lire_code.py : la ligne des 6 grands chiffres, lue seule)."""
    try:
        return lire_code.lire(capture(nom))
    except RuntimeError as e:   # OCR absent du runner (veille du 10/12/2026)
        ligne("INFO", "Code non lu", str(e)[:120]); return ""

def pad():
    r = appel(ID_A, "pin_pending"); return r if r.get("pin") else None

def attendre_pad(s=12):
    for _ in range(s * 2):
        p = pad()
        if p: return p
        time.sleep(0.5)
    return None

def taper_code(chiffres):
    """Code tapé sur le pavé de la TV (focus sur « 1 » à l'ouverture), puis touche OK du pavé."""
    time.sleep(1); touches(*list(chiffres)); time.sleep(0.4)
    touches("DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER"); time.sleep(1.5)

def appairer_b():
    """B demande à être appairé ; A (déjà appairé) valide à distance ; B saisit le code lu sur la TV."""
    for essai in range(1, 4):
        if essai > 1: time.sleep(6)   # la TV freine les demandes rapprochées (5 s)
        r = appel(ID_B, "pair_start")
        if not r.get("approval"): ligne("INFO", "Demande d'appairage de B", r); continue
        p = attendre_pad()
        if not p: ligne("INFO", "Validation du parent non affichée", "essai %d" % essai); continue
        if essai == 1: capture("20-tv-valider-nouveau-telephone")
        a = appel(ID_A, "pin_approve", id=p["pin"], title=p.get("title", ""))
        if not a.get("ok"): ligne("INFO", "Validation depuis A refusée", a); continue
        time.sleep(3)
        code = code_tv("21-tv-code-telephone-b" + ("" if essai == 1 else "-%d" % essai))
        if len(code) != 6: ligne("INFO", "Code de B illisible, nouvel essai", "essai %d" % essai); continue
        tel(ID_B); r = boxcli.pair(code)
        if r.get("ok"): return True
        ligne("INFO", "Code de B mal lu, nouvel essai", "essai %d (lu : %s)" % (essai, code))
    return False

def abonne(ident, evenements, prise):
    """Lien permanent d'un téléphone (comme BoxLink) : garde les événements reçus de la TV.
    Lecture sans délai d'attente (un délai rendrait le fichier illisible) : on s'arrête en fermant la prise."""
    tel(ident)
    try:
        s, _ = boxcli.conn(); prise.append(s); f = s.makefile("rwb")
        boxcli.send(f, "subscribe"); s.settimeout(None)
        while True:
            l = f.readline()
            if not l: break
            try: evenements.append(json.loads(l))
            except Exception: pass
    except Exception as e: evenements.append({"erreur": str(e)[:80]})

try:
    # ---------- 1. Code parent de A rangé à part, règles partagées sans code ----------
    r = appel(ID_A, "set_pin", pinHash=pin("1234"))
    verif(r.get("ok") is True, "Code parent du téléphone A enregistré sur la TV", r)
    g = appel(ID_A, "get_rules")
    regles_a = g.get("rules") or {}
    verif(g.get("ok") and not regles_a.get("pinHash") and g.get("hasPin") is True and g.get("myPin") is True,
          "Règles partagées sans aucun code parent dedans", "hasPin=%s myPin=%s" % (g.get("hasPin"), g.get("myPin")))

    # ---------- 2. Deuxième téléphone : validé par le premier, règles récupérées depuis la TV ----------
    if not appairer_b():
        ligne("KO", "Deuxième téléphone appairé (validé à distance par le premier)", "code illisible ou validation impossible : suite non faite")
        sys.exit(0)
    r = appel(ID_B, "status")
    verif(r.get("ok") is True, "Deuxième téléphone appairé (validé à distance par le premier)")
    g = appel(ID_B, "get_rules"); regles_b = g.get("rules") or {}
    meme = regles_b.get("version") == regles_a.get("version") and regles_b.get("profiles") == regles_a.get("profiles") \
        and regles_b.get("enabled") == regles_a.get("enabled")
    verif(g.get("ok") and meme, "Nouveau téléphone : mêmes règles récupérées depuis la TV", "v%s" % regles_b.get("version"))
    verif(g.get("myPin") is False and g.get("hasPin") is True, "Nouveau téléphone : pas encore de code à lui, celui de A protège la TV",
          "myPin=%s" % g.get("myPin"))

    # ---------- 3. Chaque parent son code ----------
    r = appel(ID_B, "set_pin", pinHash=pin("5678"))
    verif(r.get("ok") is True and r.get("pins") == 2, "Code parent différent sur B : la TV garde les deux", r)
    # Un troisième téléphone demande l'appairage : on valide sur la TV avec le code de B, puis avec celui de A
    for qui, chiffres in (("B", "5678"), ("A", "1234")):
        time.sleep(6)
        appel(ID_C, "pair_start")
        if not attendre_pad(): ligne("KO", "Code de %s accepté sur la TV" % qui, "pavé de validation non affiché"); continue
        if qui == "B":   # code faux d'abord : refusé
            taper_code("4321"); p = pad()
            verif(p is not None, "Code inconnu refusé sur la TV", "pavé toujours ouvert" if p else "pavé fermé")
            touches("DPAD_UP", "DPAD_UP", "DPAD_UP", "DPAD_LEFT", "DPAD_LEFT")   # retour sur « 1 »
        taper_code(chiffres)
        capture("22-tv-code-parent-" + qui.lower())
        verif(pad() is None, "Code parent de %s accepté sur la TV" % qui, "chaque parent garde le sien")
        time.sleep(1); touches("BACK")

    # ---------- 4. Une seule version des règles, partagée ----------
    ev, prise = [], []
    t = threading.Thread(target=abonne, args=(ID_A, ev, prise), daemon=True); t.start(); time.sleep(3)
    v0 = regles_b.get("version", 0)
    nouv = dict(regles_b); nouv["enabled"] = False; nouv["dailyTotalMin"] = 75; nouv["version"] = int(time.time() * 1000)
    r = appel(ID_B, "set_rules", rules=nouv, base=v0); v1 = r.get("version", 0)
    verif(r.get("ok") is True and not r.get("conflict") and v1 > v0, "Changement fait sur B accepté par la TV", "v%s → v%s" % (v0, v1))
    for _ in range(20):
        if any(e.get("event") == "rules" for e in ev): break
        time.sleep(0.5)
    for x in prise:
        try: x.close()
        except Exception: pass
    t.join(5)
    recu = [e for e in ev if e.get("event") == "rules"]
    verif(any(e.get("version") == v1 for e in recu), "Changement de B signalé tout de suite à A", "%d événement(s)" % len(recu))
    g = appel(ID_A, "get_rules"); ra = g.get("rules") or {}
    verif(ra.get("dailyTotalMin") == 75 and ra.get("version") == v1, "A récupère les règles changées sur B", "75 min, v%s" % ra.get("version"))
    # A modifie une copie dépassée (partie de v0) : refusé, la TV lui renvoie sa version
    vieux = dict(regles_a); vieux["dailyTotalMin"] = 200; vieux["enabled"] = False
    # base 0 = « pas encore de règles » pour la TV (jamais un conflit) : si la TV partait de v0, la copie de A date d'avant v1
    r = appel(ID_A, "set_rules", rules=vieux, base=v0 or v1 - 1)
    verif(r.get("conflict") is True and (r.get("rules") or {}).get("dailyTotalMin") == 75,
          "Copie dépassée refusée : la TV renvoie sa version", "aucune règle écrasée")
    # Horloge du téléphone en retard : la version ne recule jamais
    ra["version"] = 5; ra["enabled"] = False
    r = appel(ID_A, "set_rules", rules=ra, base=v1)
    verif(r.get("ok") is True and r.get("version", 0) > v1, "Horloge en retard : la version des règles ne recule pas", "v%s" % r.get("version"))

    # ---------- 5. Téléphone retiré : son code est oublié ----------
    appel(ID_B, "unpair")
    r = appel(ID_B, "status")
    verif(r.get("ok") is not True, "Téléphone B retiré : refusé ensuite")
    r = appel(ID_A, "set_pin", pinHash=pin("1234"))
    verif(r.get("pins") == 1, "Code parent du téléphone retiré oublié par la TV", r)
finally:
    tel(ID_A)
    touches("HOME")
    for d in (ID_B, ID_C): shutil.rmtree(d, ignore_errors=True)   # les clés des téléphones de test ne quittent pas le runner
