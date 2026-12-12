#!/usr/bin/env python3
"""Site de téléchargement sur Windows, tablettes et téléphones Android : vrais navigateurs (Playwright).

  python site_navigateurs.py --systeme windows|linux --site <dossier du site> --out <dossier des résultats>

Pour chaque navigateur, chaque taille d'écran et chaque page (présentation, aide) : page chargée sans erreur, rien de coupé (aucun défilement de côté,
aucun texte qui dépasse de l'écran), toutes les images affichées, liens de téléchargement et ancres du menu présents.
Captures de la page entière dans <out>/captures, tableau dans <out>/resume.md. Code de sortie 1 si une vérification échoue.
Le site est servi depuis le dossier du dépôt (ce qui sera publié), sans les APK ni version.json.
"""
import argparse, functools, http.server, json, os, re, socketserver, sys, threading, time

from playwright.sync_api import sync_playwright

# (navigateur Playwright, canal installé sur la machine ou None, nom affiché, appareil : descripteur Playwright ou (largeur, hauteur))
COMBINAISONS = {
    "windows": [
        ("chromium", "msedge", "Edge", (1366, 768)),
        ("chromium", "msedge", "Edge", (1920, 1080)),
        ("chromium", "msedge", "Edge", (912, 1368)),      # tablette Windows (format Surface, en portrait)
        ("chromium", "chrome", "Chrome", (1366, 768)),
        ("firefox", None, "Firefox", (1366, 768)),
    ],
    "linux": [
        ("chromium", None, "Chrome (Android)", "Galaxy Tab S4"),
        ("chromium", None, "Chrome (Android)", "Galaxy Tab S4 landscape"),
        ("chromium", None, "Chrome (Android)", "Pixel 7"),
        ("chromium", None, "Chrome (Android)", "Galaxy S9+"),
        ("chromium", None, "Chrome (Android)", "Galaxy S5"),
        ("firefox", None, "Firefox", (1280, 720)),
    ],
}

MESURES = """() => {
  const vw = window.innerWidth, out = {};
  out.largeurPage = Math.max(document.documentElement.scrollWidth, document.body ? document.body.scrollWidth : 0);
  out.largeurEcran = vw;
  // Textes, images et boutons visibles qui dépassent du bord droit ou gauche de l'écran (= affichage coupé)
  const coupes = [];
  for (const el of document.querySelectorAll('h1,h2,h3,h4,p,li,a,button,img,small,b,span,td,th,figure,video')) {
    const st = getComputedStyle(el);
    if (st.visibility === 'hidden' || st.display === 'none' || el.closest('[aria-hidden="true"]')) continue;
    const r = el.getBoundingClientRect();
    if (r.width === 0 || r.height === 0) continue;
    let p = el.parentElement, defile = false;
    while (p && p !== document.body) { const o = getComputedStyle(p).overflowX; if (o === 'auto' || o === 'scroll' || o === 'hidden') { defile = true; break; } p = p.parentElement; }
    if (defile) continue;
    if (r.right > vw + 2 || r.left < -2) coupes.push((el.tagName.toLowerCase() + (el.id ? '#' + el.id : '') + ' « ' + (el.innerText || el.alt || '').trim().slice(0, 40) + ' »').replace(/\\s+/g, ' '));
  }
  out.coupes = coupes.slice(0, 8); out.nbCoupes = coupes.length;
  out.images = [...document.images].map(i => ({src: i.getAttribute('src'), ok: i.complete && i.naturalWidth > 0}));
  out.liens = [...document.querySelectorAll('a[href]')].map(a => a.getAttribute('href'));
  out.ids = [...document.querySelectorAll('[id]')].map(e => e.id);
  out.petits = [...document.querySelectorAll('p,li,a,small,span')].filter(e => {
    const r = e.getBoundingClientRect(); return r.width > 0 && (e.innerText || '').trim().length > 3 && parseFloat(getComputedStyle(e).fontSize) < 11; }).length;
  return out;
}"""


# Pages du site vérifiées dans chaque navigateur (la présentation, puis l'aide avec ses onglets)
PAGES = ("index.html", "aide.html")


class Discret(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a): pass


class Serveur(socketserver.ThreadingTCPServer):
    # File d'attente large : sous Windows, la file par défaut (5) refusait des images chargées en même temps
    allow_reuse_address = True
    daemon_threads = True
    request_queue_size = 128


def serveur(dossier):
    gestion = functools.partial(Discret, directory=dossier)
    s = Serveur(("127.0.0.1", 0), gestion)
    threading.Thread(target=s.serve_forever, daemon=True).start()
    return "http://127.0.0.1:%d/index.html" % s.server_address[1]


def main():
    # Console de Windows (cp1252) : ✅ et ❌ s'écrivent en UTF-8
    for flux in (sys.stdout, sys.stderr):
        try: flux.reconfigure(encoding="utf-8", errors="replace")
        except Exception: pass
    ap = argparse.ArgumentParser()
    ap.add_argument("--systeme", required=True, choices=sorted(COMBINAISONS))
    ap.add_argument("--site", default="site")
    ap.add_argument("--out", default="site-resultats")
    a = ap.parse_args()
    os.makedirs(os.path.join(a.out, "captures"), exist_ok=True)
    url = serveur(os.path.abspath(a.site))
    lignes, echecs, resultats = [], 0, []
    nom_sys = {"windows": "Windows", "linux": "Linux (tablettes et téléphones Android)"}[a.systeme]

    def ligne(etat, quoi, detail=""):
        nonlocal echecs
        if etat == "❌": echecs += 1
        lignes.append("| %s | %s | %s |" % (etat, quoi, str(detail).replace("|", "/").replace("\n", " ")[:220]))
        print(etat, quoi, detail, flush=True)

    with sync_playwright() as pw:
        for moteur, canal, nom_nav, appareil in COMBINAISONS[a.systeme]:
            if isinstance(appareil, str):
                options = dict(pw.devices[appareil]); taille = appareil
                if moteur == "firefox": options.pop("is_mobile", None); options.pop("has_touch", None)
            else:
                options = {"viewport": {"width": appareil[0], "height": appareil[1]}}; taille = "%d×%d" % appareil
            quoi = "%s · %s" % (nom_nav, taille)
            nav, note = None, ""
            try:
                nav = getattr(pw, moteur).launch(channel=canal) if canal else getattr(pw, moteur).launch()
            except Exception as e:
                if canal:   # navigateur installé introuvable : celui fourni par Playwright, signalé
                    note = " (%s absent de la machine : moteur %s de Playwright)" % (canal, moteur)
                    try: nav = getattr(pw, moteur).launch()
                    except Exception as e2: ligne("❌", quoi, "navigateur impossible à lancer : %s" % str(e2)[:120]); continue
                else: ligne("❌", quoi, "navigateur impossible à lancer : %s" % str(e)[:120]); continue
            version = nav.version
            for nom_page in PAGES:
                quoi_page = quoi if nom_page == "index.html" else "%s · %s" % (nom_page, quoi)
                note_page = note
                fichier = re.sub(r"[^a-z0-9]+", "-", ("%s-%s-%s%s" % (a.systeme, nom_nav, taille, "" if nom_page == "index.html" else "-" + nom_page[:-5])).lower()).strip("-") + ".png"
                for essai in (1, 2):
                    ctx = nav.new_context(locale="fr-FR", **options)
                    page = ctx.new_page()
                    erreurs = []
                    page.on("pageerror", lambda e: erreurs.append("script : " + str(e)[:120]))

                    def console(msg):   # erreur de la console, avec l'adresse en cause (le texte de Chrome ne la donne pas)
                        if msg.type != "error": return
                        ou = (msg.location or {}).get("url", "") if isinstance(msg.location, dict) else ""
                        if re.search(r"\.apk$|version\.json", ou): return
                        erreurs.append("console : %s%s" % (msg.text[:100], (" (" + ou[-60:] + ")") if ou else ""))
                    page.on("console", console)
                    # Réponses en erreur (404…) avec leur adresse ; APK et version.json ne sont pas dans le dépôt (publiés à part) :
                    # leurs liens sont vérifiés, pas leur téléchargement
                    page.on("response", lambda r: erreurs.append("réponse %d : %s" % (r.status, r.url[-80:])) if r.status >= 400 and not re.search(r"\.apk$|version\.json", r.url) else None)
                    page.on("requestfailed", lambda r: erreurs.append("chargement raté : " + r.url[-80:]) if not re.search(r"\.apk$|version\.json", r.url) else None)
                    charge, rep, m, err = False, None, None, ""
                    try:
                        rep = page.goto(url.rsplit("/", 1)[0] + "/" + nom_page, wait_until="load", timeout=60_000)
                        # Descente jusqu'en bas (images chargées à la demande), puis retour en haut
                        h = page.evaluate("document.body.scrollHeight")
                        for y in range(0, h + 800, 700):
                            page.evaluate("window.scrollTo(0, %d)" % y); time.sleep(0.12)
                        page.evaluate("window.scrollTo(0, 0)"); page.wait_for_load_state("networkidle", timeout=20_000); time.sleep(0.5)
                        # Image chargée à la demande pas encore arrivée (Chrome 1366×768, tv-01-temps-ecoule.webp, 29/11) :
                        # on la montre et on l'attend 5 s ; une image vraiment cassée reste en échec
                        page.evaluate("""async () => {
                          for (const i of [...document.images].filter(i => !(i.complete && i.naturalWidth > 0))) {
                            i.loading = 'eager'; i.scrollIntoView();
                            await new Promise(r => { if (i.complete && i.naturalWidth > 0) return r();
                              i.addEventListener('load', r, {once: true}); i.addEventListener('error', r, {once: true}); setTimeout(r, 5000); });
                          }
                          window.scrollTo(0, 0);
                        }""")
                        m = page.evaluate(MESURES)
                        page.screenshot(path=os.path.join(a.out, "captures", fichier), full_page=True)
                        charge = True
                    except Exception as e:
                        err = str(e)
                    ctx.close()
                    # Connexion refusée par le petit serveur local du banc (pas par le site) : une seconde tentative
                    refus_local = any("ERR_CONNECTION" in e or "chargement raté" in e for e in erreurs)
                    if charge and not refus_local: break
                    if essai == 1: note_page += " (2e essai : connexion refusée par le serveur local du banc)"
                if not charge:
                    ligne("❌", quoi_page, "page non chargée : %s" % err[:150]); continue
                pb = []
                if not rep or rep.status != 200: pb.append("réponse %s" % (rep.status if rep else "absente"))
                if m["largeurPage"] > m["largeurEcran"] + 1: pb.append("défilement de côté : page de %d px pour un écran de %d px" % (m["largeurPage"], m["largeurEcran"]))
                if m["nbCoupes"]: pb.append("%d élément(s) coupé(s) au bord : %s" % (m["nbCoupes"], " ; ".join(m["coupes"][:3])))
                ratees = [i["src"] for i in m["images"] if not i["ok"]]
                if ratees: pb.append("image(s) non affichée(s) : " + ", ".join(ratees[:4]))
                for apk in (("Telecommande.apk", "TelecommandeBox.apk") if nom_page == "index.html" else ()):
                    if not any(l and l.endswith(apk) for l in m["liens"]): pb.append("lien de téléchargement absent : " + apk)
                ancres = [l[1:] for l in m["liens"] if l and l.startswith("#") and len(l) > 1]
                manquantes = sorted({x for x in ancres if x not in m["ids"]})
                if manquantes: pb.append("ancre(s) du menu sans section : " + ", ".join(manquantes))
                if erreurs: pb.append("; ".join(erreurs[:3]))
                detail = "%s %s%s · %d images · capture %s" % (nom_nav, version, note, len(m["images"]), fichier)
                if m["petits"]: detail += " · %d texte(s) en moins de 11 px" % m["petits"]
                ligne("❌" if pb else "✅", quoi_page, (" ; ".join(pb) + " — " if pb else "") + detail)
                resultats.append({"page": nom_page, "navigateur": nom_nav, "version": version, "ecran": taille, "problemes": pb, "capture": fichier})
            nav.close()

    with open(os.path.join(a.out, "resume.md"), "w", encoding="utf-8") as f:
        f.write("# Site sur %s\n\n| | Navigateur · écran | Détail |\n|---|---|---|\n" % nom_sys)
        f.write("\n".join(lignes) + "\n\n")
        f.write("**Tout est vert.**\n" if not echecs else "**%d combinaison(s) en échec.**\n" % echecs)
    json.dump(resultats, open(os.path.join(a.out, "site.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    sys.exit(1 if echecs else 0)


if __name__ == "__main__":
    main()
