#!/usr/bin/env python3
"""Lit une capture d'écran comme un humain (OCR) et l'écrit comme un écran uiautomator : une ligne
<node text="…" bounds="[x1,y1][x2,y2]"/> par ligne de texte lue.

Sert de secours au banc quand `uiautomator dump` ne rend rien : sur Android 5.0 et 5.1, la visite guidée s'affiche
bien (capture) mais le dump revient vide (veilles du 02 au 09/12/2026). Les recherches de texte et `toucher` du banc
marchent alors sans changement. Rien si tesseract ou Pillow manquent.

Usage : python3 -I ecran_ocr.py capture.png
"""
import html
import os
import subprocess
import sys


def lignes(png):
    """[(texte, x1, y1, x2, y2)] : gris puis gris inversé (texte clair sur fond sombre), sans doublon."""
    try:
        from PIL import Image, ImageOps
        g = ImageOps.grayscale(Image.open(png))
    except Exception:
        return []
    vues, sortie = set(), []
    for i, im in enumerate((g, ImageOps.invert(g))):
        p = "%s.ocr%d.png" % (png, i)
        try:
            im.save(p)
            r = subprocess.run(["tesseract", p, "-", "--psm", "11", "tsv"], capture_output=True, timeout=60).stdout.decode(errors="replace")
        except Exception:
            r = ""
        finally:
            try:
                os.remove(p)
            except OSError:
                pass
        par_ligne = {}
        for l in r.splitlines()[1:]:
            c = l.split("\t")
            if len(c) < 12 or not c[11].strip():
                continue
            x, y, w, h = (int(v) for v in c[6:10])
            k = next((k for k in par_ligne if abs(k - (y + h / 2)) < max(h, 12)), y + h / 2)
            par_ligne.setdefault(k, []).append((x, y, w, h, c[11]))
        for ws in par_ligne.values():
            ws.sort()
            t = " ".join(w[4] for w in ws)
            if t in vues:
                continue
            vues.add(t)
            sortie.append((t, min(w[0] for w in ws), min(w[1] for w in ws),
                           max(w[0] + w[2] for w in ws), max(w[1] + w[3] for w in ws)))
    return sortie


if __name__ == "__main__":
    for t, x1, y1, x2, y2 in lignes(sys.argv[1]):
        print('<node text="%s" bounds="[%d,%d][%d,%d]"/>' % (html.escape(t, quote=True), x1, y1, x2, y2))
