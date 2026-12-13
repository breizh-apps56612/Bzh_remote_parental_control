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

Le process est dans CLAUDE.md (« Le process », 12/12/2026) : la nuit, les bancs testent ; le matin, la revue trie les
rouges et inscrit les bugs de l'appli dans la file des corrections ci-dessous ; la correction les prend tous, chacun sur
sa branche.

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

- 2026-12-03 · Revue de la veille 47003241056 (partie à 1 h 26, commit 834450c ; le passage de secours n'a rien fait :
  même commit). 50/74 jobs verts, banc complet vert (famille 14/14, « Appeler un parent » au doigt), site vert, groupes
  0/9 (en rodage). Les corrections du 02/12 tiennent : tablette 13 et 15, téléphone 16 verts, plus de « SSL EOF ».
- 2026-12-03 · **« Appeler un parent » : faux rouge du banc sur l'ordinateur Android** (12L, 13, 14, 17, 17.1). La capture
  e04a montre l'écran de blocage sans le bouton : l'appli le cache exprès quand l'appareil n'a pas de téléphonie
  (`SystemApps.canCall` : FEATURE_TELEPHONY **et** une appli qui compose). Le banc ne regardait que la 2e condition.
  → Il lit aussi `pm list features` : « non testable : appareil sans téléphonie ».
- 2026-12-03 · Groupes : après l'arrêt forcé (protection pas revenue, rouge connu), « Toujours : … répond » ajoutait
  2 rouges par passage pour la même cause. → L'appareil arrêté n'est plus interrogé ensuite (ligne INFO à la place).
- 2026-12-03 · **Appuis au hasard sur l'appli enfant, téléphone Android 10 : rouge deuxième nuit** (aux deux passages).
  Ce n'est pas le monkey qui se bloque : le journal Android dit dès le lancement « Window handle … HomeActivity has no
  registered input channel » puis, toutes les 5 s pendant 2 min, « no window has focus but there is a focused
  application » : la fenêtre de l'accueil de l'appli enfant a perdu son entrée, plus aucun appui n'arrive (le même
  message touche l'appli du parent au premier passage). Seulement Android 10. Pas de correction du banc tentée : à voir
  avec Paul (voir « Bugs de l'appli »).
- 2026-12-03 · Téléphone Android 5.1 : ANR de l'appli du parent pendant les 600 appuis (« focused window has not finished
  processing », surfaceflinger à 48 %), au premier passage seulement : instable (émulateur lent).
- 2026-12-03 · **Tests ciblés rouges sur `main`** (ticket « rouge-main », run 46859512356, commit 834450c de la revue
  d'hier) : seule la famille, dans le lot « protection » : le contrat changé sur la tablette (50 min) n'est pas repris par
  la TV (45), et la tablette reprend deux fois le contrat de la TV à 10:27:45 et 10:27:49. Le même test est vert cette nuit
  au banc complet, et la revue d'hier ne touchait pas la famille : instable probable, sans doute la même cause que
  « ancien contrat repris après un redémarrage » (voir plus bas). Retesté par la fusion de cette revue.
- 2026-12-03 · Essai de la revue (veille/revue-20261203, run 47074912357) : matrice, banc complet, tour et site verts ;
  groupes : seulement les rouges connus (arrêt forcé, minuit, redémarrage 27 → 60), « Toujours » après l'arrêt forcé en INFO.

- 2026-12-04 · Revue de la veille 47257028298 (partie à 3 h 09, commit db8b789 ; le passage de secours n'a rien fait :
  même commit). 43/57 émulateurs verts, banc complet 146/146, site vert, groupes 0/9 (en rodage, seulement les rouges
  connus : arrêt forcé, minuit, redémarrage de la tablette 27 → 60). Android TV 6.0 instable (appairage SPAKE2 rouge puis vert).
- 2026-12-04 · **Tablette Android 13 : l'appli de test plante, pas l'appli enfant.** Capture e03 : l'accueil de l'appli
  enfant (« Mon contrat ») au lieu de l'écran de blocage ; le journal Android dit que l'Agenda (`com.android.calendar`)
  plante à chaque ouverture (« ClassCastException : kotlin.Unit », AllInOneActivity, 14 fois). Au 1er passage, le blocage
  avait le temps de s'afficher, mais « demande acceptée, l'appli se rouvre » retombait sur l'accueil : l'appli à rouvrir
  n'existe plus. Bug du banc. → Avant le couvre-feu, le banc essaie l'appli comme un enfant (ouverte, encore à l'écran
  3 s plus tard, juge `dumpsys window`) ; sinon il prend la suivante (ligne INFO « écartée »). À revoir ensuite : le
  « demande acceptée, l'appli ne se rouvre pas » des « Bugs de l'appli » sur la tablette 13 venait peut-être de là.
- 2026-12-04 · **Essai de cette correction rouge** (run 47305100418) : `dumpsys window windows` ne montre pas la fenêtre au
  premier plan sur Android 11 (les 5 applis écartées à tort), et après ces 5 ouvertures d'affilée l'appli enfant ne
  répondait plus (« SSL EOF », banc complet rouge aux deux passages). Pas fusionné. → Juge plus simple : l'appli ouverte
  n'a pas de nouveau « Process: <appli> » dans le journal des plantages ; une seule appli essayée à la fois. Nouvel essai.
- 2026-12-04 · Deuxième essai (run 47316361995) : banc complet, téléphone et TV Android 11, tour et site verts (appli de
  test : Agenda, gardée du premier coup) ; groupes : seulement les rouges connus (arrêt forcé, minuit, redémarrage 27 → 60).
  Fusionné. La tablette 13 dira la nuit prochaine si l'Agenda est bien écarté.
- 2026-12-04 · **Tests ciblés rouges sur `main`, deuxième fois de suite** (run 47081172401, commit db8b789, comme
  46859512356 la veille) : toujours la famille dans le lot « protection » (contrat de la tablette pas repris par la TV,
  bonus et temps comptés trop tard). Le journal montre un aller-retour : la TV reprend le contrat de la tablette à 10:06:26,
  puis la tablette reprend **celui de la TV** à 10:07:31 et 10:07:34, chaque fois avec une version neuve. C'est le même
  dessin que « Ancien contrat repris » (bug de l'appli, voir plus bas). Deuxième rouge → je n'y touche pas : à voir avec
  Paul. **Rien n'est publié depuis le 02/12 tant que ce ticket est ouvert.**
- 2026-12-04 · **Ordinateur Android 17.0 / 17.1 : « demande de temps envoyée » rouge deuxième nuit** (17.1 aux deux passages,
  17.0 au premier). Plus la touche Entrée : l'OCR lit bien « Demander 15 min de plus » (relu ce matin : 1921, 540 sur
  3840×2160) et le banc y appuie ; la capture e05 suivante montre le bureau, écran de blocage parti, **aucune demande en
  attente**. Le journal Android : l'appli enfant tourne sous l'utilisateur 10 sur ces images. Deuxième rouge après la
  correction du 30/11 → arrêt. Préversions d'Android : à décider avec Paul (bug de l'appli sur les fenêtres libres, ou
  préversion notée « non testable »).
- 2026-12-04 · **« Coloriage », l'appli d'essai du banc** (module `essai`, demandé par Paul) : fini les applis de Google
  qui changent ou plantent d'une image à l'autre. L'enfant l'ouvre **au doigt** : touche Accueil, icône cherchée sur la
  capture (OCR), sinon liste des applis (glisser vers le haut, ou bouton du milieu des anciens lanceurs) ; le chemin qui a
  marché est rejoué ensuite. Juge : la protection (`status` → `pkg`) ou l'activité reprise (dumpsys). Repli `monkey` écrit
  « (par le protocole) ». Leçon de l'essai sur images : l'OCR lit une rangée d'étiquettes comme une seule ligne
  (« Coloriage Contacts Contrat… ») → on vise le **mot**, pas le centre de la ligne (`_mot_lu`).
- 2026-12-04 · **Coloriage, essais du soir** (branche veille/appli-essai) : trois erreurs du banc vues sur les captures et
  corrigées — nom coupé par le lanceur (« Coloria… » : on reconnaît le début du mot) ; glisser vers le haut trop tôt après
  Accueil (on attend et on le refait une fois) ; pendant le couvre-feu, l'écran de blocage recouvre aussitôt Coloriage (le juge
  le compte comme une ouverture réussie). Android 11 : ouverte **au doigt 3 fois sur 4** (liste des applis, appui en 742,491) ;
  la 4e, « Qui utilise le téléphone ? » est devant l'accueil (voulu). Tests ciblés verts ; veille réduite : seuls rouges, les
  groupes connus et la famille du banc complet (même aller-retour de contrat que sur `main` depuis le 02/12, test qui n'utilise
  pas Coloriage). Fusionné. La nuit dira pour les autres lanceurs (Android 6 à 17, tablettes, ordinateur).
- 2026-12-05 · La veille de 3 h 17 et celle de 5 h 47 ne sont parties qu'à 10 h 40 et 13 h 50 UTC (retard de GitHub ;
  la 2e n'a rien fait, même commit). Rien à changer chez nous.
- 2026-12-06 · **Coloriage, première nuit sur tous les Android** (veille 47510561106) : ouverte au doigt **3 fois sur 4**
  (le maximum : la 4e, « Qui utilise… ? » est devant l'accueil) sur 24 émulateurs, téléphones et tablettes d'Android 7.1 à 16,
  toujours par la liste des applis. Ratés : Android 6.0 et 7.0 (téléphone et tablette, 0 sur 4) — l'astuce de bienvenue du
  lanceur (« Welcome · Wallpapers, widgets, & settings · GOT IT ») couvre l'accueil → le banc appuie sur « GOT IT », comme
  l'enfant ; Android 17 (téléphone 0/4, tablette 2/4, pliable 0/4) — le glisser partait à 85 % de la hauteur, entre les
  icônes du bas et la barre de navigation → 2e essai depuis le milieu de l'accueil. Ordinateur Android : 0 à 2 sur 4
  (barre des tâches, attendu). Android 5 : appli enfant non testable (elle demande Android 6).
- 2026-12-07 · **Coloriage, deuxième nuit** (veille 47637935945, lancée le 06/12 à 10 h 20 UTC, retard de GitHub) :
  au doigt 3 fois sur 4 sur tous les téléphones et tablettes d'Android 7.0 à 16 (7.0 réglé par « GOT IT »). Restent :
  tablette 6.0 (0/4) — « GOT IT » bien lu (1498,814 sur 2560×1600) mais écarté par mon filtre « moitié haute » : l'astuce
  est au milieu sur tablette → on reconnaît l'astuce à son titre « Welcome » ; téléphone 6.0 (2/4, astuce fermée, liste
  ouverte par le bouton du milieu) ; Android 17 téléphone, tablette, pliable (0/4) — ni le glisser du bas ni celui du milieu
  n'ouvrent la liste → 3e essai, un geste vif (120 ms). Ordinateur : 0 à 2 sur 4 (attendu).
- 2026-12-07 · Revue de la veille 47810792395 (partie à 11 h 30 UTC, 9 h de retard de GitHub ; commit 4529b26, Box 1.5.5).
  44/57 émulateurs verts, banc complet 149/149, site vert, tour vert, groupes 0/9 (en rodage, seulement les rouges connus :
  arrêt forcé, minuit, redémarrage 27 → 60). La revue de 9 h UTC passe désormais **avant** la veille : elle s'est
  reprogrammée à 13 h UTC. → À Paul : décaler la tâche « Revue des bancs » vers midi tant que GitHub a ce retard.
- 2026-12-07 · **Android TV 16 : faux « SSL EOF », bug du banc** (aux deux passages ; vert les nuits d'avant, Google TV 16
  vert cette nuit). Capture 02-tv-code-appairage : écran « Activez la protection · Une seule étape obligatoire » — le service
  d'accessibilité de la TV n'avait pas démarré, l'appli n'écoutait pas. Comme l'appli enfant le 02/12, l'attente du banc
  ouvrait le port local d'`adb forward` (toujours ouvert) ; « Connexion sans certificat refusée » passait à tort (toute
  erreur compte comme un refus), puis « Téléphone inconnu refusé », l'appairage et les 12 connexions muettes en rouge.
  → Le banc regarde si l'appli écoute vraiment sur la TV (port 7363) ; sinon protection coupée puis remise, une fois
  (ligne INFO + capture 01b-tv-protection-arretee) ; sinon un seul rouge clair « TV : protection en marche » et les tests
  du serveur ne tournent pas. Si la remise ne suffit pas la nuit prochaine : à voir avec Paul (Box 1.5.5 sur Android TV 16 ?).
- 2026-12-07 · Téléphone Android 11, instable : ANR de l'appli du parent pendant les 600 appuis (« Input dispatching timed
  out »), puis l'émulateur passe « device offline » (installation de l'appli enfant ratée). Vert à la relance : émulateur
  à bout, pas l'appli enfant. Android TV 6.0 : « Journal TV : refus noté sans les chiffres » rouge puis vert (première fois).
- 2026-12-07 · Rouges connus, inchangés (on n'y touche pas, voir « Bugs de l'appli ») : visite guidée et accueil vide sur
  Android 5.0/5.1 (et ordinateur 17.0) ; « Téléphone ouvert d'ailleurs » sur Android 6 (téléphone et tablette), ordinateur
  13 et 17.1, instable sur ordinateur 12L et tablette 15 ; appuis au hasard sur l'appli enfant, Android 10 (5e nuit) ;
  Paramètres TV rouverts sans code sur Android TV 8.0/8.1 ; pavés du code parent sur l'ordinateur 17.1 (préversion).
  Coloriage : suivi par la discussion de la branche veille/coloriage-lanceurs-2 (pas relu ici).
- 2026-12-07 · Essai de la revue (veille/revue-20261207, run 47826338542) : « TV : protection en marche » vert du premier coup
  (TV 11 et banc complet, aux deux passages), serveur TV et appairage verts ; matrice, tour et site verts. Seuls rouges : les
  groupes connus et la famille du banc complet (même aller-retour de contrat que depuis le 02/12, bug de l'appli, sans lien
  avec la correction). Essai lu, fusionné. La nuit prochaine dira pour Android TV 16.
- 2026-12-08 · **Coloriage, troisième nuit** (veille 47810792395, commit 4529b26) : au doigt **3 fois sur 4 sur 25 téléphones
  et tablettes** (Android 7.0 à 16). Android 6.0 : astuce « GOT IT » fermée sur le téléphone **et** la tablette, 2 sur 4
  (avant : 0 sur la tablette) — l'ouverture pendant le couvre-feu repasse par le protocole. Tablette 16 : 2 sur 4 (3 sur 4
  les nuits d'avant : instable). **Android 17 (téléphone 0/4, tablette 1/4, pliable 0/4) : deuxième rouge après correction
  → arrêt.** Captures eo02 à eo05 : aucun des trois glissers (lent du bas, lent du milieu, vif) n'ouvre la liste des applis,
  et l'accueil n'a pas de bouton « toutes les applis ». À décider avec Paul : Android 17 est une préversion ; soit « non
  testable au doigt » tant qu'il n'est pas sorti, soit placer Coloriage sur l'accueil comme le ferait un parent
  (appui long sur l'icône dans la liste… qu'on n'ouvre justement pas), soit lire le comportement du lanceur 17 quand il sortira.
- 2026-12-08 · **Revue du matin : pas de veille cette nuit** (à 9 h 13 UTC, dernière veille sur `main` : hier 16 h 25 UTC,
  les déclenchements de GitHub arrivent avec des heures de retard). Mais **tests ciblés rouges sur `main`** (passage
  48015846923, commit 7f79bb3, qui couvre le mode simple de f690787) : « Voir plus ouvre les tiroirs » et « retour au mode
  avancé ». **Bug du banc** : capture 02f, les tiroirs sont bien ouverts (Mes écrans, En direct et alertes), mais « L'appli »,
  le dernier tiroir, est sous le bord de l'écran ; le banc exigeait de le voir sans faire défiler, puis touchait un « L'appli »
  absent de l'écran lu. Correction : `chercher` fait défiler comme un humain (jusqu'à 3 fois) avant de conclure, pour
  « L'appli » puis « Passer en mode avancé ». Leçon : dans le mode simple, tout ce qui est sous « Voir plus » se cherche en
  faisant défiler.
- 2026-12-09 · **Pas de veille cette nuit non plus, et c'est un bug du banc.** Les deux passages de main (08/12 13 h 11 et
  15 h 59 UTC, commit 8c72814) se sont arrêtés à « Faut-il veiller ? » : « main n'a pas changé depuis la dernière veille ».
  Or 8c72814 n'avait jamais eu de vraie veille : c'est l'**essai réduit** de la revue (veille/revue-20261208, run
  48027493285) qui avait écrit son repère `veille-sha: 8c72814…` dans le ticket ; la branche, fusionnée telle quelle, a donné
  le même commit à main. Même chose le 07/12 (essai 47835759813 sur 55ff8de, veille de main sautée). Dernière vraie veille
  sur main : 47810792395 (07/12, commit 4529b26). → `missive.py` écrit `veille-essai-sha` pour un essai, et le job
  « Missive » garde dans le ticket le repère de la dernière vraie veille de main. Leçon : un essai ne doit jamais compter
  comme la veille de main.
- 2026-12-09 · Essai de la revue (veille/revue-20261209, run 48268778971) : matrice, banc complet, tour et site verts ; seuls
  rouges, les groupes connus (redémarrage 27 → 60, minuit, arrêt forcé). Le ticket garde `veille-sha: 8c72814…` et ajoute
  `veille-essai-sha` : la correction marche. Essai lu, fusionné : la veille de cette nuit tournera sur le nouveau commit.
- 2026-12-09 (soir) · Les quatre rouges bloquants traités à la demande de Paul (Box 1.5.6, Enfant 1.1.4) :
  - Appli Téléphone recouverte, Android 6 : `appWindowBelow` prenait la première fenêtre de la liste (l'accueil,
    « appli com.android.launcher3 ») ; elle prend la plus haute, une appli d'appel / SMS / réveil d'abord, et en secours
    les statistiques d'Android. Bug de l'appli.
  - Paramètres TV rouverts sans code, Android TV 8.0/8.1 : surveillés chaque seconde tant qu'ils sont déverrouillés ;
    plus aucune de leurs fenêtres à l'écran deux fois de suite → reverrouillés. Bug de l'appli.
  - Visite guidée et accueil vide, Android 5.0/5.1 : bug du banc (dump uiautomator vide). `ecran()` lit alors une
    capture par OCR (`ecran_ocr.py`, écrite comme un écran uiautomator) : réponse « capture + OCR » à la question du 02/12.
  - 150 appuis sur l'appli enfant, Android 10 : émulateur (fenêtre sans entrée, aussi sur l'appli du parent, SurfaceFlinger
    « No local sync point found »). Appuis refaits une fois après retour à l'accueil, autre graine. Si le 2e essai bloque
    aussi : rouge, à voir sur un vrai Android 10.

- 2026-12-11 · Revue de la veille 48597834311 (partie le 10/12 à 16 h 50 UTC, commit cd6f694, Box 1.5.6 / Enfant 1.1.4 ; le
  passage de secours n'a rien fait : même commit). 46/57 émulateurs verts, banc complet 41/56, site et tour verts, groupes
  0/9 (en rodage, seulement les rouges connus : arrêt forcé, minuit, redémarrage 27 → 60). La veille du 09/12 (48328572218)
  n'avait pas eu de revue. **Les corrections du 09/12 tiennent sur Android 6** (appels jamais recouverts : téléphone et
  tablette 6.0 verts).
- 2026-12-11 · **Banc complet et ordinateur 13 : faux « code illisible », bug du banc.** Les captures 02-tv-code-appairage
  (« 782 268 ») et e02-enfant-code-appairage (« 613 575 ») sont nettes et `lire_code.py` les lit du premier coup ici. Le
  journal du job dit « E: Unable to locate package tesseract-ocr » : le miroir apt du runner n'a rien rendu, l'OCR n'était
  pas installé (2 runners sur 75), et le banc disait « code illisible » → TV et appli enfant pas appairées, scénarios,
  famille et stress test tombés avec. → `installer-ocr.sh` (trois essais espacés, repère `ocr-absent`, avertissement dans
  le job) ; `lire_code.lire` lève « OCR absent du runner » au lieu de rendre une chaîne vide ; le résumé dit alors « OCR
  absent du runner (bug du banc, pas de l'appli) ». Les tests ciblés (`tests.yml`) ont la même installation fragile : hors
  du champ de la revue, à reprendre par une discussion.
- 2026-12-11 · **Visite guidée et accueil vide, Android 5.0/5.1 : deuxième rouge après la correction du 09/12 → arrêt.**
  La capture 01 montre bien « 1 SUR 6 · Bienvenue · Deux applis en une » et `ecran_ocr.py` la lit correctement ici. Mais
  dans le job, ni ligne « Écran du téléphone lu par OCR » ni fichier `ecran-ocr.png` : le repli OCR n'a **pas été pris**,
  donc le dump uiautomator n'était pas vide (il contenait des nœuds, mais pas ceux de la visite). L'hypothèse du 02/12
  (« dump vide ») était fausse. Pas de nouvelle correction ; seulement une trace : en cas de rouge, le banc garde ce qu'il
  a lu dans `journaux/ecran-visite-lu.txt`. À regarder avec Paul quand la trace sera là.
- 2026-12-11 · **150 appuis sur l'appli enfant, Android 10 : rouge malgré les appuis refaits (correction du 09/12) → arrêt.**
  Aux deux passages. Comme prévu le 09/12 : à voir sur un vrai Android 10 (voir « Bugs de l'appli »).
- 2026-12-11 · **Paramètres TV rouverts sans code, Android TV 8.0/8.1 : toujours rouge avec Box 1.5.6** (correction de
  l'appli du 09/12), aux deux passages. Bug de l'appli, deuxième rouge après correction : à Paul.
- 2026-12-11 · **Ordinateur Android 14 : écran de blocage parti pendant le couvre-feu**, nouveau (vert le 07/12). Voir
  « Bugs de l'appli ». Le banc ne referme pas l'appli Téléphone après « Téléphone ouvert d'ailleurs » ; un enfant non plus :
  le banc ne change rien, c'est justement ce qui montre le bug.
- 2026-12-11 · **Tests ciblés rouges sur `main` depuis le 09/12 au soir** (ticket « rouge-main », run 48410269632) : toujours
  la famille, même aller-retour de contrat TV ↔ tablette que depuis le 02/12 (bug de l'appli déjà à Paul). Rien de neuf.
- 2026-12-11 · Essai de la revue (veille/revue-20261211, run 48752965818) : OCR installé, appairage TV et appli enfant verts
  du premier coup au banc complet ; matrice (téléphone et TV 11), tour et site verts. Seuls rouges : la famille (même
  aller-retour de contrat, et le scénario « contrat de Léo sur l'enfant pas repris par la TV », même cause) et les groupes
  connus (minuit, arrêt forcé, redémarrage 27 → 60). Essai lu, fusionné.
- 2026-12-13 · **Box 1.6.0 sans accessibilité** (branche `fonction/tv-sans-accessibilite`, commit 24af6c4 ; Play Protect
  bloquait l'installation hors Play Store à cause du service d'accessibilité). Tests ciblés verts sur la branche (run
  49056161412 : protection, accueil, famille, code parent, contournements revus). Sur `recette/simple`, même commit (run
  49057495399) : seule la famille rouge, **même panne que la correction n° 1** (la tablette → TV : « Read timed out »
  de 02:49:55 à 02:51:27, la TV ne reprend contrat et bonus qu'à son propre échange). Pas lié à la Box 1.6.0 (code de la
  famille inchangé, vert sur la branche) : pas mélangé à cette correction. Recette publiée (Box 1196, téléphone 1219).
  Nouveaux tests : manifeste sans permission bloquée par Play Protect, service de premier plan, accès « par-dessus » retiré
  puis redonné (parent prévenu), arrêt forcé puis appli rouverte. Le Freebox Player POP reste à vérifier par Paul.

- 2026-12-13 · **Installation simplifiée (Box 1.6.1, test_installation.py, zone accueil).** Trois leçons : (1) le banc
  installe avec `-g`, qui accorde déjà « par-dessus » : pour repartir de zéro, `appops set … ignore` (pas `default`) ;
  (2) sur Android TV 11, `dumpsys window windows` ne donne pas le premier plan : lire `dumpsys activity activities`
  (ResumedActivity) ; (3) **les Paramètres d'Android TV ouvrent la liste de toutes les applis même avec « package: »**,
  focus sur la première ligne : un « OK, OK » changeait l'accès d'une autre appli. L'écran de l'appli le dit (descendre
  jusqu'à « Contrat parental TV ») et le banc lit le rang de la ligne (uiautomator), appuie autant de fois sur la flèche,
  puis OK ; liste illisible → jamais d'OK. Vert le 13/12 (run 49161289716) : deux autorisations à la télécommande,
  retour tout seul, relais par le lien du téléphone (par le protocole). Non testable sur émulateur : la vraie Freebox.

## File des corrections (toutes prises en parallèle par la tâche « Correction des rouges »)

Une ligne par bug : état (à faire / en cours : branche / essai n / corrigé : version), preuve, pistes essayées. Ligne
déplacée dans « Corrigés » quand la correction est en prod.

1. **Famille : les envois de la tablette n'arrivent jamais à la TV** (ancien titre : « le contrat fait l'aller-retour
   TV ↔ tablette ») — en cours : `veille/correction-20261212-famille-envois` (PR #18), essai 1 lu, pas fusionné.
   Ticket `rouge-main` depuis le 02/12 (rien n'est publié). Relu le 12/12 (run 48759561724) : **pas d'aller-retour** (les
   reprises de 10:11 sont les étapes Zoé du test). La vraie panne : la tablette ne réussit **aucun** échange lancé par
   elle vers la TV ; la TV ne prend son contrat et son bonus qu'à son propre échange de la minute, après les 25 s du test.
   « La tablette joint la TV directement » passait à tort (`last` compte aussi les échanges lancés par la TV). Aucun code
   de l'appli n'a changé entre le vert du 01/12 (7477ee1) et le rouge du 02/12 (834450c : seulement le banc enfant).
   **Essai 1** (Box 1.5.7 / Enfant 1.1.5, traces + test « la tablette envoie elle-même à la TV », état `out`/`error`,
   journal RÉSEAU côté serveur) : tests ciblés **verts** (famille 100 %, run 48950727247) mais banc complet de la veille
   réduite **rouge aux deux passages** (run 48950710642) : « poignée de main : Read timed out après 8 s » à chaque essai
   de la tablette vers 10.0.2.2:7364, et **aucune ligne RÉSEAU sur la TV** pendant ce temps (alors que la tablette note
   bien les connexions muettes reçues par 10.0.2.2:7366). La connexion TCP s'ouvre (côté hôte) mais n'atteint jamais le
   serveur de l'appli TV : panne intermittente du chemin tablette → hôte:7364 → TV, ou serveur TV qui n'accepte plus.
   Piste de l'essai 2 : au début de test_famille, `boxcli status` par 127.0.0.1:7364 (hôte → TV, même redirection) et
   relire le journal RÉSEAU complet de la TV (refus « trop de connexions », poignées de main coupées) ; si l'hôte joint la
   TV mais pas la tablette → bug du banc (redirection) ; si personne ne la joint par 7364 → fil d'acceptation du serveur
   TV bloqué (fermeture d'une connexion évincée pendant sa poignée de main, `evictStale`), à corriger dans l'appli.
2. **Ordinateur Android 14 : écran de blocage retiré dès qu'une fenêtre de l'appli Téléphone est ouverte** — à faire.
   Captures e05/e05a, artefact matrice-ordinateur-34 du 10/12. Depuis Enfant 1.1.4 (« appels jamais recouverts »). Piste :
   ne laisser passer que si l'appli d'appel est **la fenêtre au premier plan**, pas n'importe où sur le bureau.
3. **TV Android 8.0/8.1 : Paramètres rouverts sans code** — à faire (essai 2 : Box 1.5.6 n'a pas suffi).
4. **Arrêt forcé (TV et appli enfant) : la protection ne revient pas après un redémarrage**, alors que l'écran dit
   « redémarrez la TV » — à faire. Groupes, chaque nuit depuis le 30/11. Au minimum : message juste (« Activer la
   protection » seulement) ; mieux : prévenir le parent tout de suite.
5. **Minuit : horloge de test dans la version de recette** (décision de Paul du 12/12) — à faire. Seule la recette (icône
   orange) accepte l'horloge avancée par le banc ; la vraie appli garde son anti-triche. Puis le banc s'en sert.
6. **Demande acceptée, l'appli ne se rouvre pas** (tablette 13, ordinateur 13, 02/12) — à revérifier sur les dernières
   veilles avant d'y toucher (peut-être l'ancienne appli de test qui plantait).
7. **Pavé « Continuer (+30 min) » qui reste ouvert après une demande acceptée** (vu une fois, 30/11) — à revérifier.

Hors file : préversions d'Android (non testables tant qu'elles ne sont pas sorties, décision du 12/12) ; ce qui ne se voit
que sur la vraie Freebox (non testable sur émulateur). Appuis au hasard sur l'appli enfant Android 10 : remis dans la file
(8.) ci-dessous, avec des traces dans l'appli plutôt qu'un vrai appareil.

8. **Appli enfant, Android 10 : l'accueil ne reçoit plus d'appui** (« no registered input channel », depuis le 02/12) —
   à faire. Piste : l'appli se relance par-dessus elle-même (`HomeActivity`) ; vérifier `launchMode`, `singleTask` et
   les relances depuis le service ; ajouter une trace au journal de l'appli à chaque relance.

### Corrigés

## Bugs de l'appli à voir avec Paul (historique jusqu'au 11/12)

- 2026-12-11 · **Ordinateur Android 14 (fenêtres libres) : Coloriage utilisable pendant le couvre-feu tant qu'une fenêtre
  de l'appli Téléphone est ouverte.** Captures e05a (2e passage) et e05 (1er passage), artefact matrice-ordinateur-34 :
  l'appli Téléphone, laissée ouverte par le test « Téléphone ouvert d'ailleurs », est à côté de Coloriage, et **aucun écran
  de blocage** ; au 1er passage, l'écran de blocage était là, mais il a disparu dès l'appui sur « Demander 15 min de plus »
  (aucune demande partie, Téléphone repassé devant). Puis code parent faux non refusé, Paramètres ouverts. Nouveau depuis
  Enfant 1.1.4 (vert le 07/12) : sans doute « appels jamais recouverts » (`appWindowBelow` prend désormais la plus haute
  fenêtre, appli d'appel d'abord) qui voit l'appli Téléphone ouverte n'importe où sur le bureau et retire le blocage pour
  tout l'écran. Un enfant pourrait ouvrir le Téléphone puis jouer à côté. Même rouge sur l'ordinateur 17 (préversion).
- 2026-12-11 · **Paramètres TV rouverts sans code, Android TV 8.0/8.1 : la correction de Box 1.5.6 ne suffit pas** (deuxième
  rouge). À vérifier aussi sur la vraie Freebox avec la télécommande Free.
- 2026-12-11 · **Appli enfant, Android 10 : appuis au hasard toujours interrompus** malgré un deuxième essai (autre graine,
  après retour à l'accueil). Reste à voir sur un vrai Android 10.

- 2026-12-04 · **Tests ciblés rouges sur `main` depuis le 02/12 : famille** — la tablette reprend l'ancien contrat de la
  TV juste après que la TV a repris le sien (voir leçon du 04/12). Ça bloque toute publication. Même piste que « Ancien
  contrat repris » : `FamilySync.adopt` compare `rev` par enfant, mais `updateRules` repose une `version` neuve à chaque
  adoption ; si la TV renvoie le profil avec une révision plus grande sans en avoir changé le contenu, la tablette le reprend.
- 2026-12-04 · **TV Android 7.1 aussi : fiche de l'appli TV ouverte sans code, règles coupées** (après 7.0 le 03/12).
  → 2026-12-06 : vu aussi en tests ciblés (TV 11). Cause trouvée dans l'appli : la fiche n'était lue qu'une fois par 700 ms,
  souvent quand son arbre était encore vide, et les événements suivants tombaient dans l'attente. Box 1.5.5 la relit à
  400 ms et 1,2 s. Bug de l'appli, pas du banc.
- 2026-12-04 · **Appli enfant, Android 10 : accueil qui ne reçoit plus d'appui — troisième nuit.**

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

- 2026-12-03 · **TV Android 7.0 : fiche de l'appli TV ouverte sans code quand les règles sont coupées** (« Forcer
  l'arrêt », « Désinstaller » à portée : capture 10b-tv-fiche-appli-sans-regles, artefact matrice-tv-24, aux deux passages).
  Vert le 01/12 sur la même version de l'appli (TV 1.5.2), déjà vu une fois sur 7.1 : la correction du 01/12 (fiche
  reconnue sous une autre fenêtre) ne tient pas toujours sur Android 7.
- 2026-12-03 · **Ancien contrat repris : vu aussi sur la TV et pour Zoé** (cette nuit : TV du groupe g4 27 → 60, téléphone
  de Léo g5/g7 27 → 60, téléphone de Zoé g9 27 → 45, toujours avec une version de règles plus récente de 4 à 8 s).
  Plus un doute : c'est l'appli. Piste : `updateRules` redonne aux règles adoptées une version à l'heure de l'adoption ;
  vérifier dans `FamilySync.adopt` que la révision **par enfant** (`rev`) de l'ancien contrat ne remonte pas au retour.
- 2026-12-03 · **Appli enfant, Android 10 : accueil qui ne reçoit plus aucun appui** (2 nuits, 4 passages) : fenêtre
  « HomeActivity » sans entrée (« no registered input channel ») après un lancement par-dessus elle-même. Un enfant ou un
  parent verrait un écran figé. À reproduire sur un vrai Android 10.
- 2026-12-03 · **Ordinateur Android 12L : appli Téléphone ouverte d'ailleurs pendant le couvre-feu** : écran de blocage
  resté dessus (2e passage) ou appli Téléphone pas au premier plan (1er passage) — même rouge que sur l'ordinateur 17.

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
- (Lanceur d'Android 6 et 7, pas l'appli) Première ouverture de l'accueil : astuce « Welcome », « Wallpapers, widgets, &
  settings », « Touch & hold background to customize », bouton « GOT IT ». Liste des applis : bouton rond à points au
  milieu des icônes du bas. Android 8 à 17 : liste ouverte en glissant vers le haut ; noms longs coupés (« Coloria… »).
- Accueil une fois relié (04/12, tablette 13) : « MON CONTRAT », « Bonjour », « Vendredi · ton temps d'écran du jour »,
  cercle « Libre aujourd'hui », « Pas de limite de temps », « Demander du temps », « Lire mon contrat », « Espace parent ».
- Écran de blocage (couvre-feu) : « C'est l'heure de dormir », « L'écran est disponible à partir de … », bouton
  « Demander 15 min de plus » ; après la demande : « Demande envoyée, en attente… », « Tes parents ont reçu ta demande sur
  leur téléphone. », « Code parent : continuer », « J'ai compris », « Appeler un parent », « Appeler, les SMS et le réveil
  restent toujours possibles. »
  Sans téléphonie (ordinateur Android) : pas de bouton « Appeler un parent », la phrase du bas reste (03/12).
- Pavés du code parent : titre « Paramètres protégés » (🔒) ou « Continuer (+30 min) », « Validez sur le téléphone du
  parent (empreinte ou code), ou tapez le code ici. », chiffres, « OK », « Annuler ».
- Message du parent : emoji, titre (« À table ! »), texte, bouton « J'arrive ! » (texte blanc sur dégradé : l'OCR le lit
  seulement en ne gardant que le blanc pur).
- **Téléphone, mode simple** (2.8.2) : « Bonjour », trois boutons (maison vide : Ajouter ma TV · Appareil d'un enfant ·
  Comment ça marche), « Voir plus » ↔ « Voir moins » ; tiroirs dessous (MAISON : Mes écrans, En direct et alertes… puis
  L'appli, hors de l'écran sur 1080×1920 : faire défiler). « Passer en mode avancé » est dans le tiroir L'appli.

## À rendre humain (par le protocole aujourd'hui)

- Relier la TV depuis l'appli du parent (« Une TV ou une box » › télécommande › appli TV).
- Créer les enfants et régler leurs contrats dans l'onglet Enfants de l'appli du parent.
- Récompense et réponse à une demande de temps depuis l'appli du parent (notification, bouton).
- Côté enfant : ouvrir une appli depuis l'écran d'accueil (fait dans `test_enfant.py` avec Coloriage le 04/12 ; encore `monkey`
  dans les groupes, la famille et les scénarios, et sur l'ordinateur Android dont le lanceur a une barre des tâches), « Qui regarde ? » à la télécommande,
  « Qui utilise la tablette ? » au doigt (aujourd'hui `set_profile`).
- Deuxième parent : un deuxième émulateur avec la vraie appli (aujourd'hui un téléphone de test).

## Tests instables à surveiller

- « Enfant : code parent juste, Paramètres ouverts » (tablette 14 et 16, téléphone 7.0 et 12L, le 30/11) : cause trouvée
  (bouton de l'écran de blocage), corrigée le 30/11. Revient-il ? Alors deuxième rouge : changer de piste (rien n'attend Paul).
- « Enfant : demande de temps envoyée au parent » (téléphone 15 instable, ordinateur 14 et 17 rouges, le 30/11) :
  sans doute la même touche Entrée ; à relire après la correction. **01/12 : vert partout** (le doigt sur « Demander… »
  marche). « Code parent juste, Paramètres ouverts » : vert partout sauf l'ordinateur 17.1 (préversion, un seul passage).
- Appairage de l'appli enfant en « SSL EOF » (Android 15, 16, 17.1) : cause trouvée le 02/12 (protection pas démarrée),
  banc corrigé. Revient-il ? Alors deuxième rouge : changer de piste (rien n'attend Paul).
- Redémarrage (tablette le 01/12, téléphone de Léo à l'essai du 02/12) : le contrat de
  Léo passe de 27 à 60 après le redémarrage : plus instable, probable bug de l'appli (voir plus haut).
- Minuit, groupe TV + téléphone de Léo : rouge une fois sur deux (toujours rouge dans les groupes famille et deux enfants).
- Android TV 7.0 et 7.1 « fiche de l'appli, règles coupées : code demandé » (7.0 rouge aux deux passages le 03/12, voir bugs) et banc complet (pavé aux flèches, 2e téléphone) :
  rouge puis vert le 01/12.
- Minuit et arrêt forcé (groupes) : toujours rouges le 03/12 ; on n'y touche plus en attendant Paul.
- Visite guidée et « Accueil vide : 3 étapes » sur Android 5.0/5.1 : toujours rouges le 03/12 (la seconde suit la
  première : la visite reste à l'écran) ; en attente de la décision de Paul.
- Ordinateur 17.0 (préversion) : « Démarrage des émulateurs » rouge une fois le 03/12 ; 17.1 : pavé « Paramètres
  protégés » et demande de temps rouges une fois. **04/12 : demande de temps rouge de nouveau (17.0 et 17.1)** → arrêt, voir leçon.
- Ordinateur 13 et 17 : « Téléphone ouvert d'ailleurs (par le protocole) » rouge le 04/12 (déjà dans les bugs pour 12L/17) ;
  17.1 vert au 2e passage : la fenêtre Téléphone ne vient pas toujours devant (fenêtres libres).
- Android TV 6.0 : appairage SPAKE2 rouge puis vert le 04/12 (première fois).
- Tablette 13 : rouges dus à l'Agenda qui plante (04/12), banc corrigé. Revient-il ? Alors deuxième rouge : changer de piste.
- Android TV 16 : protection pas démarrée (07/12), banc corrigé (protection remise une fois). Revient-il malgré la remise ?
  Alors deuxième rouge : dans la file des corrections.
- Téléphone Android 11 : émulateur « device offline » après un ANR pendant les 600 appuis (07/12, première fois).
- Android TV 6.0 : « Journal TV : refus noté sans les chiffres » rouge puis vert (07/12, première fois).
- Ordinateur 12L : « Téléphone ouvert d'ailleurs (par le protocole) » rouge puis vert (10/12) ; ordinateur 14 : visite guidée
  rouge le 09/12 (une fois).
- OCR absent du runner (10/12, banc complet et ordinateur 13) : installation refaite 3 fois depuis le 11/12. Revient-il ?
  Alors deuxième rouge : changer de piste (rien n'attend Paul).
