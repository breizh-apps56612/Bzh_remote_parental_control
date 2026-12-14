#!/usr/bin/env python3
"""Banc : installation simplifiée de l'appli TV (maquettes M1/M2 validées par Paul le 13/12/2026), à la télécommande.

Comme le parent juste après Downloader : l'appli TV s'ouvre sans aucune autorisation. Pour chacune des deux
(« Afficher par-dessus les autres applis », puis « Données d'utilisation ») :
  - l'écran « Autorisation n sur 2 » est affiché, bouton « Autoriser » déjà sélectionné ;
  - OK : les Paramètres s'ouvrent ;
  - OK sur l'interrupteur : l'autorisation est donnée et la TV revient toute seule dans l'appli (sans Retour) ;
  - si la page de l'appli n'existe pas sur cet Android (OK ne donne rien) : Retour, et l'appli doit afficher
    « Votre téléphone prend le relais » (étape KO) ; l'autorisation est alors donnée comme le ferait le relais.
Puis l'écran « Reliez votre téléphone ».

Juges (après coup, jamais à la place du geste) : `appops get` (autorisation donnée ?), `dumpsys window` (qui est devant ?),
`uiautomator dump` (texte affiché : l'appli TV n'a plus de service d'accessibilité, uiautomator est permis).
Touches : `input keyevent` (flèches et OK, comme la télécommande pour ces écrans ordinaires).
Une ligne par vérification : « OK|nom|détail », « KO|nom|détail » ou « INFO|nom|détail ». Variables : TV, OUT.
"""
import os, re, subprocess, time

TV = os.environ.get("TV", "emulator-5556")
OUT = os.environ.get("OUT", ".")
PKG = os.environ.get("PKG_TV", "fr.paul.telecommande.box")
SCHEME = "contratparentaltv-recette" if PKG.endswith(".recette") else "contratparentaltv"
ETAPES = [("SYSTEM_ALERT_WINDOW", "Afficher par-dessus les autres applis", 1),
          ("GET_USAGE_STATS", "Données d'utilisation", 2)]


def adb(*a, t=30):
    try: return subprocess.run(["adb", "-s", TV, *a], capture_output=True, timeout=t).stdout.decode(errors="replace").strip()
    except subprocess.TimeoutExpired: return ""


def ligne(etat, nom, detail=""): print("%s|%s|%s" % (etat, nom, str(detail).replace("|", "/").replace("\n", " ")[:170]), flush=True)


def capture(nom):
    os.makedirs(os.path.join(OUT, "captures"), exist_ok=True)
    try:
        with open(os.path.join(OUT, "captures", nom + ".png"), "wb") as f:
            subprocess.run(["adb", "-s", TV, "exec-out", "screencap", "-p"], stdout=f, timeout=30)
    except Exception: pass


def touche(k): adb("shell", "input", "keyevent", "KEYCODE_" + k); time.sleep(1.2)


def devant():
    """Activité au premier plan (paquet/activité). `dumpsys window windows` ne la montre pas sur Android 11 (carnet du
    04/12) : on lit l'activité reprise dans `dumpsys activity activities`, puis le focus de `dumpsys window` en secours."""
    for cmd, cles in ((("dumpsys", "activity", "activities"), ("mResumedActivity", "ResumedActivity", "topResumedActivity")),
                      (("dumpsys", "window"), ("mCurrentFocus", "mFocusedApp"))):
        for l in adb("shell", *cmd).splitlines():
            if any(k in l for k in cles):
                m = re.search(r"([a-zA-Z0-9_.]+)/([a-zA-Z0-9_.$]+)", l)
                if m: return m.group(1) + "/" + m.group(2)
    return "?"


def accorde(op):
    return "allow" in adb("shell", "appops", "get", PKG, op).lower()


def texte():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", t=40)
    return adb("exec-out", "cat", "/sdcard/ui.xml")


RESUMES = ("allowed", "not allowed", "autorisé", "non autorisé", "autorisée", "non autorisée")


def rang_dans_la_liste(n):
    """Comme le parent qui regarde la liste : à quelle ligne est « Contrat parental TV » ? (lignes = noms d'appli suivis
    de « Allowed / Not allowed »). None si la liste n'est pas lisible. Le texte lu est gardé dans journaux/."""
    xml = texte()
    try:
        os.makedirs(os.path.join(OUT, "journaux"), exist_ok=True)
        with open(os.path.join(OUT, "journaux", "installation-%d-liste.xml" % n), "w") as f: f.write(xml)
    except Exception: pass
    textes = [t for t in re.findall(r'text="([^"]*)"', xml) if t.strip()]
    lignes = [t for i, t in enumerate(textes[:-1]) if textes[i + 1].strip().lower() in RESUMES]
    for i, t in enumerate(lignes):
        if "Contrat parental" in t: return i
    return None


def attendre(cond, delai):
    fin = time.time() + delai
    while time.time() < fin:
        if cond(): return True
        time.sleep(0.7)
    return False


# Départ : l'appli vient d'être installée, aucune autorisation (comme après Downloader)
# « ignore » et non « default » : le banc installe avec -g, qui accorde déjà la permission « par-dessus » (capture du
# 13/12 : l'appli passait directement à « Autorisation 2 sur 2 ») ; l'interrupteur des Paramètres la remet à « allow ».
for op, _, _ in ETAPES: adb("shell", "appops", "set", PKG, op, "ignore")
adb("shell", "am", "force-stop", PKG); time.sleep(1)
adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1", t=60); time.sleep(4)

for op, nom, n in ETAPES:
    xml = texte(); capture("00-installation-%d-ecran" % n)
    if "Autorisation %d sur 2" % n not in xml:
        ligne("KO", "Installation : écran « Autorisation %d sur 2 »" % n, "pas affiché (capture 00-installation-%d-ecran), devant : %s" % (n, devant()))
        break
    ligne("OK", "Installation : écran « Autorisation %d sur 2 »" % n, nom)
    touche("DPAD_CENTER")          # OK : « Autoriser » est déjà sélectionné
    time.sleep(2)
    ouvert = devant(); capture("00-installation-%d-parametres" % n)
    if PKG in ouvert:
        xml = texte()
        if "prend le relais" in xml:
            ligne("OK", "Installation %d : aucun écran sur cet Android, le téléphone prend le relais" % n, "écran de relais affiché")
        else:
            ligne("KO", "Installation %d : OK ouvre les Paramètres" % n, "toujours dans l'appli, ni Paramètres ni relais (capture 00-installation-%d-parametres)" % n)
            break
    else:
        ligne("OK", "Installation %d : OK ouvre les Paramètres" % n, ouvert)
        # Comme le parent : sur la liste de toutes les applis (Android TV), descendre jusqu'à « Contrat parental TV »
        # avant OK (un OK sur la première ligne changerait l'accès d'une autre appli). Rang lu sur l'écran (uiautomator).
        rang = rang_dans_la_liste(n)
        if rang is None:
            ligne("INFO", "Installation %d : « Contrat parental TV » dans la liste" % n,
                  "liste illisible (journaux/installation-%d-liste.xml) : pas d'OK, pour ne pas changer l'accès d'une autre appli" % n)
            touche("BACK")
        else:
            for _ in range(rang): touche("DPAD_DOWN")   # le focus part de la première ligne
        if rang is not None: touche("DPAD_CENTER")   # OK sur « Contrat parental TV »
        donne = attendre(lambda: accorde(op), 6)
        if donne:
            revenu = attendre(lambda: PKG in devant(), 10)
            capture("00-installation-%d-retour" % n)
            if revenu: ligne("OK", "Installation %d : autorisé à la télécommande (flèches jusqu'à l'appli, OK), retour tout seul" % n, "%s, %s ligne(s) plus bas" % (nom, rang))
            else: ligne("KO", "Installation %d : retour tout seul dans l'appli" % n, "autorisé mais la TV reste sur %s (capture 00-installation-%d-retour)" % (devant(), n))
        else:
            # Pas la page de l'appli sur cet Android (liste, ou interrupteur ailleurs) : Retour, l'appli propose le relais
            ligne("INFO", "Installation %d : page de l'appli" % n, "OK sur l'écran ouvert (%s) n'autorise pas : pas la page de l'appli sur cet Android" % ouvert)
            touche("BACK"); time.sleep(1.5)
            if PKG not in devant(): touche("BACK"); time.sleep(1.5)
            xml = texte(); capture("00-installation-%d-relais" % n)
            if "prend le relais" in xml: ligne("OK", "Installation %d : retour sans autoriser, le téléphone prend le relais" % n, "écran de relais affiché")
            else: ligne("KO", "Installation %d : retour sans autoriser, le téléphone prend le relais" % n, "écran de relais absent (capture 00-installation-%d-relais), devant : %s" % (n, devant()))
    if not accorde(op):
        # Relais du téléphone : l'assistant envoie le lien « …://autoriser » par la télécommande d'Android TV (ici par adb,
        # pas encore manipulé depuis le vrai téléphone) ; la TV doit ouvrir un écran des Paramètres.
        adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", SCHEME + "://autoriser"); time.sleep(3)
        ouvert = devant(); capture("00-installation-%d-relais-parametres" % n)
        if PKG not in ouvert: ligne("OK", "Installation %d : le lien du téléphone ouvre l'écran sur la TV (par le protocole)" % n, ouvert)
        else: ligne("KO", "Installation %d : le lien du téléphone ouvre l'écran sur la TV (par le protocole)" % n, "la TV reste sur l'appli (capture 00-installation-%d-relais-parametres)" % n)
        adb("shell", "appops", "set", PKG, op, "allow")   # l'interrupteur, comme guidé par le téléphone
        if PKG not in ouvert:
            revenu = attendre(lambda: PKG in devant(), 10)
            ligne("OK" if revenu else "KO", "Installation %d : relais, retour tout seul dans l'appli une fois autorisé" % n,
                  "" if revenu else "la TV reste sur %s" % devant())
        if PKG not in devant():
            adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1", t=60); time.sleep(3)
else:
    time.sleep(2)
    xml = texte(); capture("00-installation-3-telephone")
    if "Reliez votre téléphone" in xml: ligne("OK", "Installation : écran « Reliez votre téléphone » après les autorisations", "")
    else: ligne("KO", "Installation : écran « Reliez votre téléphone » après les autorisations", "absent (capture 00-installation-3-telephone), devant : %s" % devant())

# ---------- Comme sur la Freebox Player POP (journal du 14/12/2026) : aucun écran « Données d'utilisation » ouvrable ----------
# On ne peut pas installer le système de la Freebox sur un émulateur (ni Oqee : Play Store seulement, pas d'APK libre).
# On reproduit ce qui compte : l'écran « Données d'utilisation » des Paramètres désactivé, l'appli doit le dire
# (« pas de raccourci ») et OK doit quand même ouvrir les Paramètres (Applications / Accès spéciaux), puis revenir seule.
COMPOSANT = "com.android.tv.settings/.device.apps.specialaccess.AppUsageAccessActivity"
def resout():
    """L'accès officiel « Données d'utilisation » mène-t-il encore à un écran ?"""
    return "AppUsageAccess" in adb("shell", "cmd", "package", "resolve-activity", "--brief", "-a", "android.settings.USAGE_ACCESS_SETTINGS")


def sh_err(*a):
    try:
        p = subprocess.run(["adb", "-s", TV, "shell", *a], capture_output=True, timeout=30)
        return (p.stdout + p.stderr).decode(errors="replace").strip()
    except subprocess.TimeoutExpired: return "délai dépassé"


# Sans root d'abord (pm disable-user), sinon avec root (images Android TV sans Play Store : adb root permis), puis on rend la main.
racine = False
trace = sh_err("pm", "disable-user", "--user", "0", COMPOSANT)
if resout():
    subprocess.run(["adb", "-s", TV, "root"], capture_output=True, timeout=30); time.sleep(4)
    subprocess.run(["adb", "-s", TV, "wait-for-device"], capture_output=True, timeout=60)
    racine = True
    trace += " / root : " + sh_err("pm", "disable", COMPOSANT)
if resout():
    ligne("INFO", "Installation façon Freebox (sans écran « Données d'utilisation »)", "non testable : écran des Paramètres pas désactivable ici (%s)" % trace[:110])
else:
    adb("shell", "appops", "set", PKG, "GET_USAGE_STATS", "ignore")
    adb("shell", "am", "force-stop", PKG); time.sleep(1)
    adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LEANBACK_LAUNCHER", "1", t=60); time.sleep(4)
    xml = texte(); capture("00-installation-freebox-ecran")
    if "pas de raccourci" in xml: ligne("OK", "Installation façon Freebox : l'écran dit qu'il n'y a pas de raccourci et donne le chemin", "")
    else: ligne("KO", "Installation façon Freebox : l'écran dit qu'il n'y a pas de raccourci et donne le chemin", "texte absent (capture 00-installation-freebox-ecran)")
    touche("DPAD_CENTER"); time.sleep(2)
    ouvert = devant(); capture("00-installation-freebox-parametres")
    if PKG not in ouvert: ligne("OK", "Installation façon Freebox : OK ouvre quand même les Paramètres", ouvert)
    else: ligne("KO", "Installation façon Freebox : OK ouvre quand même les Paramètres", "rien ne s'ouvre (capture 00-installation-freebox-parametres)")
    adb("shell", "appops", "set", PKG, "GET_USAGE_STATS", "allow")   # le parent a suivi le chemin jusqu'à l'interrupteur
    if PKG not in ouvert:
        revenu = attendre(lambda: PKG in devant(), 10)
        ligne("OK" if revenu else "KO", "Installation façon Freebox : retour tout seul dans l'appli une fois autorisé", "" if revenu else "la TV reste sur %s" % devant())
    sh_err("pm", "enable", COMPOSANT); sh_err("pm", "enable", "--user", "0", COMPOSANT)
if racine:
    subprocess.run(["adb", "-s", TV, "unroot"], capture_output=True, timeout=30); time.sleep(4)
    subprocess.run(["adb", "-s", TV, "wait-for-device"], capture_output=True, timeout=60)
