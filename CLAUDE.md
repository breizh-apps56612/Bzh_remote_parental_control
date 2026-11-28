# Règles du projet

## Banc de test obligatoire

Tout développement (appli téléphone, appli Box, outils) passe par le banc de test émulateurs **avant publication**.
Le propriétaire du projet ne teste plus lui-même : c'est le banc qui teste.

- Workflow : `.github/workflows/emulateurs.yml` (« Émulateurs (téléphone + TV) »), script `tools/analyse/ci-emulateurs.sh`.
- Il se lance tout seul à chaque envoi sur n'importe quelle branche et sur les pull requests du dépôt.
  À la main : `gh workflow run emulateurs.yml -R breizh-apps56612/bzh_remote_parental_control` (choix d'API possibles).
- Les parties téléphone et TV du banc tournent en même temps (le téléphone en tâche de fond, recollé au résumé à la fin).
- Ne pas monter d'émulateur local : envoyer le commit, attendre la fin du run, lire le résumé
  (`gh run view <id> --log | grep -E "OK  |ECHEC|INFO "`) et, si besoin, l'artefact « emulateurs-resultats »
  (captures PNG, journaux, plantages).
- Publication (site, version.json) **seulement si le run du commit à publier est vert**. Un échec se corrige puis se reteste.
- Chaque nouvelle fonction visible ou correctif ajoute sa vérification dans `ci-emulateurs.sh`
  (une ligne `ok` / `ko` par comportement attendu), pour que tout soit testé automatiquement.
- Stress test complet (≈ 25-35 min de plus, `tools/analyse/stress.sh`) : envoyer sur une branche `stress/…`, mettre `[stress]`
  dans le message du commit, ou « Run workflow » avec stress = oui.
  **Une seule fois, avant une grosse publication, sur Android 11 (API 30) uniquement** — jamais à chaque correctif.
  Autres versions d'Android (« Run workflow », choix api_tv / api_phone) seulement si la Box change en profondeur
  (service de protection, appairage). Pendant les allers-retours de correction : banc normal seulement (≈ 7 min).
- Hors `main`, un nouvel envoi sur la même branche annule le passage en cours : inutile d'attendre la fin d'un run
  périmé avant de renvoyer un correctif.
- Émulateurs « fantômes » : images Android + émulateurs figés (instantané) dans le cache GitHub, réveillés en quelques
  secondes ; la compilation tourne pendant la récupération du cache. Le résumé indique « réveil depuis l'instantané »
  ou « démarrage à froid » (cache absent : préparé une fois, ≈ 3 min de plus). Ne pas modifier `emu-lib.sh` sans raison :
  son empreinte fait partie de la clé du cache (changement = un passage à froid pour recréer les fantômes).
- Règles du banc : `timeout` sur chaque commande adb, aucun secret, aucune donnée personnelle dans les résultats.
- Le résumé dit ce qui a été testé ; ce qui ne peut l'être qu'avec une vraie TV (Freebox, Oqee…) est signalé à part.

## Banc « Tous les Android » (un émulateur par version)

- Workflow : `.github/workflows/matrice.yml` (« Tous les Android (un émulateur par version) »), liste lue chez Google par
  `tools/analyse/matrice.py` à chaque passage : téléphone et tablette (Android 5.0 → la plus récente), pliable,
  ordinateur (Android pour ordinateur), Android TV (6.0 → la plus récente), Google TV — une cinquantaine d'émulateurs en parallèle.
- Chaque émulateur passe les vérifications du banc normal de son côté : `ci-emulateurs.sh` avec `CIBLE=telephone` ou `CIBLE=tv`
  (fonctions de `tools/analyse/matrice-lib.sh`, qui ne touche ni `emu-lib.sh` ni le cache des fantômes). En plus : écran en
  paysage, et tour de tous les écrans (captures) une fois par grand format (tablette, pliable, ordinateur). Pas de vidéo.
- **Quand** : une fois avant une grosse publication (≈ 25 min), ou quand un changement dépend de la version d'Android
  (minSdk, autorisations, accessibilité, notifications). Pas à chaque correctif.
- **Lancement** : branche `matrice/…`, `[matrice]` dans le message d'un commit envoyé sur `main`, ou « Run workflow »
  (formats et versions au choix, ex. `tv,googletv` et `23,30,36`).
- **Lecture** : job « Résumé de tous les Android » (un tableau par format, échecs en détail, ce qui n'est pas testable sur
  une version), artefact `matrice-resume` ; un artefact `matrice-<format>-<API>` par émulateur.
- Ce qui ne peut pas être testé sur une version (outil absent de l'émulateur, comme le clavier virtuel `hid`) est noté
  « non testable », pas en échec. Windows ne lance pas d'appli Android : il n'est testé que pour le site.
- Rien de propre à Apple (ni appli iPhone/iPad, ni Mac, ni test Safari) : décision du 28/11/2026, Apple trop cher.

## Site sur Windows, tablettes et téléphones

- Workflow : `.github/workflows/site.yml`, script `tools/analyse/site_navigateurs.py` (Playwright) : Edge et Chrome sur
  Windows (dont un format tablette), Chrome sur tablettes et téléphones Android, Firefox partout.
- Se lance seul à chaque changement du site. Exigé : page sans erreur, rien de coupé, images affichées, liens de téléchargement.
