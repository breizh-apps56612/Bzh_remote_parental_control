#!/usr/bin/env python3
"""Missive de la veille de nuit : un rapport en français simple à partir des résultats de tous les passages.

    python3 -I tools/analyse/missive.py <dossier des résultats> <fichier de sortie GitHub>  > missive.md

Le dossier contient les artefacts téléchargés par .github/workflows/veille.yml :
  matrice/<matrice-…>/  un dossier par émulateur (resume.md, meta.json, relance.txt si relancé)
  banc/                 banc complet + stress sur Android 11 (resume.md, relance.txt si relancé)
  site/site-windows/, site/site-linux/   site dans les navigateurs (resume.md)
  tour/                 tour des écrans (telephone/ecrans.json, tv/ecrans.json, journaux/plantages-*.txt)
  groupes/<groupe-…>/   un dossier par groupe d'appareils synchronisés (resume.md, meta.json, relance.txt si relancé)
GROUPES_BLOQUANTS=1 : un groupe rouge rend la nuit rouge. Sinon (défaut, groupes en rodage depuis le 30/11/2026) : ses
problèmes sont écrits à part, dans « Groupes en rodage », sans bloquer le passage des versions d'essai en stable.
Variables : RESULTATS (résultat de chaque job, JSON de « needs »), RUN_URL, SHA, ESSAI (1 = essai réduit),
VERSION_TEL, VERSION_BOX. Écrit « etat=vert|rouge|instable » et « promouvoir=… » dans le fichier de sortie GitHub.

Essai → stable appli par appli (règle de Paul du 06/12/2026) : chaque problème bloque seulement les applis qu'il touche.
Émulateurs TV → appli TV (« box ») ; téléphones, tablettes, pliables, ordinateurs → appli du parent (« phone »), ou appli
enfant (« enfant ») quand la vérification la nomme. Les versions d'Android pas encore sorties (« préversion ») sont
testées et écrites, sans bloquer. Le reste (banc complet, tour des écrans, groupes bloquants, job sans résultat) bloque
les trois ; le site ne bloque aucune appli. « promouvoir » liste les applis sans aucun problème cette nuit.
Le rapport finit par un repère caché « veille-sha » : la veille suivante ne repasse pas si main n'a pas bougé.
Un essai réduit écrit « veille-essai-sha » à la place : il ne compte pas comme une veille de main.
"""
import datetime
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import matrice  # noqa: E402  (lire / resume : mêmes tableaux que le banc « Tous les Android »)


def lire_resume(dossier):
    r = matrice.lire(dossier)
    try:   # vérifications rouges au premier passage (lignes du tableau) → leurs noms
        texte = open(os.path.join(dossier, "relance.txt"), encoding="utf-8").read().strip()
        noms = [m.group(2).strip() for m in map(matrice.LIGNE.match, texte.splitlines()) if m]
        r["relance"] = ", ".join(noms) or texte or "premier passage rouge"
    except OSError:
        r["relance"] = ""
    return r


APPLIS = ("phone", "box", "enfant")


def applis_touchees(nom_emu, verif=""):
    """Applis qu'un problème sur cet émulateur bloque : TV → appli TV ; sinon appli du parent ou appli enfant."""
    if "TV" in nom_emu:
        return {"box"}
    v = verif.lower()
    if not verif:
        return {"phone", "enfant"}   # émulateur sans résultat : tout ce qui y tourne
    return {"enfant"} if ("enfant" in v or "coloriage" in v) else {"phone"}


def preversion(nom_emu):
    return "préversion" in nom_emu.lower() or "preview" in nom_emu.lower()


def job(resultats, nom):
    return (resultats.get(nom) or {}).get("result", "absent")


def arret(resultats, nom, titre, casse, nb_avant):
    """Job arrêté en erreur (délai dépassé, étape plantée) sans aucune vérification rouge pour l'expliquer : compté en échec."""
    res = job(resultats, nom)
    if res in ("failure", "cancelled") and len(casse) == nb_avant:
        casse.append("**%s** : le passage s'est arrêté en erreur (« %s », délai dépassé ?) — voir le journal du job" % (titre, res))


def main():
    racine = sys.argv[1]
    sortie = sys.argv[2] if len(sys.argv) > 2 else None
    resultats = json.loads(os.environ.get("RESULTATS") or "{}")
    essai = os.environ.get("ESSAI") == "1"
    sha = os.environ.get("SHA", "")
    lignes, casse, instable, rodage, avenir = [], [], [], [], []
    bloque = {a: [] for a in APPLIS}   # appli → problèmes qui la retiennent en essai

    def tout(debut_casse, debut_instable):
        """Problèmes ajoutés depuis ces positions : ils bloquent les trois applis."""
        for c in casse[debut_casse:] + instable[debut_instable:]:
            for a in APPLIS: bloque[a].append(c)

    # --- 1. Tous les Android ---
    n0 = len(casse)
    dm = os.path.join(racine, "matrice")
    passages = []
    if os.path.isdir(dm):
        for d in sorted(os.listdir(dm)):
            p = os.path.join(dm, d)
            if os.path.isdir(p):
                r = lire_resume(p); r.setdefault("nom", r.get("nom") or d.replace("matrice-", "")); passages.append(r)
    if passages:
        verts = sum(1 for r in passages if r["resume"] and not r["ko"])
        etat = "✅" if verts == len(passages) else "❌"
        lignes.append("| Tous les Android | %s %d/%d émulateurs tout verts | %s |" % (
            etat, verts, len(passages), "téléphones, tablettes, pliable, ordinateur, Android TV, Google TV"))
        for r in passages:
            futur = preversion(r["nom"])
            for n, d in r["ko"]:
                t = "**%s** : %s — %s" % (r["nom"], n, d[:180])
                if futur: avenir.append(t); continue
                casse.append(t)
                for a in applis_touchees(r["nom"], n): bloque[a].append(t)
            if not r["resume"]:
                t = "**%s** : pas de résultat (émulateur pas démarré ou passage arrêté)" % r["nom"]
                if futur: avenir.append(t)
                else:
                    casse.append(t)
                    for a in applis_touchees(r["nom"]): bloque[a].append(t)
            elif r["relance"] and not r["ko"] and not futur:
                t = "**%s** : rouge au premier passage, vert à la relance (%s)" % (r["nom"], r["relance"][:200])
                instable.append(t)
                for a in applis_touchees(r["nom"], r["relance"]): bloque[a].append(t)
    else:
        res = job(resultats, "emulateur")
        lignes.append("| Tous les Android | ❌ aucun résultat | job : %s |" % res)
        casse.append("**Tous les Android** : aucun résultat (job « %s »)" % res)
    n1 = len(casse)
    arret(resultats, "emulateur", "Tous les Android", casse, n0)
    if not passages: tout(n0, len(instable))
    else: tout(n1, len(instable))

    # --- 2 à 5 : chaque partie bloque les trois applis (sauf le site, qui n'en bloque aucune) ---
    n0, i0 = len(casse), len(instable)

    # --- 2. Banc complet + stress (Android 11) ---
    n0 = len(casse)
    db = os.path.join(racine, "banc")
    titre = "Banc complet (Android 11)" + ("" if essai else " + stress test") + " + scénarios tirés au sort"
    if os.path.exists(os.path.join(db, "resume.md")):
        r = lire_resume(db)
        etat = "✅" if not r["ko"] else "❌"
        lignes.append("| %s | %s %d/%d vérifications | vidéos, 600 appuis au hasard%s |" % (
            titre, etat, len(r["ok"]), len(r["ok"]) + len(r["ko"]), "" if essai else ", 15 épreuves de stress"))
        casse += ["**%s** : %s — %s" % (titre, n, d[:180]) for n, d in r["ko"]]
        if r["relance"] and not r["ko"]:
            instable.append("**%s** : rouge au premier passage, vert à la relance (%s)" % (titre, r["relance"][:200]))
    else:
        res = job(resultats, "banc-complet")
        lignes.append("| %s | ❌ aucun résultat | job : %s |" % (titre, res))
        casse.append("**%s** : aucun résultat (job « %s »)" % (titre, res))
    arret(resultats, "banc-complet", titre, casse, n0)
    tout(n0, i0)

    # --- 3. Site ---
    n0 = len(casse)
    for systeme, nom in (("windows", "Site sur Windows (Edge, Chrome, Firefox)"), ("linux", "Site sur tablettes et téléphones Android")):
        d = os.path.join(racine, "site", "site-" + systeme)
        if os.path.exists(os.path.join(d, "resume.md")):
            r = lire_resume(d)
            etat = "✅" if not r["ko"] else "❌"
            lignes.append("| %s | %s %d/%d combinaisons | |" % (nom, etat, len(r["ok"]), len(r["ok"]) + len(r["ko"])))
            casse += ["**%s** : %s — %s" % (nom, n, dd[:180]) for n, dd in r["ko"]]
        else:
            lignes.append("| %s | ❌ aucun résultat | job site : %s |" % (nom, job(resultats, "site")))
            casse.append("**%s** : aucun résultat" % nom)

    arret(resultats, "site", "Site", casse, n0)

    # --- 4. Tour des écrans ---
    n0, i0 = len(casse), len(instable)
    dt = os.path.join(racine, "tour")
    nombres = {}
    for cote in ("telephone", "tv"):
        try:
            nombres[cote] = len(json.load(open(os.path.join(dt, cote, "ecrans.json"), encoding="utf-8"))["ecrans"])
        except Exception:
            nombres[cote] = 0
    plantages = []
    dj = os.path.join(dt, "journaux")
    if os.path.isdir(dj):
        for f in sorted(os.listdir(dj)):
            if f.startswith("plantages-"):
                try:
                    if "Process: fr.paul" in open(os.path.join(dj, f), encoding="utf-8", errors="replace").read():
                        plantages.append(f)
                except OSError:
                    pass
    if nombres["telephone"] or nombres["tv"]:
        etat = "❌" if plantages else "✅"
        lignes.append("| Tour des écrans | %s %d écran(s) téléphone, %d écran(s) TV | galerie dans l'artefact « tour-des-applis »%s |" % (
            etat, nombres["telephone"], nombres["tv"], (" ; plantage : " + ", ".join(plantages)) if plantages else ""))
        casse += ["**Tour des écrans** : plantage de notre appli (%s)" % f for f in plantages]
    else:
        res = job(resultats, "tour")
        lignes.append("| Tour des écrans | ❌ aucun écran relevé | job : %s |" % res)
        casse.append("**Tour des écrans** : aucun écran relevé (job « %s »)" % res)
    arret(resultats, "tour", "Tour des écrans", casse, n0)
    tout(n0, i0)
    n0c, i0c = len(casse), len(instable)

    # --- 5. Groupes d'appareils synchronisés ---
    bloquants = os.environ.get("GROUPES_BLOQUANTS") == "1"
    cible = casse if bloquants else rodage
    n0 = len(cible)
    dg = os.path.join(racine, "groupes")
    groupes = []
    if os.path.isdir(dg):
        for d in sorted(os.listdir(dg)):
            p = os.path.join(dg, d)
            if os.path.isdir(p):
                r = lire_resume(p)
                try: r["nom"] = json.load(open(os.path.join(p, "meta.json"), encoding="utf-8")).get("nom") or d
                except (OSError, ValueError): r["nom"] = d.replace("groupe-", "")
                groupes.append(r)
    titre_g = "Groupes synchronisés" + ("" if bloquants else " (en rodage, pas compté)")
    if groupes:
        verts = sum(1 for r in groupes if r["resume"] and not r["ko"])
        lignes.append("| %s | %s %d/%d groupes tout verts | TV, tablette, téléphones des enfants, un ou deux parents |" % (
            titre_g, "✅" if verts == len(groupes) else "❌", verts, len(groupes)))
        for r in groupes:
            cible += ["**Groupe %s** : %s — %s" % (r["nom"], n, dd[:180]) for n, dd in r["ko"]]
            if not r["resume"]:
                cible.append("**Groupe %s** : pas de résultat (émulateurs pas démarrés ou passage arrêté)" % r["nom"])
            elif r["relance"] and not r["ko"]:
                (instable if bloquants else rodage).append("**Groupe %s** : rouge au premier passage, vert à la relance (%s)" % (r["nom"], r["relance"][:200]))
    else:
        res = job(resultats, "groupes")
        lignes.append("| %s | ❌ aucun résultat | job : %s |" % (titre_g, res))
        cible.append("**Groupes synchronisés** : aucun résultat (job « %s »)" % res)
    arret(resultats, "groupes", "Groupes synchronisés", cible, n0)
    tout(n0c, i0c)   # seulement si les groupes sont bloquants (sinon ils vont dans « rodage »)
    promouvoir = [a for a in APPLIS if not bloque[a]]

    vert = not casse and not instable   # instable : pas d'échec compté, mais les versions d'essai ne passent pas en stable
    etat = "vert" if vert else ("rouge" if casse else "instable")
    jour = datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=1))).strftime("%d/%m/%Y")
    out = ["## %s Veille du %s%s" % ({"vert": "✅", "rouge": "❌", "instable": "⚠️"}[etat], jour, " (essai réduit)" if essai else ""), ""]
    out.append("**%s**" % ("Tout est vert : rien à faire." if vert else
                           "%d problème(s) trouvé(s) : voir « Ce qui a cassé »." % len(casse) if casse else
                           "Rien de cassé, mais %d passage(s) instable(s) (rouge puis vert) : les applis qu'ils touchent restent en essai cette nuit." % len(instable)))
    out.append("")
    out.append("Version testée : téléphone %s, Box %s — commit `%s`." % (
        os.environ.get("VERSION_TEL", "?"), os.environ.get("VERSION_BOX", "?"), sha[:7]))
    out += ["", "| Partie | Résultat | Détail |", "|---|---|---|"] + lignes + [""]
    if casse:
        out += ["### Ce qui a cassé", ""] + ["- " + c.replace("|", "/") for c in casse[:60]]
        if len(casse) > 60:
            out.append("- … et %d autre(s) : voir le passage complet." % (len(casse) - 60))
        out.append("")
    noms = {"phone": "appli du parent", "box": "appli TV", "enfant": "appli enfant"}
    if not essai:
        out += ["### Essai → stable cette nuit (appli par appli)", ""]
        for a in APPLIS:
            out.append("- **%s** : %s" % (noms[a], "passe en stable (aucun problème qui la touche)" if not bloque[a]
                                          else "reste en essai (%d problème(s) qui la touchent)" % len(bloque[a])))
        out.append("")
    if avenir:
        out += ["### Versions d'Android pas encore sorties (écrit, ne bloque pas)", ""] + ["- " + c.replace("|", "/") for c in avenir[:30]] + [""]
    if rodage:
        out += ["### Groupes en rodage (problèmes écrits, nuit pas bloquée)", ""] + ["- " + c.replace("|", "/") for c in rodage[:40]] + [""]
    if instable:
        out += ["### Instable (rouge puis vert à la relance : l'appli touchée reste en essai cette nuit)", ""] + ["- " + i.replace("|", "/") for i in instable[:30]] + [""]
    out.append("À vérifier de toute façon sur la vraie Freebox : Oqee et la télécommande Free (aucun émulateur ne les a).")
    if os.environ.get("RUN_URL"):
        out.append("")
        out.append("Détails, captures, vidéos et journaux : [passage complet](%s)." % os.environ["RUN_URL"])
    out.append("")
    # Un essai réduit (branche veille/…) ne pose pas le repère de la vraie veille : sinon, une fois la branche
    # fusionnée sur le même commit, la veille de main croyait l'avoir déjà faite et ne tournait pas (07 et 08/12/2026).
    out.append("<!-- %s: %s -->" % ("veille-essai-sha" if essai else "veille-sha", sha))
    sys.stdout.write("\n".join(out) + "\n")
    if sortie:
        with open(sortie, "a", encoding="utf-8") as o:
            o.write("etat=%s\n" % etat)
            o.write("promouvoir=%s\n" % " ".join(promouvoir))


if __name__ == "__main__":
    main()
