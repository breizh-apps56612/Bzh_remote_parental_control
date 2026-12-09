#!/usr/bin/env python3
"""Banc : contournements par l'enfant (Box 1.4.63).

Prérequis : téléphone de test appairé (boxcli.py pair), TV = emulator-5556, OUT = dossier des résultats.
Une ligne par vérification : « OK|nom|détail », « KO|nom|détail » ou « INFO|nom|détail ».

 1. Entrées directes des Paramètres (date et heure, accessibilité, fiche de l'appli Box, liste des applis) : code parent demandé.
 2. Heure de la TV changée : la Box s'en aperçoit et garde la vraie heure (si l'émulateur accepte de changer l'heure ;
    sinon c'est ClockGuardTest, dans le build, qui le vérifie avec une horloge simulée).
 3. Accessibilité désactivée (ce que ferait un enfant qui a eu accès aux Paramètres) : le téléphone du parent est prévenu,
    et au retour de la protection la coupure est signalée.
 4. Arrêt forcé de l'appli Box : la protection doit revenir seule.
À la fin, la protection est toujours remise en route (les tests suivants du banc en ont besoin).
"""
import hashlib, json, os, subprocess, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import boxcli  # noqa: E402

TV = os.environ.get("TV", "emulator-5556")
OUT = os.environ.get("OUT", ".")
PKG = "fr.paul.telecommande.box"
SERVICE = PKG + "/.GuardService"
HERE = os.path.dirname(os.path.abspath(__file__))
boxcli.ensure_id()

def adb(*a, t=30):
    try: return subprocess.run(["adb", "-s", TV, *a], capture_output=True, timeout=t).stdout.decode(errors="replace").strip()
    except subprocess.TimeoutExpired: return ""

def ligne(etat, nom, detail=""): print("%s|%s|%s" % (etat, nom, str(detail).replace("|", "/").replace("\n", " ")[:170]), flush=True)

def appel(cmd, **p):
    try: return boxcli.call(cmd, **p)
    except Exception as e: return {"ok": False, "erreur": str(e)[:100]}

def box_joignable():
    return appel("status").get("ok") is True

def attendre_box(delai):
    t0 = time.time()
    while time.time() - t0 < delai:
        if box_joignable(): return time.time() - t0
        time.sleep(2)
    return None

def protection_on():
    """Box 1.6, sans accessibilité : le parent redonne les deux autorisations et rouvre l'appli (la protection démarre)."""
    adb("shell", "appops", "set", PKG, "GET_USAGE_STATS", "allow")
    adb("shell", "appops", "set", PKG, "SYSTEM_ALERT_WINDOW", "allow")
    adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1", t=60); time.sleep(4)
    adb("shell", "input", "keyevent", "KEYCODE_HOME")

def remettre_protection():
    """Ce que fait le parent après un arrêt forcé : il ouvre l'appli Box (Android la sort de l'état « arrêtée »),
    puis la protection est réactivée. Renvoie True si la Box répond."""
    if box_joignable(): return True
    adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1", t=60); time.sleep(4)
    if attendre_box(10) is not None: return True
    protection_on()
    if attendre_box(20) is not None: return True
    with open(os.path.join(OUT, "journaux", "protection-apres-arret-force.txt"), "w") as j:
        j.write("appops=" + adb("shell", "appops", "get", PKG) + "\n")
        j.write(adb("shell", "logcat", "-d", "-t", "400", "-s", "ActivityManager:*", t=60))
    global restauree_par
    apk = os.environ.get("APK_BOX", "")   # dernier recours : réinstaller l'appli (comme une mise à jour), puis la protection
    if apk and os.path.exists(apk):
        subprocess.run(["adb", "-s", TV, "install", "-r", "-g", apk], capture_output=True, timeout=180)
        protection_on(); restauree_par = "réinstallation"
        return attendre_box(45) is not None
    return False

restauree_par = "autorisations et appli rouverte"

def diag_kinds(depuis):
    ev = appel("diag").get("events") or []
    return [e for e in ev if isinstance(e, dict) and e.get("at", 0) >= depuis]

def ecoute(secondes, fichier):
    """Téléphone du parent abonné aux alertes de la Box, en tâche de fond."""
    return subprocess.Popen([sys.executable, "-I", os.path.join(HERE, "boxcli.py"), "ecoute", str(secondes)],
                            stdout=open(fichier, "w"), stderr=subprocess.DEVNULL, env=os.environ.copy())

regles = appel("get_rules").get("rules") or {}
sauvegarde = json.loads(json.dumps(regles))
regles.update({"enabled": True, "protectSettings": True, "pinHash": hashlib.sha256(b"telecommande-pin:1234").hexdigest()})
if not appel("set_rules", rules=regles).get("ok"): ligne("KO", "Contournements : règles de test posées", "set_rules refusé"); sys.exit(0)

try:
    # ---------- 1. Entrées directes des Paramètres ----------
    ecrans = [("Date et heure", ["-a", "android.settings.DATE_SETTINGS"]),
              ("Accessibilité", ["-a", "android.settings.ACCESSIBILITY_SETTINGS"]),
              ("Fiche de l'appli Box", ["-a", "android.settings.APPLICATION_DETAILS_SETTINGS", "-d", "package:" + PKG]),
              ("Liste des applis", ["-a", "android.settings.MANAGE_APPLICATIONS_SETTINGS"])]
    for nom, intent in ecrans:
        adb("shell", "input", "keyevent", "KEYCODE_HOME"); time.sleep(2)
        r = adb("shell", "am", "start", *intent)
        if "Error" in r or "unable to resolve" in r.lower():
            ligne("INFO", "Paramètres « %s » : code parent demandé" % nom, "écran absent de cet émulateur"); continue
        pad = None
        for _ in range(24):
            p = appel("pin_pending")
            if p.get("pin"): pad = p; break
            time.sleep(0.5)
        subprocess.run(["adb", "-s", TV, "exec-out", "screencap", "-p"], stdout=open(os.path.join(OUT, "captures", "10-tv-parametres-%s.png" % nom.split()[0].lower().replace("'", "")), "wb"), timeout=30)
        if not pad:
            # Pas de pavé : l'écran des Paramètres est-il vraiment à l'écran (contournement) ou ne s'est-il pas ouvert ?
            act = adb("shell", "dumpsys", "activity", "activities")
            reprise = next((l.strip() for l in act.splitlines() if "mResumedActivity" in l or "ResumedActivity:" in l), "")
            if "settings" not in reprise.lower():
                ligne("INFO", "Paramètres « %s » : code parent demandé" % nom, "écran non ouvert sur cet émulateur (%s)" % reprise[-60:]); continue
        ligne("OK" if pad else "KO", "Paramètres « %s » : code parent demandé" % nom, pad.get("title", "") if pad else "écran ouvert sans code : %s" % reprise[-70:])
        if pad: adb("shell", "input", "keyevent", "KEYCODE_BACK"); time.sleep(1)
    adb("shell", "input", "keyevent", "KEYCODE_HOME"); time.sleep(2)

    # ---------- 1b. Fiche de l'appli TV : code parent même sans règles (profil Parents) (Box 1.4.71) ----------
    # Sur la Freebox, le volet « Applications » de l'accueil ouvrait la fiche (forcer l'arrêt, désinstaller) sans code.
    sans = dict(regles, enabled=False)
    if appel("set_rules", rules=sans).get("ok"):
        time.sleep(2)
        r = adb("shell", "am", "start", "-a", "android.settings.APPLICATION_DETAILS_SETTINGS", "-d", "package:" + PKG)
        pad = None
        if "Error" not in r:
            for _ in range(24):
                p = appel("pin_pending")
                if p.get("pin"): pad = p; break
                time.sleep(0.5)
        subprocess.run(["adb", "-s", TV, "exec-out", "screencap", "-p"], stdout=open(os.path.join(OUT, "captures", "10b-tv-fiche-appli-sans-regles.png"), "wb"), timeout=30)
        if "Error" in r: ligne("INFO", "Fiche de l'appli TV, règles coupées : code parent demandé", "écran absent de cet émulateur")
        else: ligne("OK" if pad else "KO", "Fiche de l'appli TV, règles coupées : code parent demandé", pad.get("title", "") if pad else "fiche ouverte sans code (forcer l'arrêt, désinstaller)")
        if pad: adb("shell", "input", "keyevent", "KEYCODE_BACK"); time.sleep(1)
        adb("shell", "input", "keyevent", "KEYCODE_HOME"); time.sleep(2)
        appel("set_rules", rules=regles); time.sleep(1)

    # ---------- 2. Heure de la TV changée ----------
    avant = int(adb("shell", "date", "+%s") or 0)
    adb("shell", "settings", "put", "global", "auto_time", "0")
    cible = avant - 3 * 3600   # l'enfant recule l'heure de 3 h (sortir du couvre-feu)
    essais = [["shell", "date", "@%d" % cible], ["shell", "cmd", "alarm", "set-time", str(cible * 1000)],
              ["shell", "cmd", "time_detector", "suggest_manual_time", "--elapsed_realtime", "0", "--unix_epoch_time", str(cible * 1000)]]
    change = False
    for e in essais:
        adb(*e); time.sleep(1)
        maint = int(adb("shell", "date", "+%s") or 0)
        if abs(maint - cible) < 120: change = True; break
    if change:
        time.sleep(10)   # la Box mesure l'heure toutes les 4 s
        c = appel("status").get("clock") or {}
        ok = c.get("jumps", 0) >= 1 and abs(c.get("offsetMs", 0) + 3 * 3600_000) < 180_000
        ligne("OK" if ok else "KO", "Heure de la TV reculée de 3 h : la Box garde la vraie heure", c)
        ok = any(e.get("kind") == "clock" for e in diag_kinds(0))
        ligne("OK" if ok else "KO", "Heure changée : le parent est prévenu", "" if ok else "aucune alerte « clock »")
        # Remise à l'heure : retour à l'heure du réseau
        adb("shell", "settings", "put", "global", "auto_time", "1")
        for e in essais: adb(*[x.replace(str(cible * 1000), str(int(time.time() * 1000))).replace("@%d" % cible, "@%d" % int(time.time())) for x in e])
        time.sleep(6)   # la Box relit l'heure toutes les 4 s : retour à l'heure du réseau, plus de correction
    else:
        adb("shell", "settings", "put", "global", "auto_time", "1")
        ligne("INFO", "Heure de la TV changée", "l'émulateur refuse de changer l'heure : vérifié par ClockGuardTest (build, horloge simulée)")

    # ---------- 3. Autorisation retirée (Box 1.6 : « Accès aux données d'utilisation », plus d'accessibilité) ----------
    debut = int(appel("status").get("now", 0) or time.time() * 1000)
    f = os.path.join(OUT, "journaux", "alertes-parent.txt")
    ec = ecoute(20, f); time.sleep(3)
    t0 = time.time()
    adb("shell", "appops", "set", PKG, "GET_USAGE_STATS", "ignore")
    try: ec.wait(timeout=30)
    except subprocess.TimeoutExpired: ec.kill()
    alertes = open(f).read()
    ok = '"protection_off"' in alertes
    ligne("OK" if ok else "KO", "Autorisation retirée : le téléphone du parent est prévenu", "alerte reçue" if ok else alertes[-160:])
    coupee = not box_joignable()
    ligne("INFO", "Autorisation retirée : protection arrêtée", "oui (normal : la Box ne voit plus les applis)" if coupee else "Box encore joignable")
    time.sleep(max(0, 66 - (time.time() - t0)))   # coupure de plus d'une minute
    protection_on()
    d = attendre_box(60)
    ligne("OK" if d is not None else "KO", "Autorisation redonnée : protection de retour", "%.0f s" % d if d is not None else "Box injoignable après 60 s")
    if d is not None:
        time.sleep(3)
        with open(os.path.join(OUT, "journaux", "box-log-contournement.txt"), "w") as j:
            j.write("\n".join(l for l in (appel("box_log", max=20000).get("log") or "").splitlines() if any(m in l for m in ("SERVICE", "DÉCISION", "HORLOGE"))))
        ok = any(e.get("kind") == "protection" for e in diag_kinds(0))
        ligne("OK" if ok else "KO", "Retour de la protection : coupure signalée au parent", "" if ok else "aucune alerte « protection »")

    # ---------- 4. Arrêt forcé de l'appli Box ----------
    if box_joignable():
        pid1 = adb("shell", "pidof", PKG)
        adb("shell", "am", "force-stop", PKG)
        d = attendre_box(20)   # un service planté revient en ≈ 2 s ; après un arrêt forcé, Android ne le relance jamais
        pid2 = adb("shell", "pidof", PKG)
        if d is not None and pid2 and pid2 != pid1: ligne("OK", "Arrêt forcé de l'appli Box : la protection revient seule", "en %.0f s" % d)
        else:
            # Android ne relance jamais une appli arrêtée de force (règle du système). Défenses : Paramètres protégés par
            # le code (vérifié plus haut) et alerte du téléphone du parent (OutageWatch, testé dans le build).
            ligne("INFO", "Arrêt forcé de l'appli Box : la protection ne revient pas seule",
                  "règle d'Android ; parent prévenu par le téléphone après 2 min (OutageWatchTest)")
            # Le parent ouvre l'appli sur la TV : elle doit dire que la protection est arrêtée et comment la relancer
            adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1", t=60); time.sleep(7)
            adb("shell", "uiautomator", "dump", "/sdcard/ui.xml"); xml = adb("exec-out", "cat", "/sdcard/ui.xml")
            subprocess.run(["adb", "-s", TV, "exec-out", "screencap", "-p"], stdout=open(os.path.join(OUT, "captures", "11-tv-protection-arretee.png"), "wb"), timeout=30)
            # Android 11 et + : « La protection est arrêtée » + marche à suivre. Android 7 relance le service puis le coupe
            # lui-même proprement : l'écran dit alors « Activez la protection » (et le parent a reçu « protection désactivée »).
            # Dans tous les cas, jamais « La TV est protégée » quand la protection ne tourne pas.
            # TV 1.6.0 (sans accessibilité) : rouvrir l'appli relance elle-même la protection (service au premier plan).
            # « La TV est protégée » n'est juste que si la protection répond vraiment.
            arretee = "protection est arrêtée" in xml and "redémarrez la TV" in xml
            a_activer = "Activez la protection" in xml
            protegee = "La TV est protégée" in xml
            relancee = protegee and attendre_box(15) is not None
            ok = relancee or ((arretee or a_activer) and not protegee)
            ligne("OK" if ok else "KO", "Après un arrêt forcé : l'appli TV rouverte dit la vérité sur la protection",
                  "protection relancée en rouvrant l'appli" if relancee else
                  ("« La protection est arrêtée », « redémarrez la TV »" if arretee else "« Activez la protection »") if ok else
                  ("« La TV est protégée » alors qu'elle ne répond pas (capture 11)" if protegee else "message absent (capture 11)"))
            ok = remettre_protection()
            ligne("OK" if ok else "KO", "Après un arrêt forcé : protection de retour", "par " + restauree_par if ok else "Box injoignable")
            if ok:
                time.sleep(3)
                ok = any(e.get("kind") == "protection" for e in diag_kinds(0) if "coupée depuis" in e.get("text", "") and e.get("at", 0) > (time.time() - 60) * 1000)
                ligne("OK" if ok else "KO", "Après un arrêt forcé : coupure signalée au parent", "" if ok else "aucune alerte « protection » récente")
    else:
        ligne("KO", "Arrêt forcé de l'appli Box : la protection revient seule", "Box injoignable avant le test")
finally:
    ok = remettre_protection()
    if not ok: ligne("KO", "Contournements : protection remise en route à la fin", "Box injoignable")
    appel("set_rules", rules=sauvegarde)
    adb("shell", "settings", "put", "global", "auto_time", "1")
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
