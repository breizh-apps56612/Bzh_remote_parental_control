#!/usr/bin/env python3
"""Tests ciblés : quels tests lancer d'après les fichiers modifiés (.github/workflows/tests.yml).

    git diff --name-only … | python3 -I tools/analyse/zones.py <fichier de sortie GitHub> <fichier de résumé>

Chaque fichier modifié est rattaché à une ou plusieurs zones par la CARTE ci-dessous (la première règle qui
correspond gagne). Un fichier de l'appli téléphone, de la Box ou du code commun qui n'est pas dans la carte lance
TOUS les tests de son appli : rien ne passe sans test. Le socle (installation, démarrage, sécurité et appairage,
plantages) passe toujours dès qu'une partie (téléphone ou TV) est testée.

Zones TV : code-parent, multi (plusieurs téléphones), accueil (Qui regarde ?, pastille, vraies touches),
protection (contournements par l'enfant), activite (détail des séances). Zones téléphone : menus, theme,
appuis (appuis au hasard). Site : site. « tout » : tout (changement du banc lui-même ou de la compilation).

À chaque nouvelle fonction ou nouveau fichier : ajouter sa ligne dans la carte (et son test dans ci-emulateurs.sh).
"""
import re
import sys

TV = {"code-parent", "multi", "accueil", "protection", "activite"}
TEL = {"menus", "theme", "appuis"}
TOUT = TV | TEL | {"site"}
A = "app/src/main/java/fr/paul/telecommande/"
B = "box/src/main/java/fr/paul/telecommande/box/"
S = "shared/src/main/java/fr/paul/telecommande/shared/"

# (motif, zones) — « socle-tv » / « socle-tel » : seulement le socle de cette partie ; aucune zone : rien à tester
CARTE = [
    # --- Le banc lui-même et la compilation : tout ---
    (r"tools/analyse/(ci-emulateurs\.sh|emu-lib\.sh|zones\.py)$", {"tout"}),
    (r"\.github/workflows/tests\.yml$", {"tout"}),
    (r"(build\.gradle\.kts|settings\.gradle\.kts|gradle\.properties)$", {"tout"}),   # fichiers de la racine seulement
    (r"tools/analyse/test_code_parent\.py$", {"code-parent"}),
    (r"tools/analyse/test_multi_telephones\.py$", {"multi"}),
    (r"tools/analyse/test_contournement\.py$", {"protection"}),
    (r"tools/analyse/boxcli\.py$", {"socle-tv", "code-parent", "multi", "activite"}),
    (r"tools/analyse/lire_code\.py$", {"socle-tv", "multi"}),   # lecture du code d'appairage sur les captures
    (r"tools/analyse/site_navigateurs\.py$", {"site"}),
    # veille de nuit seulement (stress, tous les Android, tour des écrans, missive) : rien de ciblé
    (r"tools/analyse/(stress\.sh|matrice\.py|matrice-lib\.sh|tour\.py|tour\.sh|missive\.py)$", set()),
    (r"\.github/workflows/(veille|build-android)\.yml$", set()),
    # --- Site ---
    (r"site/", {"site"}),
    (r"tools/build_site\.py$", {"site"}),
    # --- Box (TV) ---
    (B + r"GuardService\.kt$", {"protection", "accueil"}),
    (B + r"Overlays\.kt$", {"protection", "code-parent"}),
    (B + r"Server\.kt$", {"socle-tv", "code-parent", "multi", "activite"}),
    (B + r"BoxStore\.kt$", {"code-parent", "multi", "protection", "accueil"}),
    (B + r"(ProfileBadge|BoxUi|SetupActivity|TvGuide|Media)\.kt$", {"accueil"}),
    (B + r"UsageLog\.kt$", {"activite", "protection"}),
    (B + r"(UpdateActivity|BoxLog)\.kt$", {"socle-tv"}),
    (r"box/build\.gradle\.kts$", {"socle-tv"}),   # le plus souvent : numéro de version
    (r"box/src/main/(AndroidManifest\.xml|res/xml/)", {"socle-tv", "protection"}),
    (r"box/src/main/res/", {"socle-tv", "accueil"}),
    # --- Code commun (téléphone + TV) ---
    (S + r"(Spake2|SelfSignedCert|BoxProtocol)\.kt$", {"socle-tv", "socle-tel", "multi"}),
    (S + r"PhonePins\.kt$", {"code-parent", "multi"}),
    (S + r"RulesSync\.kt$", {"multi"}),
    (S + r"(ClockGuard|Guards|OutageWatch)\.kt$", {"protection"}),
    (S + r"(BoxRules|Contract|Programs|RulesAdvisor)\.kt$", {"protection", "multi", "menus"}),
    (S + r"Updater\.kt$", {"socle-tv", "socle-tel"}),
    (r"shared/build\.gradle\.kts$", {"socle-tv", "socle-tel"}),
    (r"shared/src/test/", set()),   # tests JUnit du code commun : passent dans le build Android
    # --- Téléphone ---
    (A + r"ui/(SettingsActivity|AdminMenu|MainActivity|AuroraNav|HomeOverviewActivity|Tour|HelpActivity|Premium|Ui|Motion|TileSheet|SegmentBar)\.kt$", {"menus", "theme", "appuis"}),
    (A + r"(ui/(RemoteActivity|TouchpadView|KeyboardSheet|MouseHold|BtMouseActivity|VestelSetup)\.kt|drivers/|youtube/|service/|core/(BtMouse|DriverHub|Discovery|AppCatalog|AppIcons)\.kt)", {"theme", "appuis"}),
    (A + r"ui/(ParentAuth|PinApproveActivity|PinResetActivity|RequestApproveActivity|ProgramApproveActivity)\.kt$", {"code-parent", "appuis"}),
    (A + r"(core/(BoxClient|BoxLink|BoxSession|PhoneIdentity|ApkServer)|ui/(BoxPairing|InstallBoxActivity))\.kt$", {"socle-tv", "multi", "appuis"}),
    (A + r"(ui/(StatsActivity|ActivityChartView|BarChartView|PieChartView)|core/(UsageDb|TvMonitor))\.kt$", {"activite", "appuis"}),
    (A + r"(ui/(ContractActivity|RulesWizardActivity|FaderView|BoxRulesActivity|ParentalActivity|BoxDashboardActivity|BoxActions|ShareToTvActivity)|core/(Parental|Model|DeviceStore))\.kt$", {"multi", "menus", "appuis"}),
    (A + r"(ui/PhoneUpdate|core/DiagLog|App)\.kt$", {"socle-tel"}),
    (r"app/src/main/res/values-night/", {"theme"}),
    (r"app/src/main/res/", {"menus", "theme"}),
    (r"app/src/main/AndroidManifest\.xml$", {"socle-tel", "appuis"}),
    (r"app/build\.gradle\.kts$", {"socle-tel", "appuis"}),   # le plus souvent : numéro de version
    # --- Hors carte : tous les tests de son appli ---
    (r"app/", TEL | {"hors-carte"}),
    (r"box/", TV | {"hors-carte"}),
    (r"shared/", TV | TEL | {"hors-carte"}),
]


def zones_de(fichier):
    for motif, z in CARTE:
        if re.match(motif, fichier):
            return set(z)
    return set()   # documentation, icônes, outils hors banc : rien à tester sur émulateur


def main():
    sortie = sys.argv[1] if len(sys.argv) > 1 else None
    resume = sys.argv[2] if len(sys.argv) > 2 else None
    fichiers = [l.strip() for l in sys.stdin if l.strip()]
    tout = "TOUT" in fichiers   # « TOUT » : lancement à la main, ou liste des fichiers inconnue (aucun fichier : rien à tester)
    lignes, zones = [], set()
    for f in fichiers:
        if f == "TOUT":
            continue
        z = zones_de(f)
        hors = "hors-carte" in z
        z.discard("hors-carte")
        if "tout" in z:
            tout = True
        zones |= z
        lignes.append("| `%s` | %s |" % (f, (", ".join(sorted(z)) or "rien à tester") + (" *(hors carte : tous les tests de l'appli)*" if hors else "")))
    if tout:
        zones = set(TOUT) | {"socle-tv", "socle-tel"}
    tv = bool(zones & (TV | {"socle-tv"}))
    tel = bool(zones & (TEL | {"socle-tel"}))
    site = "site" in zones
    liste = " ".join(sorted(z for z in zones if not z.startswith("socle"))) or "aucune"
    if tout:
        liste = "tout"
    if sortie:
        with open(sortie, "a", encoding="utf-8") as o:
            o.write("zones=%s\ntv=%d\ntel=%d\nsite=%d\n" % (liste if liste != "aucune" else "socle", tv, tel, site))
    texte = ["## Tests ciblés : ce qui sera testé", ""]
    texte.append("- Partie TV : **%s** · partie téléphone : **%s** · site : **%s**" % (
        "oui" if tv else "non", "oui" if tel else "non", "oui" if site else "non"))
    texte.append("- Zones : **%s** (+ le socle de chaque partie testée : installation, démarrage, sécurité, appairage, plantages)" % liste)
    if fichiers and not tout:
        texte += ["", "| Fichier modifié | Zones |", "|---|---|"] + lignes[:200]
    elif tout:
        texte.append("- Tout est testé : lancement à la main, changement du banc ou de la compilation, ou liste des fichiers inconnue.")
    print("\n".join(texte))
    if resume:
        with open(resume, "a", encoding="utf-8") as o:
            o.write("\n".join(texte) + "\n")


if __name__ == "__main__":
    main()
