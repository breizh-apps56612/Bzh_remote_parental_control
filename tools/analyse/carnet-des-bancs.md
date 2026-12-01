# Carnet des bancs

Ce que les bancs ont appris, nuit après nuit. **À lire avant de toucher un banc** ; à compléter après chaque lecture
de résultats (revue du matin ou discussion). Une leçon = une date, ce qu'on a vu, ce qu'on en fait.

## La règle d'or : de la manipulation, comme un humain

- **Agir** : seulement comme une personne le ferait. Doigt sur l'écran du téléphone ou de la tablette (`input tap`,
  `input text`, `input swipe`), touches de la télécommande sur la TV (`input keyevent DPAD_*`, `ENTER`, `BACK`, `HOME`).
  Le parent règle tout dans la vraie appli du parent ; l'enfant ouvre ses applis depuis l'écran d'accueil, choisit
  « Qui regarde ? » à la télécommande, appuie sur « Demander du temps ».
- **Regarder** : ce qu'un humain voit. Écran du parent lu avec uiautomator (permis : aucun service de protection sur
  le téléphone du parent) ; écrans de la TV et des appareils des enfants en **captures + lecture (OCR)**, jamais
  uiautomator (il suspend leur service d'accessibilité).
- **Juger** : le protocole (`boxcli.py` : `status`, `get_rules`…) sert seulement de **juge**, pour vérifier après coup
  ce que l'humain a obtenu. Il ne doit jamais **faire** à la place de l'humain. Une vérification faite par le juge et
  une manipulation faite par le banc s'écrivent à part dans le résumé.
- Tant qu'une étape n'est pas encore manipulée, elle est marquée « (par le protocole) » dans son nom : on voit
  d'un coup d'œil ce qui reste à rendre humain.

## La boucle

1. La nuit, les bancs manipulent et gardent leurs traces : captures, écrans lus (`journaux/ecrans-*.jsonl`), journaux.
2. Le matin, la revue (tâche planifiée « Revue des bancs ») lit la missive et les traces, trie chaque rouge :
   **bug de l'appli** (à corriger dans l'appli, avec Paul), **bug du banc** (corrigé tout de suite), **instable**
   (noté ici, surveillé).
3. Elle écrit ce qu'elle a appris ci-dessous et met à jour « Écrans connus » quand un écran a changé.
4. La nuit suivante repart de là. Au deuxième rouge sur le même problème : on s'arrête et on explique à Paul.

## Leçons

- 2026-11-28 · uiautomator sur la TV ou l'appareil d'un enfant suspend leur service d'accessibilité : la fenêtre
  d'appairage se referme. → Ces écrans se lisent en capture + OCR, jamais uiautomator.
- 2026-11-29 · tesseract sur l'écran entier lisait les 5 comme des 9. → `lire_code.py` découpe la ligne des 6 chiffres.
- 2026-11-29 · Les émulateurs figés se réveillent à la date de leur instantané : TV et tablette pas au même jour.
  → Mise à l'heure de GitHub au démarrage.
- 2026-11-30 · Émulateurs plus anciens que 36.5 : chacun derrière son propre routeur, joignables seulement par
  10.0.2.2:<port> — or l'appli du parent parle toujours au port 7363 et ne laisse pas ajouter un appareil d'enfant à la
  main. → Groupes sur le **Wi-Fi partagé** des émulateurs 36.5+ (vérifié à chaque passage) : l'appli trouve les appareils
  toute seule, comme à la maison.
- 2026-11-30 · Paul : tout doit être reproduit comme une utilisation humaine — la règle d'or ci-dessus.
- 2026-11-30 · Premier essai des groupes (TV + téléphone de Léo ; TV + tablette + téléphone) : tout le crible vert
  (liaisons, contrats depuis chaque écran, quota global, quota épuisé + demande, récompense, coupure réseau, intrus),
  sauf après l'arrêt forcé de la TV : Android ne relance jamais une appli arrêtée de force, l'appli TV dit « la protection
  est arrêtée, redémarrez la TV ». Le banc attendait au lieu de faire comme l'humain. → Il lit l'écran (OCR) et redémarre
  la TV. Bug du banc, pas de l'appli.
- 2026-11-30 · Même nuit d'essai, banc complet (TV + appli enfant sur le même émulateur, redirections 10.0.2.2) : famille
  rouge (« aucun échange réussi », bonus et contrat pas repris par la TV) alors que les groupes, sur des émulateurs
  séparés, sont verts. À trier par la revue : bug du banc complet (redirections) ou de l'appli (commit 7df5801).

- 2026-11-30 · Deuxième essai : **Wi-Fi partagé absent**. Émulateur 37.3.10 (donc ≥ 36.5), mais sur les images
  Android 11 (API 30) tous les émulateurs ont la même adresse 10.0.2.16 (ancien réseau). La vraie appli du parent n'a donc
  pas pu chercher les appareils (étape « non testable »). → Essai sur des images plus récentes (API 35), branche
  veille/groupes-wifi ; les groupes restent sur API 30 + redirections tant que ce n'est pas prouvé.
- 2026-11-30 · Deuxième essai : **arrêt forcé de la TV, deuxième rouge** — on arrête de corriger le banc sur ce point.
  L'écran dit : « Elle a été coupée de force. Réactivez-la en dessous ; si elle ne repart pas, redémarrez la TV ». Le banc
  a redémarré la TV : la protection n'est **pas** revenue en 150 s (Android retire le service de l'accessibilité lors d'un
  arrêt forcé). → Étape mise en dernier, pour ne plus fausser le reste du crible (minuit, redémarrage du téléphone de Léo
  qui ne trouvait plus la TV). Voir « Bugs de l'appli à voir avec Paul ».
- 2026-11-30 · Revue du matin (veille 46362987684, tablette Android 14) : « code parent juste, Paramètres ouverts » rouge,
  et instable sur 4 autres émulateurs. Les captures montrent la vraie cause : à l'écran de blocage, la double touche
  Entrée de `bouton_par_defaut()` est tombée sur « Code parent : continuer » au lieu de « Demander 15 min de plus ». La
  demande est quand même partie (le banc était content), mais un pavé « Continuer (+30 min) » est resté ouvert ; le banc
  a pris ce pavé pour celui des Paramètres, puis le bon code a donné +30 min (retour au calendrier) au lieu d'ouvrir les
  Paramètres. Bug du banc. → Le banc regarde l'écran (OCR) et appuie **au doigt** sur « Demander… » et « J'arrive ! »
  (Entrée seulement en repli, écrit « INFO ») ; il lit le titre du pavé (« Paramètres protégés ») ; « l'appli se rouvre »
  exige aussi qu'aucun pavé ne la recouvre. Probablement la même cause : « demande de temps non envoyée » (ordinateur
  Android 14 et 17, téléphone 15 instable) — à confirmer la nuit prochaine.

- 2026-11-30 · **La veille de 3 h 17 n'a pas tourné** cette nuit (aucun passage planifié chez GitHub ; la veille-ci était
  partie avec 8 h de retard). → Deuxième horaire de secours à 5 h 47 (heure d'hiver), qui s'arrête tout seul si la veille
  a déjà tourné sur le même commit.
- 2026-11-30 · Essai Android 14 (veille/groupes-wifi) : tout le crible vert comme sur Android 11, sauf l'arrêt forcé de la
  TV (connu) ; « Wi-Fi partagé indisponible » car la TV n'a pas de wlan0 (elle est en filaire, eth0) : le banc concluait
  trop vite. → Adresse eth0 prise en compte, adresses écrites dans le résumé ; nouvel essai.

- 2026-11-30 · **Première veille complète avec les 9 groupes** (lancée par Paul de jour, run 46362987684) : 49 passages
  verts, 25 rouges. Groupes : tout le crible vert sauf trois choses. (1) Arrêt forcé : la protection ne revient pas, même
  après redémarrage, sur **tous** les appareils (TV, tablette, téléphone) → comportement d'Android, voir bugs de l'appli.
  (2) Minuit : voir bugs de l'appli. (3) « Redémarrage : garde contrat et famille » comparait aussi le numéro de version
  des règles, qui bouge à chaque échange → bug du banc, corrigé.

## Bugs de l'appli à voir avec Paul

- 2026-11-30 · **Minuit, appli enfant : le bonus d'hier reste.** Reproduit 4 fois sur 4 (Android 11 et 14) quand le
  dernier appareil du groupe est un appareil d'enfant (téléphone de Léo, tablette, téléphone de Zoé) : après minuit, il
  affiche le contrat + le bonus de la veille (99 min au lieu de 60 pour Léo, 49 au lieu de 45 pour Zoé), tandis que la TV
  repart bien au contrat du jour. Jamais vu quand le dernier appareil est la TV. Réserve : minuit est simulé en avançant
  l'horloge. Groupes concernés : TV + téléphone de Léo, tablette + téléphone (sans TV), TV + téléphones de Léo et Zoé,
  famille complète (Android 14).
- 2026-11-30 · **Arrêt forcé : la protection ne revient jamais seule, ni après redémarrage**, sur la TV, la tablette et le
  téléphone (Android retire le service d'accessibilité lors d'un arrêt forcé). L'écran de la TV conseille de redémarrer :
  ça ne marche pas. Il faut repasser par Paramètres › Accessibilité. À décider : message, parade, ou alerte au parent.
- 2026-11-30 · **Même veille, tous les Android** (pas les groupes) : appli du parent qui **plante sur Android 5.0**
  (téléphone et tablette : 600 appuis, visite guidée et accueil absents) ; **Android TV 8.0 et 8.1 : Paramètres rouverts
  sans redemander le code** ; appli enfant : **appels recouverts par le couvre-feu** (Android 6, 14, 17) ; demande de
  temps non envoyée (ordinateur Android 14 et 17) ; appairage de l'appli enfant impossible sur Android 17 (tablette).

- 2026-11-30 · **TV, après un arrêt forcé** (Paramètres › Applis › Contrat parental TV › Forcer l'arrêt) : l'écran
  conseille, si la réactivation ne marche pas, de redémarrer la TV ; sur Android TV 11 (émulateur), le redémarrage ne
  rend pas la protection (captures tv-apres-arret-force, artefact groupe-g5-tv-leo du 30/11). Le conseil « redémarrez »
  semble faux sur cette version : seul « Activer la protection » (Paramètres › Accessibilité) la remet. À décider : changer
  le message, ou trouver une parade. À vérifier sur la vraie Freebox.
- 2026-11-30 · **Appli enfant, pavé « Continuer (+30 min) » qui reste** (à confirmer, vu une fois) : ouvert depuis
  l'écran de blocage, il reste affiché après que le parent a accepté la demande (bandeau « Demande acceptée : +15 min »
  au-dessus du pavé), puis après la touche Accueil et par-dessus les Paramètres ; le bon code y donne +30 min de plus.
  L'enfant peut croire qu'il doit encore taper un code. Captures e05/e06/e07, artefact matrice-tablette-34 du 30/11.

## Écrans connus

Ce que les bancs ont vraiment vu (texte exact des boutons), mis à jour par la revue à partir de `journaux/ecrans-*.jsonl`.

### Appli du parent
- Première ouverture : visite guidée « 1 SUR 6 », bouton « Passer ».
- Accueil vide : « Ajouter ma TV » ; avec des écrans : ligne « Ajouter un écran ».
- « Ajouter un écran » : « Une TV ou une box », « Le téléphone ou la tablette d'un enfant », « Autres façons » ›
  « Ma TV n'est pas trouvée ».
- Appareil d'enfant : attente « Recherche des téléphones et tablettes d'enfant… », puis « Appareils d'enfant trouvés »
  (lignes « … Appli Contrat parental Enfant »), « Créer le code parent » (« Nouveau code », « Confirmer le code »,
  « Créer »), « Code affiché sur l'appareil de l'enfant » (champ « Code à 6 chiffres », « Relier »).

### Appli TV (Box) — lu sur les captures (OCR)
- Après un arrêt forcé : « La protection est arrêtée », « Elle a été coupée de force. Réactivez-la en dessous ; si elle ne
  repart pas, redémarrez la TV (débranchez-la 10 secondes). », bouton « Activer la protection », « Paramètres >
  Accessibilité > Contrat parental TV > Activer », « Mises à jour », « Version 1.5.0 », « Appairer le téléphone du parent ».
### Appli enfant — à remplir par les captures lues
- Écran de blocage (couvre-feu) : « C'est l'heure de dormir », « L'écran est disponible à partir de … », bouton
  « Demander 15 min de plus » ; après la demande : « Demande envoyée, en attente… », « Tes parents ont reçu ta demande sur
  leur téléphone. », « Code parent : continuer », « J'ai compris », « Appeler un parent », « Appeler, les SMS et le réveil
  restent toujours possibles. »
- Pavés du code parent : titre « Paramètres protégés » (🔒) ou « Continuer (+30 min) », « Validez sur le téléphone du
  parent (empreinte ou code), ou tapez le code ici. », chiffres, « OK », « Annuler ».
- Message du parent : emoji, titre (« À table ! »), texte, bouton « J'arrive ! » (texte blanc sur dégradé : l'OCR le lit
  seulement en ne gardant que le blanc pur).

## À rendre humain (par le protocole aujourd'hui)

- Relier la TV depuis l'appli du parent (« Une TV ou une box » › télécommande › appli TV).
- Créer les enfants et régler leurs contrats dans l'onglet Enfants de l'appli du parent.
- Récompense et réponse à une demande de temps depuis l'appli du parent (notification, bouton).
- Côté enfant : ouvrir une appli depuis l'écran d'accueil (aujourd'hui `monkey`), « Qui regarde ? » à la télécommande,
  « Qui utilise la tablette ? » au doigt (aujourd'hui `set_profile`).
- Deuxième parent : un deuxième émulateur avec la vraie appli (aujourd'hui un téléphone de test).

## Tests instables à surveiller

- « Enfant : code parent juste, Paramètres ouverts » (tablette 14 et 16, téléphone 7.0 et 12L, le 30/11) : cause trouvée
  (bouton de l'écran de blocage), corrigée le 30/11. Revient-il ? Alors deuxième rouge : s'arrêter et expliquer.
- « Enfant : demande de temps envoyée au parent » (téléphone 15 instable, ordinateur 14 et 17 rouges, le 30/11) :
  sans doute la même touche Entrée ; à relire après la correction.
