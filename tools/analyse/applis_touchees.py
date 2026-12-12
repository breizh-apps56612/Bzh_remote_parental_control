#!/usr/bin/env python3
"""Quelles applis un rouge touche-t-il ? (process de Paul du 12/12/2026 : un rouge bloque seulement ce qu'il touche)

    grep -h "ECHEC " journaux*.log | python3 -I tools/analyse/applis_touchees.py
    → première ligne : les applis à garder telles qu'en ligne (« phone box enfant », ou vide), puis une ligne par rouge.

Lit les lignes « ECHEC <nom> <détail> » des tests ciblés. Chaque rouge est rangé par son nom ; un nom qu'aucune règle
ne connaît bloque les trois applis (prudent : jamais pire qu'avant). Une nouvelle sorte de test : une ligne dans REGLES.
"""
import re
import sys

TOUTES = ("phone", "box", "enfant")
# Dans l'ordre : la première règle qui reconnaît le nom l'emporte.
REGLES = [
    (r"^Famille\b", ("box", "enfant")),                      # synchro TV ↔ appareils des enfants
    (r"^Enfant\b", ("enfant",)),                              # test_enfant.py
    (r"^(Mode simple|Réglages|Visite guidée|Accueil vide|Thème|Appli téléphone|Icône adaptative téléphone)"
     r"|plantage \(t[ée]l[ée]phone\)", ("phone",)),           # écrans de l'appli du parent
    (r"code parent|Code parent|Nouveau téléphone|Règles partagées|Copie dépassée|Contournements|Activité"
     r"|téléphone A|sur B", ("phone", "box")),                # échanges téléphone ↔ TV
    (r"TV|Box|Appairage SPAKE2|Mauvais code|Connexion sans certificat|Téléphone inconnu|Téléphone appairé"
     r"|Paramètres|pastille|Code inconnu|Accessibilité|Parent servi|Arrêt forcé|plantage \(tv\)", ("box",)),
]


def applis(nom):
    for motif, quoi in REGLES:
        if re.search(motif, nom):
            return quoi
    return TOUTES


def main():
    bloquees, lignes = set(), []
    for brut in sys.stdin:
        m = re.search(r"ECHEC\s+(.*)", brut)
        if not m:
            continue
        nom = m.group(1).strip()[:160]
        quoi = applis(nom)
        bloquees.update(quoi)
        lignes.append("- %s → %s" % (nom, ", ".join(quoi)))
    print(" ".join(a for a in TOUTES if a in bloquees))
    print("\n".join(lignes))


if __name__ == "__main__":
    main()
