#!/usr/bin/env python3
"""Banc « Tous les Android » : liste des émulateurs à lancer (lue chez Google) et résumé de tous les passages.

  python3 matrice.py liste [formats] [versions]   → {"include": [...]} sur une ligne, pour la matrice de GitHub Actions
      formats  : « tous » ou une liste séparée par des virgules parmi telephone, tablette, pliable, ordinateur, tv, googletv
      versions : « toutes » ou une liste d'API séparées par des virgules (ex. « 21,30,36 »)
  python3 matrice.py resume <dossier>               → résumé Markdown sur la sortie + <dossier>/matrice.json
      <dossier> contient un sous-dossier par émulateur (artefact « matrice-… ») avec resume.md et meta.json.

Une version d'Android publiée par Google entre dans la liste toute seule au passage suivant.
Seuls les paquets officiels de Google sont utilisés (dl.google.com), comme pour le banc normal.
"""
import json, os, re, sys, urllib.request, xml.etree.ElementTree as ET

DEPOT = "https://dl.google.com/android/repository/sys-img/%s/sys-img2-%d.xml"
MIN_TELEPHONE, MIN_TV = 21, 23            # minSdk des deux applis (app/build.gradle.kts, box/build.gradle.kts)
ANDROID = {21: "5.0", 22: "5.1", 23: "6.0", 24: "7.0", 25: "7.1", 26: "8.0", 27: "8.1", 28: "9", 29: "10", 30: "11",
           31: "12", 32: "12L", 33: "13", 34: "14", 35: "15", 36: "16", 37: "17"}
FORMATS = {   # format → (dépôt de Google, étiquette de l'image, ABI préférées, version minimale, côté testé, nom affiché)
    "telephone":  ("android", "default", ("x86_64", "x86"), MIN_TELEPHONE, "telephone", "Téléphone"),
    "tablette":   ("android", "default", ("x86_64", "x86"), MIN_TELEPHONE, "telephone", "Tablette"),
    "pliable":    ("android", "default", ("x86_64",), 33, "telephone", "Pliable"),
    "ordinateur": ("android-desktop", "android-desktop", ("x86_64",), MIN_TELEPHONE, "telephone", "Ordinateur (Android)"),
    "tv":         ("android-tv", "android-tv", ("x86", "x86_64"), MIN_TV, "tv", "Android TV"),
    "googletv":   ("google-tv", "google-tv", ("x86", "x86_64"), MIN_TV, "tv", "Google TV"),
}
ORDRE = list(FORMATS)


def version(plateforme):
    """« 30 » → « 11 », « 37.0 » → « 17 », « 37.1 » → « 17 (37.1) »."""
    m = re.match(r"(\d+)(?:\.(\d+))?$", plateforme)
    if not m: return plateforme
    n, mineure = int(m.group(1)), int(m.group(2) or 0)
    v = ANDROID.get(n, str(n - 20))
    return v + (" (%s)" % plateforme if mineure else "")


def cle_tri(plateforme):
    m = re.match(r"(\d+)(?:\.(\d+))?", plateforme)
    return (int(m.group(1)), int(m.group(2) or 0)) if m else (0, 0)


def images(depot):
    """{(plateforme, étiquette, abi): (chemin sdkmanager, canal)} pour un dépôt d'images de Google.
    Canal 0 = stable ; 1 = bêta, 2 = dev, 3 = canary (préversions, installées avec sdkmanager --channel=N)."""
    for n in (4, 3, 2):
        try:
            with urllib.request.urlopen(DEPOT % (depot, n), timeout=60) as r: racine = ET.fromstring(r.read())
            break
        except Exception: racine = None
    if racine is None: raise SystemExit("Liste des images introuvable chez Google : " + depot)
    out = {}
    for p in racine.iter():
        if not p.tag.endswith("remotePackage"): continue
        chemin = p.get("path", "")
        m = re.match(r"system-images;android-([0-9]+(?:\.[0-9]+)?);([^;]+);([^;]+)$", chemin)   # ni -ext, ni CANARY
        if not m or any(c.tag.endswith("obsolete") for c in p): continue
        canal = min([int(c.get("ref", "channel-0").split("-")[-1]) for c in p.iter() if c.tag.endswith("channelRef")] or [0])
        cle = (m.group(1), m.group(2), m.group(3))
        if cle not in out or canal < out[cle][1]: out[cle] = (chemin, canal)   # même image en stable et en préversion : la stable
    return out


def liste(formats="tous", versions="toutes"):
    voulus = ORDRE if formats in ("", "tous") else [f.strip() for f in formats.split(",") if f.strip() in FORMATS]
    apis = None if versions in ("", "toutes") else {v.strip() for v in versions.split(",") if v.strip()}
    caches, entrees = {}, []
    for fmt in voulus:
        depot, etiquette, abis, mini, cote, nom = FORMATS[fmt]
        if depot not in caches: caches[depot] = images(depot)
        dispo = caches[depot]
        plateformes = sorted({p for (p, e, a) in dispo if e == etiquette and cle_tri(p)[0] >= mini}, key=cle_tri)
        if fmt == "pliable": plateformes = plateformes[-1:]                  # un seul : le plus récent
        for p in plateformes:
            if apis is not None and p not in apis and p.split(".")[0] not in apis: continue
            abi = next((a for a in abis if (p, etiquette, a) in dispo), None)
            if not abi: continue
            # Tour de l'appli (captures de chaque écran), 3 min : une seule fois par grand format, sur sa version la plus récente
            # (ordinateur : la plus récente qui n'est pas une préversion)
            stables = [q for q in plateformes if dispo[(q, etiquette, next((x for x in abis if (q, etiquette, x) in dispo), abis[0]))][1] == 0] \
                if fmt == "ordinateur" else plateformes
            tour = 3 if fmt in ("tablette", "pliable", "ordinateur") and stables and p == stables[-1] else 0
            chemin, canal = dispo[(p, etiquette, abi)]
            pre = " (préversion)" if canal else ""
            entrees.append({"format": fmt, "cote": cote, "api": p, "img": chemin, "canal": canal,
                            "nom": ("%s · Android %s · API %s" % (nom, version(p), p) if not fmt.endswith("tv")
                                    else "%s %s · API %s" % (nom, version(p), p)) + pre,
                            "cle": "%s-%s" % (fmt, p), "tour": tour})
    return entrees


# ---------- Résumé ----------

LIGNE = re.compile(r"^\| (✅|❌|ℹ️) \| (.*?) \| (.*) \|$")


def lire(dossier):
    meta = {}
    try: meta = json.load(open(os.path.join(dossier, "meta.json")))
    except Exception: pass
    oks, kos, infos = [], [], []
    try:
        for l in open(os.path.join(dossier, "resume.md"), encoding="utf-8"):
            m = LIGNE.match(l.rstrip("\n"))
            if not m: continue
            (oks if m.group(1) == "✅" else kos if m.group(1) == "❌" else infos).append((m.group(2).strip(), m.group(3).strip()))
        meta["resume"] = True
    except Exception: meta["resume"] = False
    meta.update(ok=oks, ko=kos, info=infos)
    return meta


def resume(racine):
    passages = []
    for d in sorted(os.listdir(racine)):
        p = os.path.join(racine, d)
        if os.path.isdir(p) and (os.path.exists(os.path.join(p, "meta.json")) or os.path.exists(os.path.join(p, "resume.md"))):
            r = lire(p); r.setdefault("cle", d.replace("matrice-", "")); r["artefact"] = d; passages.append(r)
    passages.sort(key=lambda r: (ORDRE.index(r["format"]) if r.get("format") in ORDRE else 99, cle_tri(r.get("api", "0"))))
    verts = sum(1 for r in passages if r["resume"] and not r["ko"])
    total_ko = sum(len(r["ko"]) for r in passages)
    out = ["# Tous les Android — un émulateur par version", ""]
    out.append("**%d émulateurs sur %d tout verts** · %d vérifications en échec au total." % (verts, len(passages), total_ko))
    out.append("")
    for fmt in ORDRE + ["?"]:
        rs = [r for r in passages if r.get("format", "?") == fmt]
        if not rs: continue
        out += ["## " + FORMATS.get(fmt, ("", "", "", 0, "", "Autres"))[5], "", "| Version | Résultat | Détail |", "|---|---|---|"]
        for r in rs:
            nom = r.get("nom", r["cle"])
            if not r["resume"]: etat, det = "⚠️", "pas de résultat (émulateur pas démarré ou passage arrêté) : voir le journal du job"
            elif r["ko"]: etat, det = "❌ %d/%d" % (len(r["ok"]), len(r["ok"]) + len(r["ko"])), " ; ".join(n for n, _ in r["ko"])[:300]
            else: etat, det = "✅ %d/%d" % (len(r["ok"]), len(r["ok"])), ""
            out.append("| %s | %s | %s |" % (nom, etat, det.replace("|", "/")))
        out.append("")
    echecs = [(r, n, d) for r in passages for n, d in r["ko"]]
    if echecs:
        out += ["## Échecs en détail", "", "| Émulateur | Vérification | Détail |", "|---|---|---|"]
        out += ["| %s | %s | %s |" % (r.get("nom", r["cle"]), n, d[:200].replace("|", "/")) for r, n, d in echecs]
        out.append("")
    # Ce qui n'a pas pu être testé sur une version (outil absent de l'émulateur…) : signalé à part, pas compté en échec
    limites = [(r, n, d) for r in passages for n, d in r["info"] if re.search(r"non testable|absent|indisponible|refuse|non ouvert|non atteint", n + " " + d, re.I)]
    if limites:
        out += ["## Non testable sur certaines versions (limites de l'émulateur)", "", "| Émulateur | Vérification | Détail |", "|---|---|---|"]
        out += ["| %s | %s | %s |" % (r.get("nom", r["cle"]), n, d[:160].replace("|", "/")) for r, n, d in limites]
        out.append("")
    out.append("Chaque émulateur a son artefact « matrice-<format>-<API> » : captures, vidéos, journaux, tour des écrans (grands formats).")
    json.dump([{k: r.get(k) for k in ("cle", "format", "api", "nom", "img", "resume", "ok", "ko", "info", "artefact")} for r in passages],
              open(os.path.join(racine, "matrice.json"), "w"), ensure_ascii=False, indent=1)
    return "\n".join(out) + "\n"


def choix_du_message(message):
    """« [matrice formats=tv,googletv versions=23,36] » dans le message d'un commit → (formats, versions)."""
    m = re.search(r"\[matrice([^\]]*)\]", message or "")
    if not m: return "tous", "toutes"
    f = re.search(r"formats?=([a-z,]+)", m.group(1)); v = re.search(r"versions?=([0-9.,]+)", m.group(1))
    return (f.group(1) if f else "tous"), (v.group(1) if v else "toutes")


if __name__ == "__main__":
    if len(sys.argv) >= 2 and sys.argv[1] == "liste":
        formats = sys.argv[2] if len(sys.argv) > 2 else "tous"; versions = sys.argv[3] if len(sys.argv) > 3 else "toutes"
        if formats == "tous" and versions == "toutes" and os.environ.get("MESSAGE"):
            formats, versions = choix_du_message(os.environ["MESSAGE"])
        e = liste(formats, versions)
        if not e: raise SystemExit("Aucun émulateur ne correspond au choix")
        print(json.dumps({"include": e}, ensure_ascii=False, separators=(",", ":")))
    elif len(sys.argv) >= 3 and sys.argv[1] == "resume":
        sys.stdout.write(resume(sys.argv[2]))
    else:
        raise SystemExit(__doc__)
