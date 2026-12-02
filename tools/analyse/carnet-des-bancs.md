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

- 2026-12-01 · **Minuit : faux rouge du banc, pas un bug de l'appli.** Le banc avance l'horloge à la main ; l'appli de
  l'enfant l'ignore exprès (sinon un enfant avancerait l'heure pour récupérer son temps) alors que la TV, en « heure
  automatique », acceptait le saut. → Le banc active l'heure automatique partout avant de passer minuit (comme une vraie
  mise à l'heure par le réseau).
- 2026-12-01 · Visite guidée « absente » sur Android 5.0/5.1 : elle s'affiche bien (capture) ; Android 5 rend les textes
  tels qu'écrits (« 1 sur 6 »), les versions récentes en capitales, et `exec-out` y est peu fiable → banc corrigé
  (comparaison sans la casse, lecture de secours par `adb shell cat`).
- 2026-12-01 · Corrigés dans l'appli (Téléphone 2.8.1, TV 1.5.2, Enfant 1.1.2) : plantage Android 5.0 (icônes en notation
  compacte « -.5.5 » illisibles par Android 5) ; TV 7/8 Paramètres reverrouillés à la touche Accueil ; fiche de l'appli TV
  reconnue sous une autre fenêtre ; enfant : appli Téléphone cachée par le couvre-feu (Android 6), pavé « Paramètres
  protégés » resté sur l'appli suivante (Android 15/17), appli pas rouverte après une demande acceptée (Android 13/17).

- 2026-12-02 · Revue de la veille 46723890937 (lancée le 01/12 à 20 h 13, commit 7477ee1 ; celle de la nuit n'a rien
  fait : même commit). 42/57 émulateurs verts, banc complet 144/144, site vert, groupes 0/9 (en rodage).
- 2026-12-02 · **Appli enfant pas démarrée → faux verts puis « SSL EOF »** (tablette 15 rouge, téléphone 15, 16 et
  ordinateur 17.1 instables). La capture montre l'écran « Deux étapes, une seule fois » encore à l'étape 1 : la protection
  (service d'accessibilité) n'avait pas démarré, l'appli n'écoutait pas. L'attente du banc ouvrait le port local
  d'`adb forward`, toujours ouvert : elle ne prouvait rien, et « connexion sans certificat refusée » / « téléphone inconnu
  refusé » passaient à tort (toute erreur comptait comme un refus). Bug du banc. → Le banc regarde si l'appli écoute
  vraiment (port 7363 sur l'appareil) ; sinon il coupe et remet la protection comme le parent, une fois ; sinon rouge clair
  « protection en marche » et pas de tests enfant.
- 2026-12-02 · **Appels pendant le couvre-feu rendus humains** : l'enfant appuie au doigt sur « Appeler un parent »
  (lu à l'écran, jamais la touche Entrée qui tomberait sur « Demander… »). « Non testable » si aucune appli ne sait
  composer un numéro (le bouton est alors caché exprès). L'ancien test (`am start DIAL`, Téléphone ouvert d'ailleurs)
  reste, marqué « (par le protocole) ». Juge : sur l'ordinateur Android (fenêtres libres) la protection lit toujours
  l'accueil ; le banc lit aussi la fenêtre au premier plan.
- 2026-12-02 · **Visite guidée Android 5.0/5.1 : deuxième rouge après la correction du banc du 01/12 → on s'arrête.**
  La capture montre bien « 1 SUR 6 · Bienvenue · Deux applis en une » ; la correction (casse, `cat` de secours) n'était
  pas la bonne cause. Le dump uiautomator revient vide : « Suivant » et « Passer » ne sont même pas touchés (la capture
  01b montre encore l'écran 1). Piste : sur Android 5, `uiautomator dump` échoue (« could not get idle state ») tant
  qu'une animation tourne ; le banc jette son message d'erreur. À décider avec Paul : lire cet écran en capture + OCR
  sur Android 5 (comme l'humain), ou noter « non testable ». Android 16 téléphone : même rouge une fois (vert au premier
  passage) : instable.
- 2026-12-02 · **Minuit : deuxième rouge après la correction du 01/12 → on s'arrête.** Groupes famille et deux enfants,
  aux deux passages : la TV repart à zéro (60 min / 45 min), le téléphone de l'enfant garde la veille (≈ 99 min / 49 min,
  quota + bonus). « Heure automatique » puis heure posée à la main ne suffit pas : l'appli enfant voit toujours un
  changement d'heure à la main et l'ignore (anti-triche voulu). Passer minuit en changeant l'horloge n'est donc pas
  testable pour l'appli enfant. À décider avec Paul : vrai minuit attendu (passage lancé vers 23 h 55), ou une horloge
  de test dans le build de recette, ou « non testable » pour les appareils des enfants.
- 2026-12-02 · Appuis au hasard sur l'appli enfant, téléphone Android 10, rouge aux deux passages : le monkey s'arrête
  après ~100 événements sur une suite de « Injection Failed » puis le `timeout 240`. Pas de plantage ni d'ANR dans le
  journal. Bug du banc probable (monkey bloqué), à surveiller.

## Bugs de l'appli à voir avec Paul

- 2026-12-02 · **Trois corrections du 01/12 (Enfant 1.1.2, TV 1.5.2) n'ont pas suffi** — deuxième rouge, je n'y touche pas :
  - **Téléphone ouvert pendant le couvre-feu, Android 6** (téléphone et tablette) : toujours recouvert par « C'est l'heure
    de dormir » (capture e04, artefact matrice-telephone-23). La lecture des fenêtres sous l'écran de blocage
    (`appWindowBelow`) ne trouve pas l'appli Téléphone sur Android 6. Même rouge sur l'ordinateur 17.0/17.1.
  - **Demande acceptée, l'appli ne se rouvre pas** : tablette 13, ordinateur 13 et 17 (l'enfant reste sur l'accueil ;
    sur l'ordinateur 17, c'est l'appli du parent qui passe devant). Ouvrir l'appli pendant que l'écran de blocage est
    encore là n'a pas suffi.
  - **TV Android 8.0 et 8.1 : Paramètres rouverts sans code** après la touche Accueil. La touche Accueil écoutée par la
    protection (`onKeyEvent`) ne semble pas arriver sur ces versions (touche envoyée par adb : le clavier virtuel du banc
    y est inopérant). À vérifier sur la vraie Freebox avec la télécommande Free.
- 2026-12-02 · **Ancien contrat repris après un redémarrage** (probable) : « Redémarrage : … garde contrat et famille »
  rouge sur la tablette (groupe g6, 01/12) puis sur le téléphone de Léo dans les deux groupes de l'essai du 02/12
  (veille/revue-20261202, aux deux passages) : temps du jour de Léo 27 min avant, **60 min** après, avec une version de
  règles plus récente de 8 s. Le contrat réglé (27) est remplacé par l'ancien (60) au retour dans la famille. À voir dans
  `FamilySync` : qui envoie 60, avec quelle révision.
- 2026-12-02 · **Arrêt forcé de l'appli enfant** (groupes Léo, tablette, sans TV, deux parents) : comme la TV, la protection
  ne revient pas 150 s après un redémarrage (Android retire le service d'accessibilité après un arrêt forcé). Même
  question que pour la TV : message à revoir, ou parade.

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
- Accueil, protection pas encore activée : « CONTRAT PARENTAL ENFANT · POUR LE PARENT », « Deux étapes, une seule fois »,
  « ÉTAPE 1 SUR 2 » « Activer la protection » (bouton), encadré « Android affiche « Paramètre restreint » ? » avec
  « Ouvrir la fiche de l'appli », « ÉTAPE 2 SUR 2 » « Relier votre téléphone ».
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
  sans doute la même touche Entrée ; à relire après la correction. **01/12 : vert partout** (le doigt sur « Demander… »
  marche). « Code parent juste, Paramètres ouverts » : vert partout sauf l'ordinateur 17.1 (préversion, un seul passage).
- Appairage de l'appli enfant en « SSL EOF » (Android 15, 16, 17.1) : cause trouvée le 02/12 (protection pas démarrée),
  banc corrigé. Revient-il ? Alors deuxième rouge : s'arrêter et expliquer.
- Redémarrage (tablette le 01/12, téléphone de Léo à l'essai du 02/12) : le contrat de
  Léo passe de 27 à 60 après le redémarrage : plus instable, probable bug de l'appli (voir plus haut).
- Minuit, groupe TV + téléphone de Léo : rouge une fois sur deux (toujours rouge dans les groupes famille et deux enfants).
- Android TV 7.1 « fiche de l'appli, règles coupées : code demandé » et banc complet (pavé aux flèches, 2e téléphone) :
  rouge puis vert le 01/12.
