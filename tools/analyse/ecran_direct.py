#!/usr/bin/env python3
"""Écran en direct des émulateurs du banc (flux MJPEG lisible dans une balise <img>).

- Ne capture que quand quelqu'un regarde : sans spectateur, aucune charge pour les tests.
- Lecture seule : aucune commande n'est envoyée aux émulateurs, sauf « screencap ».
- Chaque appel adb a un délai maximum (règle du banc).

Adresses :
  /etat              -> {"ecrans": [{"serie": "emulator-5554", "nom": "Téléphone"}, ...]}
  /flux/<serie>      -> flux d'images (multipart/x-mixed-replace)
  /image/<serie>     -> une seule image
  /                  -> page web avec tous les écrans

Variables : PORT_DIRECT (8765), DIRECT_NOMS ("emulator-5554=Téléphone,emulator-5556=TV"),
            DIRECT_DEMO=1 (images de démonstration, sans émulateur), DIRECT_LARGEUR (480), DIRECT_IPS (5).
"""

import io
import json
import os
import re
import shutil
import socket
import struct
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

try:
    from PIL import Image, ImageDraw
except ImportError:  # sans Pillow : images PNG d'origine, plus lourdes
    Image = None

PORT = int(os.environ.get("PORT_DIRECT", "8765"))
LARGEUR = int(os.environ.get("DIRECT_LARGEUR", "480"))
IPS = float(os.environ.get("DIRECT_IPS", "5"))
DEMO = os.environ.get("DIRECT_DEMO") == "1"
MAX_SPECTATEURS = 6
SERIE_OK = re.compile(r"^[A-Za-z0-9.:_-]{1,40}$")


def noms():
    d = {}
    for morceau in os.environ.get("DIRECT_NOMS", "emulator-5554=Téléphone,emulator-5556=TV").split(","):
        if "=" in morceau:
            k, v = morceau.split("=", 1)
            d[k.strip()] = v.strip()
    return d


def adb():
    """Le même adb que le banc (emu-lib.sh met $ANDROID_HOME/platform-tools en tête du PATH)."""
    for base in (os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT")):
        if base and os.path.exists(os.path.join(base, "platform-tools", "adb")):
            return os.path.join(base, "platform-tools", "adb")
    return shutil.which("adb") or "adb"


def serveur_adb_actif():
    """On ne démarre jamais le serveur adb nous-mêmes : c'est le banc qui le lance (clé adb avant les émulateurs)."""
    try:
        with socket.create_connection(("127.0.0.1", 5037), timeout=0.5):
            return True
    except OSError:
        return False


def ecrans():
    if DEMO:
        return ["emulator-5554", "emulator-5556"]
    if not serveur_adb_actif():
        return []
    try:
        out = subprocess.run(["timeout", "5", adb(), "devices"], capture_output=True, text=True).stdout
    except OSError:
        return []
    return [l.split()[0] for l in out.splitlines()[1:] if l.strip().endswith("device")]


def demo_image(serie, n):
    if Image is None:
        return b"", "image/png"
    tv = serie.endswith("5556")
    w, h = (480, 270) if tv else (270, 600)
    img = Image.new("RGB", (w, h), (12, 14, 22))
    d = ImageDraw.Draw(img)
    x = (n * 6) % w
    d.rectangle([x, h // 2 - 20, x + 40, h // 2 + 20], fill=(124, 140, 255))
    d.text((10, 10), "DEMO " + serie + " #" + str(n), fill=(240, 240, 240))
    d.text((10, 28), time.strftime("%H:%M:%S"), fill=(61, 220, 151))
    b = io.BytesIO()
    img.save(b, "JPEG", quality=70)
    return b.getvalue(), "image/jpeg"


def capture(serie):
    """Une image de l'écran : JPEG réduit si Pillow est là, sinon PNG."""
    if Image is not None:
        r = subprocess.run(["timeout", "6", adb(), "-s", serie, "exec-out", "screencap"], capture_output=True)
        brut = r.stdout
        if len(brut) >= 12:
            w, h = struct.unpack_from("<II", brut, 0)
            taille = w * h * 4
            for entete in (16, 12):  # Android 10+ : 16 octets d'en-tête ; avant : 12
                if 0 < w < 5000 and 0 < h < 5000 and len(brut) >= entete + taille and len(brut) - taille in (12, 16):
                    img = Image.frombuffer("RGBA", (w, h), brut[entete:entete + taille], "raw", "RGBA", 0, 1).convert("RGB")
                    if w > LARGEUR:
                        img = img.resize((LARGEUR, max(1, round(h * LARGEUR / w))), Image.BILINEAR)
                    b = io.BytesIO()
                    img.save(b, "JPEG", quality=68)
                    return b.getvalue(), "image/jpeg"
    r = subprocess.run(["timeout", "6", adb(), "-s", serie, "exec-out", "screencap", "-p"], capture_output=True)
    if r.stdout.startswith(b"\x89PNG"):
        return r.stdout, "image/png"
    return b"", "image/png"


class Capteur:
    """Capture en boucle tant qu'au moins un spectateur regarde cet écran."""

    def __init__(self, serie):
        self.serie = serie
        self.spectateurs = 0
        self.image = (b"", "image/jpeg")
        self.numero = 0
        self.cond = threading.Condition()
        self.fil = None

    def rejoindre(self):
        with self.cond:
            self.spectateurs += 1
            if self.fil is None or not self.fil.is_alive():
                self.fil = threading.Thread(target=self.boucle, daemon=True)
                self.fil.start()

    def quitter(self):
        with self.cond:
            self.spectateurs = max(0, self.spectateurs - 1)

    def boucle(self):
        while True:
            with self.cond:
                if self.spectateurs <= 0:
                    self.fil = None
                    return
            debut = time.time()
            try:
                img = demo_image(self.serie, self.numero) if DEMO else capture(self.serie)
            except Exception:
                img = (b"", "image/jpeg")
            with self.cond:
                if img[0]:
                    self.image = img
                    self.numero += 1
                self.cond.notify_all()
            time.sleep(max(0.0, 1.0 / IPS - (time.time() - debut)))

    def attendre(self, apres, delai=8.0):
        with self.cond:
            self.cond.wait_for(lambda: self.numero > apres, timeout=delai)
            return self.numero, self.image


capteurs = {}
verrou = threading.Lock()


def capteur(serie):
    with verrou:
        if serie not in capteurs:
            capteurs[serie] = Capteur(serie)
        return capteurs[serie]


PAGE = """<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width">
<title>Écrans en direct</title><style>body{background:#07080c;color:#eee;font:14px system-ui;margin:16px}
div{display:inline-block;margin:8px;vertical-align:top}img{max-height:70vh;max-width:90vw;border-radius:12px;background:#111}</style>
<h3>Écrans en direct</h3><div id=e></div><script>
fetch('etat').then(r=>r.json()).then(d=>{e.innerHTML=d.ecrans.map(x=>'<div><p>'+x.nom+'</p><img src="flux/'+x.serie+'"></div>').join('')})
</script>"""


class Gestion(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def entetes(self, code, type_, longueur=None):
        self.send_response(code)
        self.send_header("Content-Type", type_)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Cache-Control", "no-store")
        if longueur is not None:
            self.send_header("Content-Length", str(longueur))
        self.end_headers()

    def envoyer(self, code, type_, corps):
        self.entetes(code, type_, len(corps))
        self.wfile.write(corps)

    def do_GET(self):
        chemin = self.path.split("?")[0].rstrip("/") or "/"
        n = noms()
        if chemin == "/":
            return self.envoyer(200, "text/html; charset=utf-8", PAGE.encode())
        if chemin == "/etat":
            corps = json.dumps({"ecrans": [{"serie": s, "nom": n.get(s, s)} for s in ecrans()]}).encode()
            return self.envoyer(200, "application/json", corps)
        m = re.match(r"^/(flux|image)/(.+)$", chemin)
        if not m or not SERIE_OK.match(m.group(2)) or m.group(2) not in ecrans():
            return self.envoyer(404, "text/plain; charset=utf-8", "Écran inconnu".encode())
        c = capteur(m.group(2))
        if c.spectateurs >= MAX_SPECTATEURS:
            return self.envoyer(503, "text/plain; charset=utf-8", "Trop de spectateurs".encode())
        c.rejoindre()
        try:
            if m.group(1) == "image":
                _, (img, type_) = c.attendre(c.numero - 1 if c.numero else 0)
                return self.envoyer(200 if img else 503, type_, img)
            self.send_response(200)
            self.send_header("Content-Type", "multipart/x-mixed-replace; boundary=cadre")
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Connection", "close")
            self.end_headers()
            vu = -1
            fin = time.time() + 30 * 60  # 30 min au plus par connexion (l'appli se reconnecte)
            while time.time() < fin:
                vu, (img, type_) = c.attendre(vu)
                if not img:
                    continue
                self.wfile.write(b"--cadre\r\nContent-Type: " + type_.encode() + b"\r\nContent-Length: " + str(len(img)).encode() + b"\r\n\r\n" + img + b"\r\n")
                self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError, TimeoutError):
            pass
        finally:
            c.quitter()


if __name__ == "__main__":
    ThreadingHTTPServer.daemon_threads = True
    ThreadingHTTPServer(("127.0.0.1", PORT), Gestion).serve_forever()
