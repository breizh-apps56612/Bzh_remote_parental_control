# Règles du projet

## Publication : une seule porte, GitHub, deux canaux (essai le jour, stable après la nuit)
- `version.json` a deux entrées par appli : **stable** (`phone`, `box`, `enfant`), pour tous les appareils, et **essai**
  (`phone_essai`, `box_essai`, `enfant_essai`), pour les appareils réglés sur « Versions d'essai » (téléphone du parent ›
  Réglages ; transmis à la TV et aux appareils des enfants par la commande `update_channel`). `Updater` prend la plus récente
  des deux quand l'essai est choisi.
- **Le jour** (`.github/workflows/publication.yml`, « Publication ») : après les tests ciblés de `main` et le build vert du
  même commit, `tools/build_site.py publier` met **en essai** (avec le commit) chaque appli dont le `versionCode` augmente
  et qu'aucun rouge ne touche ;
  le stable ne bouge pas. Publication, puis contrôle en ligne (`version.json`, SHA-256, `/t`, `/b`, `/e`).
- **La nuit** (`.github/workflows/veille.yml`, job « Essai → stable ») : **appli par appli** (règle de Paul du 06/12/2026).
  `tools/analyse/missive.py` dit quelles applis aucun problème de la nuit ne touche (`promouvoir=`) : émulateurs TV → appli TV ;
  téléphones, tablettes, pliables, ordinateurs → appli du parent, ou appli enfant quand la vérification la nomme ; banc complet,
  tour des écrans, groupes bloquants → les trois ; le site → aucune. Les versions d'Android **pas encore sorties** (préversion)
  sont testées et écrites dans le ticket sans bloquer. `tools/build_site.py promouvoir` (variable `PROMOUVOIR`) fait passer en
  stable la version d'essai de chaque appli permise, testée cette nuit (commit contenu dans celui de la veille), même fichier,
  même empreinte. Une appli touchée reste en essai, le ticket dit pourquoi.
- **Claude ne publie jamais à la main** (ni connecteur Netlify, ni `npx`).
- **Avec chaque nouveau numéro de version** : écrire ses notes en français simple dans `publication/notes.json`
  (`"phone"` / `"box"` / `"enfant"` : `versionCode` = le nouveau numéro, `notes`). Sans elles, rien n'est publié.
- Les tests ciblés comparent chaque envoi au **dernier envoi vert** de la branche : un vert couvre tout ce qui a changé
  depuis, donc un rouge reste à corriger (il n'est jamais masqué par un envoi suivant).
- **Un rouge bloque seulement l'appli qu'il touche** (Paul, 12/12/2026) : « Publication » range chaque rouge des tests
  ciblés par appli (`tools/analyse/applis_touchees.py`, un nom inconnu bloque les trois) ; les applis non touchées partent
  en essai, les autres restent telles qu'en ligne (`BLOQUEES` pour `build_site.py`).
- Rien n'est publié si le build est rouge, si un envoi plus récent est arrivé sur `main` (lui publiera),
  ou si ni `site/` ni un numéro de version n'ont changé. Résultat : résumé du passage « Publication » (onglet Actions).
- **Le site n'attend pas les applis** (Paul, 12/12/2026) : tests ciblés rouges sur `main` mais jobs « Site sur … » verts
  dans le même passage → `build_site.py site` publie le site seul (applis et `version.json` repris à l'identique en ligne,
  sans attendre le build). Les tests du site vérifient
  `index.html` et `aide.html` (`PAGES` dans `site_navigateurs.py` : une nouvelle page s'y ajoute).
- Secret : `NETLIFY_AUTH_TOKEN`. « Run workflow » à la main : republie le dernier commit de `main`.
- **Signature vérifiée** : `build_site.py publier` refuse tout APK qui n'est pas signé avec la clé officielle (empreinte
  `CERTIFICAT` dans le script). Message « pas signé avec la clé officielle » = le secret `ANDROID_KEYSTORE_BASE64` manque
  ou est abîmé (Gradle a signé en silence avec une clé de debug jetable) : Paul le remet sur github.com › Settings › Secrets.
- Mots de passe et alias de la clé : secrets `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`
  (repli sur les anciennes valeurs tant qu'ils manquent). Jamais de mot de passe en clair dans le dépôt (il est public).
  Ne jamais recréer la clé : une autre clé empêcherait toute mise à jour des applis installées.
- Branches : « Nettoyage des branches » supprime chaque dimanche celles déjà fusionnées dans `main` (sauf `recette/…`
  et pull requests ouvertes). Une branche avec du travail non fusionné n'est jamais supprimée.

## Recette : la même appli que la prod, testée d'abord (Paul, 12/12/2026)
- **Une seule branche de recette : `recette/simple`**, repartie le 12/12/2026 d'une copie exacte de `main` (la prod).
  Recette et prod sont **le même code** ; seule l'option de construction `-Precette` change le paquet (`.recette`),
  le nom, l'icône (orange), le port (7373), les services Wi-Fi et le site de mise à jour (`BuildConfig.RECETTE`), et
  ajoute 1000 au `versionCode`. `build-android.yml` passe `-Precette` sur toute branche `recette/…`.
- **Tout changement va d'abord en recette** (`recette/simple`), où tous les tests tournent ; il arrive en prod
  (`main`) plus tard, quand il est vert.
- Publication de la recette : build vert sur la branche → « Publication » publie sur
  https://contrat-parental-recette.netlify.app (site 4ec04b33-0bf6-4488-bf56-f2000531b299), directement en stable,
  contrôle en ligne compris. **Jamais bloquée par un rouge des tests** (« si rouge, c'est sur la recette »). Mêmes
  notes que la prod (`publication/notes.json`, numéro de prod accepté). Claude ne publie jamais la recette à la main.
- Anciennes recettes archivées le 12/12/2026 (rien n'est perdu) : branches `archive/recette-simple-20261212`,
  `archive/recette-epure-en-cours-20261212` (dont tout `recette/epure`).

## Revenir en arrière après une mauvaise version
Android refuse d'installer un `versionCode` plus petit, et `build_site.py` aussi : **on ne revient jamais à un ancien numéro,
on publie la correction avec un numéro plus grand.**
1. `git revert <commit fautif>` (ou la correction) sur `main`.
2. Augmenter `versionCode` / `versionName` de l'appli concernée, écrire ses notes dans `publication/notes.json`
   (par exemple « Retour à la version précédente : … corrigé »).
3. Envoyer : aucun rouge ne touche l'appli + build vert → la correction part en **essai** le jour même, en **stable** après une veille verte.
- Mauvaise version **seulement en essai** : le stable n'a jamais bougé, les appareils normaux ne sont pas touchés ;
  la correction remplace l'essai dès sa publication.
- Mauvaise version **déjà en stable** : les appareils mis à jour la gardent jusqu'à la correction. Pas de raccourci :
  on ne republie pas une ancienne publication depuis Netlify (les appareils déjà à jour ne redescendraient pas, et la
  publication suivante repartirait de ce `version.json` ancien).

## Le process (Paul, 12/12/2026) — la seule règle, tout le reste la sert
1. **On développe ou on corrige** : une fonction ou un bug à la fois, chacun sur sa branche.
2. **Tout part en recette** : les tests tournent, chaque fonction séparément (tests en dérivation, pas en série).
3. **Rouge : Claude corrige tout seul**, sur la branche de cette fonction. Les autres fonctions continuent ; personne
   n'attend Paul. 2e rouge sur le même problème : autre piste ; 3e : noté dans le carnet, et on passe à autre chose.
4. **Vert : ça part en prod**, le même code que la recette.
5. **Une seule règle écrite : ce fichier.** Les autres textes renvoient ici ou disparaissent.

Pas encore en place (plan « Recette et prod : le nouveau chemin ») : le passage automatique de la recette à la prod
quand c'est vert ; le banc tourne encore en partie
en série (un appairage raté fait tomber les tests qui le suivent) ; les interrupteurs de fonctions n'existent pas encore.

## Tests : deux voies, tout le travail chez GitHub

Les anciens bancs (trop longs, lancés et attendus par chaque discussion) sont remplacés depuis le 28/11/2026 par deux voies.

### 1. Tests ciblés, à chaque envoi (`.github/workflows/tests.yml`, « Tests ciblés »)
- Se lancent seuls sur toute branche et pull request du dépôt. On ne teste **que ce que la modification touche** :
  la carte `tools/analyse/zones.py` relie chaque fichier à ses zones (code-parent, multi, accueil, protection, activite,
  menus, theme, appuis, enfant, famille, site). Le **socle** (installation, démarrage, sécurité et appairage, plantages) passe toujours
  pour la partie testée (téléphone et/ou TV). Un fichier de l'appli **hors carte** lance tous les tests de son appli.
  Documentation seule : rien ne tourne. La comparaison se fait avec le **dernier envoi vert** de la branche
  (pas l'envoi précédent) : après un rouge ou un passage annulé, l'envoi suivant reteste aussi ce qui avait changé.
- Émulateurs « fantômes » (figés en cache, réveillés en quelques secondes ; ne pas modifier `tools/analyse/emu-lib.sh`
  sans raison : son empreinte fait partie de la clé du cache). Pas de vidéo, pas de stress, 200 appuis au hasard.
- **Lots en parallèle** (sortie `lots` de `zones.py`) : la zone protection tourne sur son propre runner (avec le socle TV),
  la famille juste après dans ce même lot ; le reste (TV, téléphone, appli enfant) dans le lot « principal ». Artefacts : `tests-cibles` (principal),
  `tests-cibles-protection`.
- Durée mesurée : ≈ 5 min pour le socle seul, ≈ 9 min quand tout est testé (≈ 3 min 45 de mise en route par runner).
  Sur `main`, chaque envoi a son passage tout de suite (pas de file d'attente entre discussions).
- Les émulateurs sont remis à l'heure de GitHub au démarrage (ligne « Émulateur … à l'heure ») : réveillés à la date de leur
  instantané, la TV et la tablette n'étaient pas au même jour et la famille échouait selon l'ordre des tests.
- **Rouge sur `main`** : le job « Alerte » ouvre le ticket « Tests ciblés rouges sur main » (étiquette `rouge-main`,
  e-mail + appli GitHub), fermé tout seul au prochain vert. **En début de discussion, le lire s'il est ouvert et corriger d'abord**
  (`gh api "repos/breizh-apps56612/Bzh_remote_parental_control/issues?labels=rouge-main&state=open"`).
- **Règle de rapidité** : envoyer, continuer à travailler, lire le résultat **une seule fois**
  (`gh run view <id> --log | grep -E "OK  |ECHEC|INFO "`). Au deuxième rouge sur le même problème : changer de piste ;
  au troisième, le noter et passer à autre chose (voir « Le process »).
- On ne publie une appli (`version.json`) que si aucun test ciblé rouge ne la touche **et** que le build Android est vert ;
  le site seul part dès que ses propres tests sont verts.
- Chaque nouvelle fonction ou nouveau fichier : sa ligne dans la carte de `zones.py` et son test dans
  `tools/analyse/ci-emulateurs.sh` (une ligne `ok` / `ko` par comportement attendu, dans le bloc `if zone … ; then`).

### 2. Veille de nuit, le test lent et profond (`.github/workflows/veille.yml`, « Veille de nuit »)
- **Seulement la nuit, tout seul** (3 h 17 heure de Paris en hiver), et seulement si `main` a changé depuis la dernière veille.
  Aucune discussion ne la lance ni ne l'attend.
- Tous les Android (un émulateur par version et par format, liste lue chez Google : `tools/analyse/matrice.py`), banc complet
  + stress test sur Android 11 (`tools/analyse/stress.sh`), 600 appuis, vidéos, site dans les navigateurs, tour des écrans.
- Un passage rouge est relancé une fois ; rouge puis vert = « instable », pas compté en échec, mais l'appli qu'il touche
  reste en essai cette nuit, ticket ouvert pour le dire.
- **La missive** : un seul ticket « Veille de nuit » (étiquette `veille`, onglet Issues) écrit par `tools/analyse/missive.py`.
  Il s'ouvre (e-mail + appli GitHub) quand quelque chose casse et se ferme tout seul quand tout redevient vert.
  **En début de discussion, lire ce ticket s'il est ouvert** : `gh api "repos/breizh-apps56612/Bzh_remote_parental_control/issues?labels=veille&state=open"` (`gh issue list` est refusé).
- **Groupes synchronisés** (job « Groupe — … », `tools/analyse/groupes.py` + `tools/analyse/groupes-emu.sh`) : 9 groupes
  (parent + téléphone de Léo, + tablette partagée, + TV, TV + tablette, TV + téléphone, tablette + téléphone sans TV,
  famille complète TV + tablette + téléphone, deux parents, deux enfants avec chacun son téléphone), jusqu'à 4 émulateurs
  ensemble sur une machine, reliés par 10.0.2.2:74i1. Le crible : appairage, famille, liaison de chaque appareil avec
  chacun des autres, contrat changé depuis chaque appareil, téléphone d'un enfant qui ne porte que lui, temps cumulé et
  quota global, quota épuisé + demande de temps accordée, récompense, deux enfants séparés, coupure réseau puis retour,
  arrêt forcé, redémarrage, deux parents en même temps, intrus, minuit ; après chaque étape : tout répond, le temps ne
  recule jamais. **Vraie appli du parent** sur un émulateur de plus, pilotée par ses écrans (uiautomator permis : aucun
  service de protection sur le téléphone du parent) : elle trouve les appareils des enfants sur le **Wi-Fi partagé** des
  émulateurs (émulateur 36.5+, vérifié à chaque passage), s'y relie (code lu sur l'appareil) et distribue la famille elle-même.
  Un téléphone de test (`boxcli.py`) relié en premier sert d'observateur et valide l'appli du parent. Encore à faire : la TV
  et les contrats réglés depuis les écrans de l'appli. **En rodage depuis le 30/11/2026** :
  écrits dans la missive (« Groupes en rodage ») sans bloquer l'essai → stable ; `GROUPES_BLOQUANTS=1` dans le job
  « Missive » quand ils sont fiables. Nouveau groupe : une ligne dans `GROUPES` (groupes.py).
- « Run workflow » à la main possible ; essai réduit (2 émulateurs, 2 groupes, sans stress) : envoi sur une branche `veille/…`.

### La règle d'or des bancs (Paul, 30/11/2026)
- **Tout est reproduit comme une utilisation humaine : de la manipulation.** Agir seulement au doigt (téléphone,
  tablette) ou à la télécommande (TV), dans les vraies applis ; regarder ce qu'un humain voit ; le protocole (`boxcli.py`)
  ne sert que de **juge** après coup, jamais à faire à la place de l'humain. Une étape pas encore manipulée porte
  « (par le protocole) » dans son nom.
- **Carnet des bancs** : `tools/analyse/carnet-des-bancs.md` — leçons datées, écrans connus, bugs à corriger. À lire
  avant de toucher un banc, à compléter après chaque lecture de résultats.

### Les corrections (étape 3 du process)
- **Revue des bancs** (tâche planifiée, chaque matin) : trie les rouges de la nuit (appli / banc / instable), corrige le
  banc, inscrit chaque bug de l'appli dans la « File des corrections » du carnet.
- **Correction des rouges** (tâche planifiée) : prend **tous** les bugs de la file, chacun sur sa branche
  `correction/<sujet>`, en parallèle. D'abord un test qui montre le bug, puis la correction, nouveau `versionCode` et
  notes dans `publication/notes.json`. Fusion dans `main` quand les tests ciblés et le build de sa branche sont verts.
- **Corriger un bug** : Claude choisit lui-même (texte d'un message, comportement), du côté le plus protecteur pour
  l'enfant. **Une nouvelle fonction** : fiche et maquettes d'abord, rien sans l'accord de Paul.
- Ce qui ne se voit que sur la vraie Freebox ou un vrai appareil : « non testable sur émulateur », jamais « en attente ».
- **Jamais** : affaiblir, sauter ou mettre en quarantaine un test pour avoir du vert ; publier à la main ; toucher à la clé
  de signature ou à ses secrets ; mélanger deux bugs dans une correction.

### Toujours
- **Écran en direct** (appli Banc, dépôt `breizh-apps56612/banc-de-test`) : chaque job à émulateurs (tests ciblés « Émulateurs »,
  veille « matrice », « Banc complet », « Tour des écrans ») lance d'abord en arrière-plan `tools/analyse/ecran-direct.sh` :
  `ecran_direct.py` (images `screencap`, seulement quand quelqu'un regarde, `timeout` sur chaque adb) derrière un tunnel
  Cloudflare temporaire sans compte ni secret (`cloudflared` figé par version + SHA-256). L'adresse est annoncée par un statut
  de commit « Écran en direct · <job> » : c'est la seule raison de `statuses: write` sur ces jobs. Étape `continue-on-error` :
  un tunnel en panne ne fait jamais échouer un test.
- Ne jamais monter d'émulateur local. Règles du banc : `timeout` sur chaque commande adb, aucun secret, aucune donnée personnelle.
- Ce qui ne peut être vérifié qu'avec une vraie TV (Freebox, Oqee, télécommande Free) est signalé à part, à chaque fois.
- Ce qui n'est pas testable sur une version d'Android (outil absent de l'émulateur) est noté « non testable », pas en échec.
- Workflow **Build Android APK** (`build-android.yml`) : APK officiels signés (téléphone, Box, enfant) + tests JUnit du code commun (`shared`).
- **Appli enfant** (module `enfant`, « Contrat parental Enfant », téléphones et tablettes Android 6+) : même protocole que la Box.
  Testée sur l'émulateur téléphone après l'appli du parent (`tools/analyse/test_enfant.py`, zone `enfant`) ; ses écrans se lisent
  par le protocole (`status` → `overlays`), jamais avec uiautomator (il suspend son service d'accessibilité).
- **Appli d'essai « Coloriage »** (module `essai`, `fr.paul.banc.essai`, jamais publiée, clé de debug) : la même sur tous les
  Android (5.0+), sans dépendance. Installée par le banc avant l'appli enfant ; l'enfant l'ouvre **au doigt** depuis l'accueil
  (capture + OCR de l'icône, liste des applis si besoin) et la protection doit la recouvrir. Avant (04/12/2026), le banc prenait
  une appli de Google (Agenda…), qui plantait sur certaines images. Repli « (par le protocole) » si l'icône n'est pas trouvée.
- **Famille** (`shared/FamilySync.kt`) : la TV et les appareils des enfants partagent entre eux, sur le Wi-Fi, le temps du jour
  et le contrat de chaque enfant (liste donnée par le téléphone du parent, « set_family » ; échanges « family_sync »).
  Testée par la zone `famille` (`tools/analyse/test_famille.py`, TV + appli enfant via les redirections 7364 / 7366).
- **Vitrine du site** (la famille) : envoi sur une branche `vitrine/…` → `test_famille.py vitrine` prend les vraies captures
  `captures/vitrine-tv.png` (« Qui regarde ? ») et `captures/vitrine-tablette.png` (« Mon contrat », format tablette) de l'artefact
  « tests-cibles », avec le même temps restant des deux côtés. Pour le site : `famille-tv.webp` 1280×720, `famille-tablette.webp` 600 px de large.
- Rien de propre à Apple (ni appli iPhone/iPad, ni Mac, ni test Safari) : décision du 28/11/2026, Apple trop cher.
