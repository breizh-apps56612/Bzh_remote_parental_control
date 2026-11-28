#!/usr/bin/env python3
"""Sous-bancs ciblés : quelles zones de la TV tester, d'après les fichiers changés.

    git diff --name-only BASE HEAD | python3 -I tools/analyse/zones.py
    → ZONES=code_parent,contournement      (ou ZONES=tout, ou ZONES= pour le socle seul)
      ZONES_DETAIL=texte lisible pour le résumé du banc

Toujours joués par le banc, quelle que soit la liste : le socle (installation, sécurité du serveur, appairage SPAKE2,
activité, connexions en masse, message piégé, navigation, plantages) et toute la partie téléphone (elle tourne en même
temps que la TV : elle ne coûte rien en durée).

Zones TV (jouées seulement si un de leurs fichiers a changé) :
    code_parent    pavé du code parent sur la TV, refus affichés            (≈ 1 min 15)
    multi          plusieurs téléphones, règles partagées, un code par parent (≈ 1 min 20)
    accueil        accueil de la TV, pastille retirée, vraies touches (hid)   (≈ 50 s)
    contournement  contournements par l'enfant (Paramètres, heure, accessibilité, arrêt forcé) (≈ 3 min 40)

Règle de prudence : un fichier qui n'est relié à aucune zone précise (cœur de la Box, serveur, code partagé, Gradle,
le banc lui-même, fichier inconnu…) déclenche TOUTES les zones.
"""
import fnmatch
import sys

ZONES = ["code_parent", "multi", "accueil", "contournement"]
NOMS = {"code_parent": "code parent", "multi": "plusieurs téléphones", "accueil": "accueil et touches",
        "contournement": "contournements"}
BOX = "box/src/main/java/fr/paul/telecommande/box/"
TOUT = None  # marqueur : toutes les zones

# (motif, zones) — la première règle qui correspond s'applique. Liste vide = socle seulement.
REGLES = [
    # Rien à voir avec la TV (ou déjà testé ailleurs) : socle seulement
    ("site/*", []), ("*.md", []), ("LICENSE", []), (".gitignore", []),
    ("app/*", []),                       # appli téléphone : partie téléphone du banc (toujours jouée) + tests du build
    ("box/src/test/*", []),              # tests Robolectric de la Box : joués par le build
    ("tools/pc/*", []), ("tools/make_gifs.py", []),
    ("tools/analyse/zones.py", TOUT),    # changer la carte → tout rejouer une fois
    ("tools/analyse/test_code_parent.py", ["code_parent"]),
    ("tools/analyse/test_multi_telephones.py", ["multi"]),
    ("tools/analyse/test_contournement.py", ["contournement"]),
    ("tools/analyse/stress.*", []), ("tools/analyse/matrice*", []), ("tools/analyse/site_navigateurs.py", []),
    ("tools/analyse/tour*", []), ("tools/analyse/direct.sh", []), ("tools/analyse/capture.sh", []),
    ("tools/analyse/preparer.sh", []),
    (".github/workflows/matrice.yml", []), (".github/workflows/site.yml", []), (".github/workflows/screens.yml", []),
    (".github/workflows/emulateur-direct.yml", []), (".github/workflows/tour.yml", []),
    (".github/workflows/build-android.yml", []), (".github/dependabot.yml", []),
    # Box : fichiers dont le rôle est précis
    (BOX + "ProfileBadge.kt", ["accueil"]),
    (BOX + "Overlays.kt", ["code_parent", "contournement", "accueil"]),
    (BOX + "BoxLog.kt", ["code_parent", "contournement"]),
    (BOX + "UsageLog.kt", ["contournement"]),
    (BOX + "TvGuide.kt", []),
    (BOX + "UpdateActivity.kt", []),
    # Tout le reste (GuardService, Server, BoxStore, SetupActivity, Media, BoxUi, ressources, manifeste, Gradle,
    # shared/, ci-emulateurs.sh, emu-lib.sh, boxcli.py, emulateurs.yml, fichier inconnu…) : tout
]


def zones_du_fichier(f):
    for motif, z in REGLES:
        if fnmatch.fnmatch(f, motif):
            return z
    return TOUT


def calculer(fichiers):
    choisies, raisons, tout_par = set(), {}, []
    for f in fichiers:
        z = zones_du_fichier(f)
        if z is TOUT:
            tout_par.append(f)
            continue
        for n in z:
            choisies.add(n)
            raisons.setdefault(n, f)
    if tout_par:
        return "tout", "toutes les zones (fichier relié à toute la TV : " + ", ".join(tout_par[:3]) + \
            (f" et {len(tout_par) - 3} autre(s)" if len(tout_par) > 3 else "") + ")"
    ordre = [z for z in ZONES if z in choisies]
    sautees = [NOMS[z] for z in ZONES if z not in choisies]
    if not ordre:
        txt = "socle seulement"
    else:
        txt = ", ".join(f"{NOMS[z]} ({raisons[z].rsplit('/', 1)[-1]})" for z in ordre)
    if sautees:
        txt += " — non concernées : " + ", ".join(sautees)
    return ",".join(ordre), txt + f" — {len(fichiers)} fichier(s) changé(s)"


if __name__ == "__main__":
    fichiers = [l.strip() for l in sys.stdin if l.strip()]
    if not fichiers:   # diff introuvable ou vide : prudence
        z, d = "tout", "toutes les zones (liste des fichiers changés introuvable)"
    else:
        z, d = calculer(fichiers)
    print(f"ZONES={z}")
    print(f"ZONES_DETAIL={d}")
