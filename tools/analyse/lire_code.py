#!/usr/bin/env python3
"""Lecture du code d'appairage à 6 chiffres sur une capture d'écran (TV ou téléphone / tablette de l'enfant).

    python3 -I tools/analyse/lire_code.py capture.png        → affiche le code (ex. 520581), code de sortie 1 si illisible

Pourquoi : tesseract sur l'écran entier lisait souvent les 5 comme des 9 (le 28/11/2026 : 520 581 lu 920581,
557 335 lu 997335), et l'appairage échouait alors que l'appli affichait le bon code. Lire l'écran avec uiautomator
n'est pas possible : il suspend le service d'accessibilité de l'appli, qui referme alors sa fenêtre d'appairage.

Méthode : les chiffres du code sont les plus grands caractères clairs de l'écran, six à la suite sur une ligne.
On les repère (composantes connexes des pixels clairs), on découpe la ligne, on la met en noir sur blanc à une taille
que tesseract lit bien (64 px), et on ne lui permet que des chiffres. Deuxième avis chiffre par chiffre ; en dernier
recours, l'ancienne lecture de l'écran entier. Dépendances : tesseract, Pillow et numpy (paquets python3-pil,
python3-numpy) ; sans Pillow ou numpy, seule l'ancienne lecture est faite.
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile


def _tesseract(png, psm, chiffres=True):
    opts = ["-c", "tessedit_char_whitelist=0123456789"] if chiffres else []
    try:
        r = subprocess.run(["tesseract", png, "-", "--psm", str(psm), *opts], capture_output=True, timeout=60)
        return r.stdout.decode(errors="replace")
    except Exception:
        return ""


def _ancienne(png):
    """Lecture de l'écran entier (avant le 29/11/2026), en dernier recours."""
    for psm in (11, 6):
        m = re.search(r"\b(\d{3}) ?(\d{3})\b", _tesseract(png, psm, chiffres=False))
        if m:
            return m.group(1) + m.group(2)
    return ""


def _composantes(masque):
    """Composantes connexes (8 voisins) d'un masque booléen, par plages de pixels : [(x0, y0, x1, y1, pixels)]."""
    import numpy as np
    parent = []

    def racine(i):
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i

    plages = []          # (y, début, fin exclue, étiquette)
    avant = []           # plages de la ligne précédente : (début, fin, étiquette)
    for y in range(masque.shape[0]):
        d = np.diff(np.concatenate(([0], masque[y].astype(np.int8), [0])))
        debuts, fins = np.flatnonzero(d == 1), np.flatnonzero(d == -1)
        ici, j = [], 0
        for s, e in zip(debuts.tolist(), fins.tolist()):
            lab = -1
            while j < len(avant) and avant[j][1] < s:   # plages précédentes finies avant celle-ci (8 voisins : fin >= s)
                j += 1
            k = j
            while k < len(avant) and avant[k][0] <= e:
                r = racine(avant[k][2])
                if lab < 0:
                    lab = r
                elif r != lab:
                    parent[r] = lab
                k += 1
            if lab < 0:
                lab = len(parent)
                parent.append(lab)
            ici.append((s, e, lab))
            plages.append((y, s, e, lab))
        avant = ici
    boites = {}
    for y, s, e, lab in plages:
        r = racine(lab)
        b = boites.get(r)
        if b is None:
            boites[r] = [s, y, e, y + 1, e - s]
        else:
            b[0] = min(b[0], s); b[1] = min(b[1], y); b[2] = max(b[2], e); b[3] = max(b[3], y + 1); b[4] += e - s
    return list(boites.values())


def _ligne_du_code(gris):
    """Boîtes des 6 chiffres du code (pixels de l'image), ou None."""
    H = gris.shape[0]
    # Repérage sur l'image réduite de moitié (plus rapide), découpe sur l'image entière
    petit = gris[::2, ::2] > 170
    boites = [(x0 * 2, y0 * 2, x1 * 2, y1 * 2, n * 4) for x0, y0, x1, y1, n in _composantes(petit)]
    cand = []
    for x0, y0, x1, y1, n in boites:
        w, h = x1 - x0, y1 - y0
        if H * 0.035 <= h <= H * 0.24 and h * 0.15 <= w <= h * 1.2 and n >= 0.12 * w * h:
            cand.append((x0, y0, x1, y1))
    cand.sort()
    lignes = []
    for c in cand:
        h = c[3] - c[1]; cy = (c[1] + c[3]) / 2
        for l in lignes:
            lh = l[0][3] - l[0][1]; ly = (l[0][1] + l[0][3]) / 2
            if abs(ly - cy) < 0.25 * lh and abs(lh - h) < 0.25 * lh:
                l.append(c)
                break
        else:
            lignes.append([c])
    six = [l for l in lignes if len(l) == 6]
    if not six:
        return None
    return max(six, key=lambda l: l[0][3] - l[0][1])


def _noir_sur_blanc(gris, x0, y0, x1, y1, hauteur):
    import numpy as np
    from PIL import Image
    H, W = gris.shape
    x0, y0, x1, y1 = max(0, x0), max(0, y0), min(W, x1), min(H, y1)
    morceau = np.where(gris[y0:y1, x0:x1] > 150, 0, 255).astype(np.uint8)   # texte clair → noir, fond → blanc
    im = Image.fromarray(morceau)
    k = hauteur / max(1, im.height)
    im = im.resize((max(1, int(im.width * k)), hauteur), Image.LANCZOS)
    cadre = Image.new("L", (im.width + 40, im.height + 40), 255)
    cadre.paste(im, (20, 20))
    return cadre


def lire(png):
    """Code à 6 chiffres affiché sur la capture [png], ou chaîne vide.
    Sans tesseract sur le runner : erreur claire (veille du 10/12/2026 : « code illisible » sur des captures nettes,
    l'OCR n'avait pas pu être installé)."""
    if not shutil.which("tesseract"):
        raise RuntimeError("OCR absent du runner (tesseract pas installé) : capture nette mais pas lue, pas un bug de l'appli")
    try:
        import numpy as np
        from PIL import Image
    except ImportError:
        return _ancienne(png)
    try:
        gris = np.array(Image.open(png).convert("L"))
    except Exception:
        return ""
    ligne = _ligne_du_code(gris)
    if ligne is None:
        return _ancienne(png)
    marge = int((ligne[0][3] - ligne[0][1]) * 0.25)
    x0 = min(c[0] for c in ligne) - marge; x1 = max(c[2] for c in ligne) + marge
    y0 = min(c[1] for c in ligne) - marge; y1 = max(c[3] for c in ligne) + marge
    with tempfile.TemporaryDirectory() as d:
        p = os.path.join(d, "ligne.png")
        _noir_sur_blanc(gris, x0, y0, x1, y1, 64).save(p)
        rangee = re.sub(r"\D", "", _tesseract(p, 7))
        if len(rangee) == 6:
            return rangee
        # Deuxième avis : chiffre par chiffre
        un_par_un = ""
        for c in ligne:
            q = os.path.join(d, "chiffre.png")
            _noir_sur_blanc(gris, c[0] - marge // 2, c[1] - marge // 2, c[2] + marge // 2, c[3] + marge // 2, 56).save(q)
            t = re.sub(r"\D", "", _tesseract(q, 10))
            un_par_un += t[:1] if t else "?"
        if len(un_par_un) == 6 and "?" not in un_par_un:
            return un_par_un
    return _ancienne(png)


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit("usage : lire_code.py capture.png")
    code = lire(sys.argv[1])
    if code:
        print(code)
    sys.exit(0 if len(code) == 6 else 1)
