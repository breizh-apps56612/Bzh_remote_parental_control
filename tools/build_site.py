#!/usr/bin/env python3
"""Prépare le site à publier sur Netlify (workflow « Publication », .github/workflows/publication.yml).

    python3 -I tools/build_site.py <dossier des APK du build> <dossier de sortie>

- Copie site/ dans le dossier de sortie.
- Pour chaque appli (téléphone, Box, enfant) : si l'APK du build a un versionCode plus grand que celui en ligne,
  il est publié avec ses notes (publication/notes.json, à écrire avec le numéro de version) ; sinon l'APK et l'entrée
  en ligne sont repris à l'identique (rien ne change pour les utilisateurs de cette appli).
- Écrit version.json (accents échappés, comme en ligne) et affiche ce qui est publié.
Sortie : 0 = prêt ; 1 = erreur (notes manquantes, version plus petite qu'en ligne, APK en ligne abîmé…).
Écrit aussi « applis=… » dans $GITHUB_OUTPUT : la liste des applis publiées (vide si aucune).
"""
import glob
import hashlib
import json
import os
import pathlib
import re
import shutil
import subprocess
import sys
import time
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
BASE = "https://telecommande-box.netlify.app"
# clé de version.json, motif de l'APK du build (artefact « Telecommande-apk »), nom en ligne, nom lisible
APPLIS = [
    ("box", "Telecommande-Box-TV-*.apk", "TelecommandeBox.apk", "Box"),
    ("phone", "Telecommande-telephone-*.apk", "Telecommande.apk", "téléphone"),
    ("enfant", "Telecommande-Enfant-*.apk", "TelecommandeEnfant.apk", "enfant"),
]


def telecharger(url, essais=4):
    for i in range(essais):
        try:
            req = urllib.request.Request(url, headers={"Cache-Control": "no-cache", "User-Agent": "publication"})
            with urllib.request.urlopen(req, timeout=120) as r:
                return r.read()
        except Exception as e:  # réseau instable : on réessaie
            if i == essais - 1:
                raise SystemExit(f"Téléchargement impossible : {url} ({e})")
            time.sleep(5 * (i + 1))


def aapt():
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "/usr/local/lib/android/sdk"
    outils = sorted(glob.glob(f"{sdk}/build-tools/*/aapt"))
    if not outils:
        raise SystemExit("aapt introuvable (SDK Android)")
    return outils[-1]


def version_apk(apk):
    out = subprocess.check_output([aapt(), "dump", "badging", str(apk)], text=True)
    m = re.search(r"versionCode='(\d+)' versionName='([^']*)'", out)
    return int(m.group(1)), m.group(2)


def main():
    apks, sortie = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
    if sortie.exists():
        shutil.rmtree(sortie)
    shutil.copytree(ROOT / "site", sortie)
    en_ligne = json.loads(telecharger(f"{BASE}/version.json"))
    notes = json.loads((ROOT / "publication/notes.json").read_text(encoding="utf-8"))
    donnees, publiees, erreurs = {}, [], []
    for cle, motif, nom, lisible in APPLIS:
        trouves = sorted(apks.glob(motif))
        if len(trouves) != 1:
            erreurs.append(f"{lisible} : APK du build introuvable ({motif})")
            continue
        code, vname = version_apk(trouves[0])
        ancien = en_ligne.get(cle)
        ancien_code = ancien["versionCode"] if ancien else -1
        if code > ancien_code:
            note = (notes.get(cle) or {})
            if note.get("versionCode") != code or not note.get("notes", "").strip():
                erreurs.append(f"{lisible} {vname} ({code}) : notes à écrire dans publication/notes.json "
                               f"(\"{cle}\": {{\"versionCode\": {code}, \"notes\": \"…\"}})")
                continue
            shutil.copy(trouves[0], sortie / nom)
            donnees[cle] = {"versionCode": code, "versionName": vname, "url": f"{BASE}/{nom}",
                            "sha256": hashlib.sha256((sortie / nom).read_bytes()).hexdigest(),
                            "notes": note["notes"].strip()}
            publiees.append(f"{lisible} {vname} ({code}, avant {ancien['versionName'] if ancien else 'rien'})")
        elif code < ancien_code:
            erreurs.append(f"{lisible} : le build ({vname}, {code}) est plus ancien qu'en ligne "
                           f"({ancien['versionName']}, {ancien_code}) — augmenter versionCode")
        else:   # même version : on reprend l'APK et l'entrée en ligne à l'identique
            contenu = telecharger(ancien["url"])
            if hashlib.sha256(contenu).hexdigest() != ancien["sha256"]:
                erreurs.append(f"{lisible} : l'APK en ligne ne correspond pas à son SHA-256")
                continue
            (sortie / nom).write_bytes(contenu)
            donnees[cle] = ancien
    if erreurs:
        print("ERREUR\n- " + "\n- ".join(erreurs))
        return 1
    (sortie / "version.json").write_text(json.dumps(donnees, indent=4, ensure_ascii=True), encoding="utf-8")
    print("Applis publiées : " + (", ".join(publiees) if publiees else "aucune (site seulement)"))
    if os.environ.get("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as f:
            f.write("applis=" + " ".join(c for c, *_ in APPLIS if c in donnees and donnees[c] is not en_ligne.get(c)) + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
