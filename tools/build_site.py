#!/usr/bin/env python3
"""Prépare le site à publier sur Netlify. Deux canaux par appli dans version.json :
  « phone », « box », « enfant »                 : STABLE, ce que reçoivent tous les appareils ;
  « phone_essai », « box_essai », « enfant_essai » : ESSAI, publié le jour même, pour les appareils réglés sur
                                                   « Versions d'essai » (téléphone du parent › Réglages).

    python3 -I tools/build_site.py publier <dossier des APK du build> <sortie>    (workflow « Publication », le jour)
    python3 -I tools/build_site.py promouvoir <sortie>                            (veille de nuit verte)
    python3 -I tools/build_site.py recette <dossier des APK du build> <sortie>    (branche recette/…, site de recette)
    python3 -I tools/build_site.py site <sortie>                                  (site seul : tests du site verts)

publier : une appli dont le versionCode du build dépasse celui en ligne (stable et essai) part en ESSAI, avec ses notes
  (publication/notes.json, à écrire avec le numéro) et le commit ($SHA) ; le stable ne bouge pas.
promouvoir : chaque version d'essai plus récente que le stable devient le stable (même fichier, même empreinte).
site : le site seul (site/ du commit) ; toutes les applis et version.json repris à l'identique depuis le site en ligne.
  Sert quand les tests du site sont verts mais qu'un rouge des applis bloque « publier » : le site n'attend pas les applis.
recette : comme publier, mais directement dans les entrées stables (pas de canal d'essai ni de veille pour la recette).
Variables : SITE_URL (site visé, prod par défaut) ; SOURCE (dossier du commit publié : site/ et publication/notes.json,
  ce dépôt par défaut ; la recette lance ce script de main sur le dossier de sa branche).
Dans tous les cas, tout ce qui ne change pas est repris à l'identique depuis le site en ligne (Netlify remplace tout le
site à chaque publication). Écrit version.json (accents échappés), affiche ce qui change et « applis=… » dans $GITHUB_OUTPUT.
Sortie : 0 = prêt ; 1 = erreur (notes manquantes, version plus petite qu'en ligne, APK pas signé avec la clé officielle,
  APK en ligne abîmé…).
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
SOURCE = pathlib.Path(os.environ.get("SOURCE") or ROOT)
BASE = os.environ.get("SITE_URL") or "https://telecommande-box.netlify.app"
# clé de version.json, motif de l'APK du build (artefact « Telecommande-apk »), fichier stable, fichier d'essai, nom lisible
APPLIS = [
    ("box", "Telecommande-Box-TV-*.apk", "TelecommandeBox.apk", "TelecommandeBoxEssai.apk", "Box"),
    ("phone", "Telecommande-telephone-*.apk", "Telecommande.apk", "TelecommandeEssai.apk", "téléphone"),
    ("enfant", "Telecommande-Enfant-*.apk", "TelecommandeEnfant.apk", "TelecommandeEnfantEssai.apk", "enfant"),
]
# Empreinte SHA-256 du certificat de la clé officielle (secret ANDROID_KEYSTORE_BASE64), la même pour les trois applis.
# Sans ce secret, Gradle signe en silence avec une clé de debug jetable : les appareils déjà installés refuseraient la
# mise à jour. Un APK signé autrement n'est jamais publié.
CERTIFICAT = "aa8c31a6bd84d59a22ea19f0beb1f83cb2402d95e4347c5fd7dda87722e2fa40"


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


def outil(nom):
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "/usr/local/lib/android/sdk"
    outils = sorted(glob.glob(f"{sdk}/build-tools/*/{nom}"))
    if not outils:
        raise SystemExit(f"{nom} introuvable (SDK Android)")
    return outils[-1]


def certificats(apk):
    """Empreintes SHA-256 des certificats qui signent l'APK (vide si la signature est invalide)."""
    r = subprocess.run([outil("apksigner"), "verify", "--print-certs", str(apk)], capture_output=True, text=True)
    if r.returncode != 0:
        return set()
    return set(re.findall(r"certificate SHA-256 digest: ([0-9a-f]{64})", r.stdout))


def version_apk(apk):
    out = subprocess.check_output([outil("aapt"), "dump", "badging", str(apk)], text=True)
    m = re.search(r"versionCode='(\d+)' versionName='([^']*)'", out)
    return int(m.group(1)), m.group(2)


def reprendre(entree, fichier, sortie, erreurs, quoi):
    """Copie à l'identique un APK en ligne (vérifié par son empreinte)."""
    contenu = telecharger(entree["url"])
    if hashlib.sha256(contenu).hexdigest() != entree["sha256"]:
        erreurs.append(f"{quoi} : l'APK en ligne ne correspond pas à son SHA-256")
        return False
    (sortie / fichier).write_bytes(contenu)
    return True


def teste_cette_nuit(essai):
    """Le commit de la version d'essai est-il contenu dans celui que la veille a testé ($VEILLE_SHA) ?"""
    veille, commit = os.environ.get("VEILLE_SHA", ""), essai.get("commit", "")
    if not veille or not commit:
        return bool(veille)   # ancienne entrée sans commit : la veille verte de main la couvre
    return subprocess.run(["git", "-C", str(ROOT), "merge-base", "--is-ancestor", commit, veille],
                          capture_output=True).returncode == 0


def main():
    mode = sys.argv[1] if len(sys.argv) > 1 else ""
    if mode not in ("publier", "promouvoir", "recette", "site"):
        raise SystemExit(__doc__)
    apks = pathlib.Path(sys.argv[2]) if mode in ("publier", "recette") else None
    sortie = pathlib.Path(sys.argv[-1])
    if sortie.exists():
        shutil.rmtree(sortie)
    shutil.copytree(SOURCE / "site", sortie)
    en_ligne = json.loads(telecharger(f"{BASE}/version.json"))
    notes_json = SOURCE / "publication/notes.json"
    notes = json.loads(notes_json.read_text(encoding="utf-8")) if notes_json.exists() else {}
    donnees, changes, erreurs = {}, [], []
    for cle, motif, nom, nom_essai, lisible in APPLIS:
        stable, essai = en_ligne.get(cle), en_ligne.get(cle + "_essai")
        if essai and stable and essai["versionCode"] <= stable["versionCode"]:
            essai = None   # déjà passée en stable : l'entrée d'essai disparaît
        if mode == "site":
            # Site seul : stable et essai repris à l'identique (même fichier, même empreinte)
            if stable and reprendre(stable, nom, sortie, erreurs, lisible): donnees[cle] = stable
            if essai and reprendre(essai, nom_essai, sortie, erreurs, lisible + " (essai)"): donnees[cle + "_essai"] = essai
            continue
        if mode == "promouvoir":
            # Appli par appli (06/12/2026) : PROMOUVOIR = applis sans problème cette nuit (missive), toutes si absent
            permis = os.environ.get("PROMOUVOIR")
            retenue = permis is not None and cle not in permis.split()
            if essai and (retenue or not teste_cette_nuit(essai)):
                print(f"{lisible} {essai['versionName']} : " + ("un problème de la veille la touche, reste en essai" if retenue
                      else "publiée après le début de la veille, reste en essai jusqu'à la prochaine nuit"))
                if stable and reprendre(stable, nom, sortie, erreurs, lisible): donnees[cle] = stable
                if reprendre(essai, nom_essai, sortie, erreurs, lisible + " (essai)"): donnees[cle + "_essai"] = essai
                continue
            if essai:
                contenu = telecharger(essai["url"])
                if hashlib.sha256(contenu).hexdigest() != essai["sha256"]:
                    erreurs.append(f"{lisible} : l'APK d'essai en ligne ne correspond pas à son SHA-256"); continue
                (sortie / nom).write_bytes(contenu)
                donnees[cle] = {k: v for k, v in essai.items() if k != "commit"} | {"url": f"{BASE}/{nom}"}
                changes.append(cle)
                print(f"{lisible} {essai['versionName']} ({essai['versionCode']}) : essai → stable (avant {stable['versionName'] if stable else 'rien'})")
            elif stable and reprendre(stable, nom, sortie, erreurs, lisible):
                donnees[cle] = stable
            continue
        # ---- publier (le jour) : nouvelle version en essai ; recette : directement en stable ----
        # Un rouge bloque seulement l'appli qu'il touche (process du 12/12/2026) : BLOQUEES = applis gardées telles qu'en ligne
        if cle in os.environ.get("BLOQUEES", "").split():
            print(f"{lisible} : un test rouge la touche, elle reste telle qu'en ligne")
            if stable and reprendre(stable, nom, sortie, erreurs, lisible): donnees[cle] = stable
            if essai and reprendre(essai, nom_essai, sortie, erreurs, lisible + " (essai)"): donnees[cle + "_essai"] = essai
            continue
        if mode == "recette":
            essai, cible, fichier = None, cle, nom
        else:
            cible, fichier = cle + "_essai", nom_essai
        trouves = sorted(apks.glob(motif))
        if len(trouves) != 1:
            erreurs.append(f"{lisible} : APK du build introuvable ({motif})"); continue
        code, vname = version_apk(trouves[0])
        ref = max(stable["versionCode"] if stable else -1, essai["versionCode"] if essai else -1)
        if code <= ref and stable and reprendre(stable, nom, sortie, erreurs, lisible):
            donnees[cle] = stable
        elif code > ref and mode == "publier" and stable and reprendre(stable, nom, sortie, erreurs, lisible):
            donnees[cle] = stable
        if code > ref:
            signes = certificats(trouves[0])
            if signes != {CERTIFICAT}:
                erreurs.append(f"{lisible} {vname} ({code}) : APK pas signé avec la clé officielle "
                               f"({', '.join(sorted(signes)) or 'signature invalide'}) — vérifier le secret "
                               f"ANDROID_KEYSTORE_BASE64 (github.com › Settings › Secrets)"); continue
            note = notes.get(cle) or {}
            # Recette : même code que la prod, versionCode + 1000 (build.gradle.kts) ; mêmes notes que la prod
            attendu = (code, code - 1000) if mode == "recette" else (code,)
            if note.get("versionCode") not in attendu or not note.get("notes", "").strip():
                erreurs.append(f"{lisible} {vname} ({code}) : notes à écrire dans publication/notes.json "
                               f"(\"{cle}\": {{\"versionCode\": {code}, \"notes\": \"…\"}})"); continue
            shutil.copy(trouves[0], sortie / fichier)
            donnees[cible] = {"versionCode": code, "versionName": vname, "url": f"{BASE}/{fichier}",
                              "sha256": hashlib.sha256((sortie / fichier).read_bytes()).hexdigest(),
                              "notes": note["notes"].strip(), "commit": os.environ.get("SHA", "")}
            changes.append(cible)
            print(f"{lisible} {vname} ({code}) : publiée " + ("en recette" if mode == "recette" else
                  f"en essai (stable : {stable['versionName'] if stable else 'rien'})"))
        elif code < ref:
            erreurs.append(f"{lisible} : le build ({vname}, {code}) est plus ancien qu'en ligne ({ref}) — augmenter versionCode")
        elif essai and reprendre(essai, nom_essai, sortie, erreurs, lisible + " (essai)"):
            donnees[cle + "_essai"] = essai
    if erreurs:
        print("ERREUR\n- " + "\n- ".join(erreurs))
        return 1
    (sortie / "version.json").write_text(json.dumps(donnees, indent=4, ensure_ascii=True), encoding="utf-8")
    if not changes:
        print("Rien de nouveau " + ("à promouvoir" if mode == "promouvoir" else "pour les applis (site seulement)" if mode == "site" else "en essai (site seulement)"))
    if os.environ.get("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as f:
            f.write("applis=" + " ".join(changes) + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
