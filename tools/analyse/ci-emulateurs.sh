#!/usr/bin/env bash
# Banc d'essai sur émulateurs (téléphone + TV Android) — lancé par GitHub Actions : tests ciblés à chaque envoi
# (.github/workflows/tests.yml, seulement les zones touchées) et veille de nuit (.github/workflows/veille.yml, tout).
# Démarre les deux émulateurs avec accélération KVM, installe les APK de debug compilés depuis ce commit,
# puis vérifie le fonctionnement et la sécurité de l'appli Box (appairage, refus des inconnus, résistance aux abus).
#
# Entrées (variables d'environnement) :
#   APK_PHONE, APK_BOX   chemins des APK à tester (obligatoires)
#   APK_ESSAI            APK de « Coloriage », l'appli d'essai du banc (module essai) : ouverte par l'enfant (facultatif)
#   APK_ENFANT           APK de l'appli enfant (Contrat parental Enfant) : testée sur l'émulateur téléphone, après la
#                        partie téléphone (facultatif : sans lui, pas de partie enfant)
#   API_PHONE, API_TV    niveaux d'API des émulateurs (défaut 30)
#   OUT                  dossier des résultats (défaut ./emu-resultats) : resume.md, captures/, journaux/
#   CIBLE                les-deux (défaut, banc normal) | telephone | tv : un seul émulateur (banc « Tous les Android »,
#                        de la veille de nuit, avec IMG, FORMAT, FORMAT_NOM et TOUR_MIN — voir matrice-lib.sh)
#   ZONES                zones à tester, séparées par des espaces (tools/analyse/zones.py) ; « tout » (défaut) = tout.
#                        Le socle (installation, démarrage, sécurité et appairage, plantages) passe toujours.
#   PARTIE_TEL, PARTIE_TV 0 pour sauter la partie téléphone ou TV (tests ciblés) ; les deux émulateurs démarrent quand même
#   PARTIE_ENFANT        0 pour sauter la partie appli enfant
#   APPUIS               nombre d'appuis au hasard sur le téléphone (défaut 600 ; 200 pour les tests ciblés)
#   VIDEO, STRESS        vidéo du passage (défaut 1) ; stress test complet (défaut 0, veille de nuit seulement)
#   SCENARIOS            1 : scénarios tirés au sort après la famille (SUITES × ACTIONS, veille de nuit seulement)
# Code de sortie : 0 si tout est vert, 1 sinon.
set -uo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=${OUT:-$PWD/emu-resultats}
API_PHONE=${API_PHONE:-30}; API_TV=${API_TV:-30}
mkdir -p "$OUT/captures" "$OUT/journaux"
export ANDROID_AVD_HOME=${ANDROID_AVD_HOME:-${RUNNER_TEMP:-/tmp}/avd}; mkdir -p "$ANDROID_AVD_HOME"
export PATH=$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH
PH=emulator-5554; TV=emulator-5556
PKG_PH=fr.paul.telecommande; PKG_TV=fr.paul.telecommande.box
RESUME=$OUT/resume.md; ECHECS=0
CIBLE=${CIBLE:-les-deux}
cote_tel() { [ "$CIBLE" != tv ] && [ "${PARTIE_TEL:-1}" = 1 ]; }          # partie téléphone de ce passage
cote_tv()  { [ "$CIBLE" != telephone ] && [ "${PARTIE_TV:-1}" = 1 ]; }   # partie TV de ce passage
cote_enfant() { [ "$CIBLE" != tv ] && [ "${PARTIE_ENFANT:-1}" = 1 ] && [ -n "${APK_ENFANT:-}" ]; }   # appli enfant (émulateur téléphone)
ZONES=" ${ZONES:-tout} "
zone() { [[ $ZONES == *" tout "* || $ZONES == *" $1 "* ]]; }   # zone à tester dans ce passage (tests ciblés)
APPUIS=${APPUIS:-600}
api_num() { local a=${1%%[.-]*}; echo "${a:-0}"; }   # « 37.0 » → 37
export ID=${RUNNER_TEMP:-/tmp}/id-test BOX=127.0.0.1:7363   # certificat du téléphone de test : créé pour ce run, hors des résultats publiés
ID_ENFANT=${RUNNER_TEMP:-/tmp}/id-enfant; PKG_EN=fr.paul.telecommande.enfant   # appli enfant : autre certificat de test, port 7365

ok()   { echo "| ✅ | $1 | ${2:-} |" >> "$RESUME"; echo "OK   $1 ${2:-}"; }
ko()   { echo "| ❌ | $1 | ${2:-} |" >> "$RESUME"; echo "ECHEC $1 ${2:-}"; ECHECS=$((ECHECS+1)); }
info() { echo "| ℹ️ | $1 | ${2:-} |" >> "$RESUME"; echo "INFO $1 ${2:-}"; }
cap()  { timeout 30 adb -s "$1" exec-out screencap -p > "$OUT/captures/$2.png" 2>/dev/null || true; }
cli()  { timeout 90 python3 -I "$HERE/boxcli.py" "$@" 2>&1 | tail -c 600 | tr '\n|' '  '; }
vivant() { # pidof n'existe pas avant Android 6 : liste des processus en secours
  [ -n "$(timeout 20 adb -s "$1" shell "pidof $2 2>/dev/null || ps 2>/dev/null | grep -E ' $2\$' || ps -A 2>/dev/null | grep -E ' $2\$'" | tr -d '\r')" ]; }

{ echo "# Banc d'essai émulateurs"; echo
  if [ "$CIBLE" = les-deux ]; then echo "Commit \`${GITHUB_SHA:-local}\` — téléphone API $API_PHONE, TV API $API_TV — $(date -u '+%d/%m/%Y %H:%M UTC')"
  else echo "Commit \`${GITHUB_SHA:-local}\` — ${FORMAT_NOM:-$CIBLE} — \`${IMG:-?}\` — $(date -u '+%d/%m/%Y %H:%M UTC')"; fi; echo
  echo "Zones testées :${ZONES% } (le socle passe toujours)"; echo
  echo "| | Vérification | Détail |"; echo "|---|---|---|"; } > "$RESUME"

# ---------- 1. Émulateurs ----------
# EMU_DEJA_LA=1 : émulateurs déjà démarrés (session en direct) ; sinon on les démarre ici
source "$HERE/emu-lib.sh"
[ "$CIBLE" = les-deux ] || source "$HERE/matrice-lib.sh"   # un seul émulateur, image au choix (emu-lib.sh inchangé)
if [ "${EMU_DEJA_LA:-0}" = 1 ]; then ok "Émulateurs déjà démarrés (session en direct)"
elif [ "$CIBLE" != les-deux ] && emu_demarrer "$OUT/journaux"; then ok "Démarrage de l'émulateur" "$EMU_SECONDES s, démarrage à froid · appareil $EMU_APPAREIL · écran $EMU_TAILLE"
elif [ "$CIBLE" = les-deux ] && emu_demarrer "$OUT/journaux"; then ok "Démarrage des deux émulateurs" "$EMU_SECONDES s ($([ "$EMU_REVEIL" = instantane ] && echo "réveil depuis l'instantané" || echo "démarrage à froid"))"
elif [ "$CIBLE" = les-deux ] && [ "${EMU_MODE:-froid}" = instantane ] && {
       # Seconde chance (reprise de banc/sous-bancs) : un émulateur peut s'arrêter net en chargeant son instantané sur
       # certaines machines GitHub (vu le 28/11/2026). Journaux du premier essai gardés à part, puis démarrage à froid une fois.
       for f in "$OUT"/journaux/emulateur-*.log; do [ -f "$f" ] && mv "$f" "${f%.log}-essai1.log"; done
       emu_arreter 2>/dev/null; pkill -f qemu-system 2>/dev/null; sleep 3
       EMU_MODE=froid emu_demarrer "$OUT/journaux"; }; then
  ok "Démarrage des deux émulateurs" "$EMU_SECONDES s (réveil raté, démarrage à froid en seconde chance — journaux/emulateur-*-essai1.log)"
else ko "Démarrage des émulateurs"; exit 1; fi

# ---------- 1b. Émulateurs à l'heure de GitHub ----------
# Les émulateurs figés se réveillent à la date de leur instantané (vu le 29/11/2026 : TV au 28/11, téléphone remis au 29/11
# par le réseau au bout d'un moment). Deux dates différentes = deux « jours » différents : la famille ne partage plus le
# temps du jour (les compteurs d'un autre jour sont ignorés, voulu) et ses tests échouaient selon l'ordre des tests.
# Mise à l'heure avant le lancement des applis, donc sans « saut d'heure » vu par la protection.
a_l_heure() { # a_l_heure <appareil> : écart final en secondes (vide si illisible)
  local d=$1 e t
  for essai in 0 1 2 3; do
    t=$(timeout 20 adb -s "$d" shell date +%s 2>/dev/null | tr -d '\r'); [[ $t =~ ^[0-9]+$ ]] || { echo ""; return; }
    e=$(( t - $(date +%s) )); e=${e#-}
    if [ "$e" -le 60 ] || [ $essai = 3 ]; then echo "$e"; return; fi
    case $essai in
      0) timeout 20 adb -s "$d" shell cmd alarm set-time "$(date +%s%3N)" >/dev/null 2>&1 ;;
      1) timeout 20 adb -s "$d" shell cmd time_detector suggest_manual_time --elapsed_realtime 0 --unix_epoch_time "$(date +%s%3N)" >/dev/null 2>&1 ;;
      2) timeout 20 adb -s "$d" shell date "@$(date +%s)" >/dev/null 2>&1 ;;
    esac
    sleep 1
  done
}
for d in $( { cote_tel || cote_enfant; } && echo $PH) $(cote_tv && echo $TV); do
  n=$([ $d = $PH ] && echo téléphone || echo TV); e=$(a_l_heure $d)
  if [ -n "$e" ] && [ "$e" -le 120 ]; then ok "Émulateur $n à l'heure" "écart $e s avec GitHub"
  elif [ "$CIBLE" = les-deux ]; then ko "Émulateur $n à l'heure" "écart ${e:-illisible} s : date de l'instantané, les tests famille ne seraient pas fiables"
  else info "Émulateur $n à l'heure" "écart ${e:-illisible} s, heure non réglable sur cet Android"; fi
done

# ---------- 2. Installation ----------
installer() { # installer <appareil> <apk> <api> <nom> ; -g (autorisations accordées) n'existe qu'à partir d'Android 6
  local o=(-r) r; [ "$(api_num "$3")" -ge 23 ] && o+=(-g)
  r=$(timeout 180 adb -s "$1" install "${o[@]}" "$2" 2>&1 | tr -d '\r' | tail -c 300)
  [[ $r == *Success* ]] && ok "$4" || ko "$4" "$(tr '\n' ' ' <<< "$r")"
}
cote_tel && installer $PH "$APK_PHONE" "$API_PHONE" "Installation appli téléphone"
cote_tv && installer $TV "$APK_BOX" "$API_TV" "Installation appli Box (TV)"

# ---------- Nom « Contrat parental » et icône adaptative (Téléphone 2.6.10 / TV 1.4.62) ----------
AAPT=$(ls -d "$ANDROID_HOME"/build-tools/*/aapt 2>/dev/null | sort -V | tail -1); AAPT2=${AAPT%/aapt}/aapt2   # release : chemins res/ raccourcis, on lit la table de ressources
if [ -n "$AAPT" ]; then
  bp=$(timeout 60 "$AAPT" dump badging "$APK_PHONE" 2>/dev/null); bt=$(timeout 60 "$AAPT" dump badging "$APK_BOX" 2>/dev/null)
  if cote_tel; then
  [[ $bp == *"application-label:'Contrat parental'"* ]] && ok "Nom de l'appli téléphone" "Contrat parental" || ko "Nom de l'appli téléphone" "attendu : Contrat parental"
  timeout 60 "$AAPT2" dump resources "$APK_PHONE" 2>/dev/null | grep -A6 "drawable/ic_launcher$" | grep -q "anydpi-v26" && ok "Icône adaptative téléphone" "Android 8+" || ko "Icône adaptative téléphone" "icône adaptative absente"
  fi
  if cote_tv; then
  [[ $bt == *"application-label:'Contrat parental TV'"* ]] && ok "Nom de l'appli Box" "Contrat parental TV" || ko "Nom de l'appli Box" "attendu : Contrat parental TV"
  timeout 60 "$AAPT2" dump resources "$APK_BOX" 2>/dev/null | grep -A6 "drawable/ic_launcher$" | grep -q "anydpi-v26" && ok "Icône adaptative Box" "Android 8+" || ko "Icône adaptative Box" "icône adaptative absente"
  # Box 1.6.0 : Google Play Protect bloque l'installation hors Play Store des applis qui déclarent l'une de ces quatre
  # permissions (protection contre la fraude, vu sur la Freebox le 13/12/2026) : l'appli TV n'en déclare aucune.
  mf=$(timeout 60 "$AAPT2" dump xmltree --file AndroidManifest.xml "$APK_BOX" 2>/dev/null)
  bloquantes=$(grep -oE "BIND_ACCESSIBILITY_SERVICE|BIND_NOTIFICATION_LISTENER_SERVICE|RECEIVE_SMS|READ_SMS" <<< "$mf" | sort -u | tr '\n' ' ')
  if [ -z "$mf" ]; then info "Appli TV installable sans blocage de Play Protect" "manifeste illisible par aapt2"
  elif [ -z "$bloquantes" ]; then ok "Appli TV installable sans blocage de Play Protect" "ni accessibilité, ni écouteur de notifications, ni SMS"
  else ko "Appli TV installable sans blocage de Play Protect" "déclare : $bloquantes"; fi
  fi
else info "Nom et icône" "aapt introuvable sur le banc"; fi
# Protection activée comme le ferait le parent dans les Paramètres de la TV (Box 1.6.0 : plus d'accessibilité, deux accès
# spéciaux « Afficher par-dessus les autres applis » et « Accès aux données d'utilisation ») ; l'appli ouverte juste après
# démarre la protection
if cote_tv; then
# Installation simplifiée (maquettes M1/M2 du 13/12/2026) : l'appli ouverte sans autorisation, chaque autorisation donnée
# à la télécommande (OK, OK sur l'interrupteur, retour tout seul) ou, si la page n'existe pas, écran « le téléphone prend le
# relais ». Les autorisations sont de toute façon redonnées juste après : la suite du banc ne dépend pas de ce test.
if zone accueil; then
  sortie=$(TV=$TV OUT="$OUT" PKG_TV=$PKG_TV timeout 240 python3 -I "$HERE/test_installation.py" 2>&1); echo "$sortie" > "$OUT/journaux/test-installation.txt"
  while IFS='|' read -r etat nom detail; do
    case "$etat" in OK) ok "$nom" "$detail" ;; KO) ko "$nom" "$detail" ;; INFO) info "$nom" "$detail" ;; esac
  done <<< "$sortie"
  grep -qE '^(OK|KO|INFO)\|' <<< "$sortie" || ko "Installation simplifiée de l'appli TV" "le script n'a rien rendu : $(tail -c 150 <<< "$sortie" | tr '\n' ' ')"
fi
timeout 20 adb -s $TV shell appops set $PKG_TV SYSTEM_ALERT_WINDOW allow
timeout 20 adb -s $TV shell appops set $PKG_TV GET_USAGE_STATS allow
timeout 20 adb -s $TV logcat -c
timeout 60 adb -s $TV shell monkey -p $PKG_TV -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1
fi
{ cote_tel || cote_enfant; } && timeout 20 adb -s $PH logcat -c
cote_tel && timeout 60 adb -s $PH shell monkey -p $PKG_PH -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
[ "${VIDEO:-1}" = 1 ] && video_debut "$OUT/videos"   # vidéo de tout le passage, téléphone et TV
sleep 8
cote_tv && { cap $TV 01-tv-demarrage; vivant $TV $PKG_TV && ok "Appli Box lancée" || ko "Appli Box lancée"; }
cote_tel && { cap $PH 01-telephone-accueil; vivant $PH $PKG_PH && ok "Appli téléphone lancée" || ko "Appli téléphone lancée"; }

partie_telephone() {
# ---------- 2b. Menus rangés (Téléphone 2.6.6) : onglet Réglages sans informations mélangées aux actions ----------
ecran() { timeout 30 adb -s $PH shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  local x; x=$(timeout 20 adb -s $PH exec-out cat /sdcard/ui.xml 2>/dev/null)
  [[ $x == *"<node"* ]] || x=$(timeout 20 adb -s $PH shell cat /sdcard/ui.xml 2>/dev/null | tr -d '\r')   # Android 5 : exec-out peu fiable
  # Android 5.0/5.1 : le dump revient vide sur la visite guidée (veilles du 02 au 09/12/2026, la capture la montre bien).
  # On lit alors l'écran comme un humain : capture + OCR, écrite comme un écran uiautomator (ecran_ocr.py).
  if [[ $x != *"<node"* ]]; then
    local f=0; while ! command -v tesseract >/dev/null && [ $f -lt 45 ]; do sleep 2; f=$((f + 1)); done   # OCR installé en arrière-plan
    timeout 20 adb -s $PH shell screencap -p /sdcard/ecran.png >/dev/null 2>&1
    timeout 20 adb -s $PH pull /sdcard/ecran.png "$OUT/ecran-ocr.png" >/dev/null 2>&1
    [ -s "$OUT/ecran-ocr.png" ] && x=$(timeout 150 python3 -I "$HERE/ecran_ocr.py" "$OUT/ecran-ocr.png" 2>/dev/null)
    [[ $x == *"<node"* ]] && info "Écran du téléphone lu par OCR" "uiautomator n'a rien rendu (capture lue comme un humain)" >&2
  fi
  printf '%s' "$x"; }
toucher() { # toucher l'élément dont le texte est exactement $1 (dans le dernier écran lu, $2)
  local b; b=$(printf '%s' "$2" | python3 -c 'import sys,re,html
t=sys.argv[1]; x=sys.stdin.read()
for m in re.finditer(r"<node [^>]*>", x):
    n=m.group(0); tt=re.search(r" text=\"([^\"]*)\"", n); bb=re.search(r"bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", n)
    if tt and bb and html.unescape(tt.group(1))==t:
        a=list(map(int,bb.groups())); print((a[0]+a[2])//2,(a[1]+a[3])//2); break' "$1")
  [ -n "$b" ] && timeout 20 adb -s $PH shell input tap $b && sleep 2
}
x=$(ecran)
# ---------- 2a. L'appli expliquée (Téléphone 2.7.2) : visite guidée en 6 écrans, puis « Comment ça marche » sur l'accueil vide ----------
if zone menus; then
  # Android 5 rend le texte tel qu'écrit (« 1 sur 6 »), les versions récentes en capitales : comparaison sans la casse
  if [[ ${x^^} == *"DEUX APPLIS EN UNE"* && ${x^^} == *"1 SUR 6"* ]]; then ok "Visite guidée : l'appli expliquée dès l'ouverture" "écran 1 sur 6, contrat parental d'abord"
  else ko "Visite guidée : l'appli expliquée dès l'ouverture" "texte de la nouvelle visite absent (écran lu : journaux/ecran-visite-lu.txt)"
    # Trace pour la revue (Android 5, 2e rouge le 10/12/2026 : ni ligne « lu par OCR » ni ecran-ocr.png, la capture 01 est
    # pourtant nette) : ce que le banc a vraiment lu, dump uiautomator ou OCR, pour savoir lequel ment.
    mkdir -p "$OUT/journaux"; { echo "longueur ${#x}"; printf '%s\n' "$x"; } > "$OUT/journaux/ecran-visite-lu.txt"; fi
fi
# le schéma de l'écran 2 (« Vous réglez, les écrans appliquent »), en capture
zone menus && toucher "Suivant" "$x" && { sleep 1; cap $PH 01a-telephone-visite-schema; x=$(ecran); }
toucher "Passer" "$x"; x=$(ecran)
if zone menus; then
  cap $PH 01b-telephone-accueil-vide
  if [[ ${x^^} == *"COMMENT "*"A MARCHE"* && ${x^^} == *"INSTALLEZ L"*"APPLI TV DESSUS"* ]]; then ok "Accueil vide : comment ça marche, en 3 étapes" "Ajoutez votre TV · Installez l'appli TV · Réglez le contrat"
  else ko "Accueil vide : comment ça marche, en 3 étapes" "étapes absentes de l'accueil"; fi
  # « Ajouter un écran » : le cas conseillé d'abord, les autres façons dessous
  if toucher "Ajouter ma TV" "$x"; then
    y=$(ecran); cap $PH 01c-telephone-ajouter-un-ecran
    if [[ $y == *"Une TV ou une box"* && $y == *"AUTRES FAÇONS"* ]]; then ok "Ajouter un écran : le cas conseillé d'abord" "Une TV ou une box · l'appareil d'un enfant · autres façons"
    else ko "Ajouter un écran : le cas conseillé d'abord" "choix attendus absents"; fi
    timeout 20 adb -s $PH shell input keyevent KEYCODE_BACK; sleep 2; x=$(ecran)
  fi
fi
if ! zone menus; then :
elif toucher "Réglages" "$x"; then
  x=$(ecran); cap $PH 02-telephone-reglages
  if [[ $x == *'MES ÉCRANS'* && $x == *"L&apos;APPLI"* || $x == *'MES ÉCRANS'* && $x == *"L'APPLI"* ]]; then
    if [[ $x == *'text="Vos données restent chez vous"'* ]]; then ko "Réglages : actions et informations séparées" "« Vos données » encore en ligne de menu"
    else ok "Réglages : actions et informations séparées" "Mes écrans · Enfants · L'appli, note « Vos données » en bas"; fi
  else ko "Réglages : actions et informations séparées" "parties attendues absentes"; fi
  timeout 20 adb -s $PH shell input keyevent KEYCODE_BACK
else info "Réglages : onglet non atteint par le banc"; fi

# ---------- 2b bis. Mode simple (Téléphone 2.8.2) : Réglages › Mode simple, trois grands boutons, « Voir plus », retour ----------
glisser_haut() { local s w h; s=$(timeout 20 adb -s $PH shell wm size 2>/dev/null | grep -oE '[0-9]+x[0-9]+' | tail -1); w=${s%x*}; h=${s#*x}
  [ -n "$h" ] && timeout 20 adb -s $PH shell input swipe $((w/2)) $((h*3/4)) $((w/2)) $((h/4)) 300; sleep 2; }
chercher() { # comme un humain : faire défiler (jusqu'à 3 fois) jusqu'à voir le texte $1 ; l'écran lu est dans $y
  local i e="${1//\'/\&apos;}"; y=$(ecran)
  for i in 1 2 3; do [[ $y == *"text=\"$1\""* || $y == *"text=\"$e\""* ]] && return 0; glisser_haut; y=$(ecran); done
  [[ $y == *"text=\"$1\""* || $y == *"text=\"$e\""* ]]; }
if zone menus; then
  sleep 2; x=$(ecran)
  if toucher "Réglages" "$x"; then
    x=$(ecran); [[ $x == *'text="Mode simple"'* ]] || { glisser_haut; x=$(ecran); }
    if toucher "Mode simple" "$x"; then
      sleep 2; y=$(ecran); cap $PH 02e-telephone-mode-simple
      if [[ $y == *"Ajouter ma TV"* && ${y^^} == *"COMMENT "*"A MARCHE"* && $y == *"Voir plus"* ]]; then
        ok "Mode simple : trois grands boutons" "maison vide : Ajouter ma TV · Appareil d'un enfant · Comment ça marche"
      else ko "Mode simple : trois grands boutons" "boutons attendus absents (capture 02e)"; fi
      if toucher "Voir plus" "$y"; then
        y=$(ecran); cap $PH 02f-telephone-mode-simple-voir-plus
        # Les tiroirs s'ajoutent sous « Voir moins » : « L'appli », le dernier, est sous le bord de l'écran (08/12/2026)
        t=0; [[ $y == *"Mes écrans"* ]] && t=1
        if [ $t = 1 ] && chercher "L'appli"; then ok "Mode simple : « Voir plus » ouvre les tiroirs" "Mes écrans · En direct et alertes · L'appli (en faisant défiler)"
        else cap $PH 02f-telephone-mode-simple-tiroirs; ko "Mode simple : « Voir plus » ouvre les tiroirs" "tiroirs absents (captures 02f)"; fi
        toucher "L'appli" "$y"; sleep 1
        if chercher "Passer en mode avancé" && toucher "Passer en mode avancé" "$y"; then
          y=$(ecran); cap $PH 02g-telephone-retour-mode-avance
          if [[ ${y^^} == *"COMMENT "*"A MARCHE"* && ${y^^} == *"INSTALLEZ L"*"APPLI TV DESSUS"* ]]; then ok "Mode simple : retour au mode avancé" "accueil habituel revenu"
          else ko "Mode simple : retour au mode avancé" "accueil avancé absent (capture 02g)"; fi
        else ko "Mode simple : retour au mode avancé" "« Passer en mode avancé » introuvable dans L'appli"; fi
      else ko "Mode simple : « Voir plus » ouvre les tiroirs" "« Voir plus » introuvable"; fi
    else ko "Mode simple : trois grands boutons" "interrupteur « Mode simple » absent des Réglages"; fi
    vivant $PH $PKG_PH || ko "Mode simple : l'appli tient" "appli arrêtée pendant le mode simple"
    # Quoi qu'il arrive, la suite du banc repart du mode avancé (préférence remise à zéro, APK de test débogable)
    timeout 20 adb -s $PH shell am force-stop $PKG_PH
    timeout 20 adb -s $PH shell "run-as $PKG_PH sed -i '/simple_mode/d' shared_prefs/ui.xml" >/dev/null 2>&1
    timeout 60 adb -s $PH shell monkey -p $PKG_PH -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4
  else info "Mode simple : onglet Réglages non atteint par le banc"; fi
fi

# ---------- 2c. Thème sombre du téléphone (Téléphone 2.6.7 : la télécommande suit le thème) ----------
if ! zone theme; then :
elif timeout 20 adb -s $PH shell cmd uimode night yes >/dev/null 2>&1; then
  timeout 20 adb -s $PH shell am force-stop $PKG_PH
  timeout 60 adb -s $PH shell monkey -p $PKG_PH -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
  sleep 6; cap $PH 02c-telephone-theme-sombre
  vivant $PH $PKG_PH && ok "Thème sombre du téléphone : l'appli s'ouvre" "capture 02c" || ko "Thème sombre du téléphone : l'appli s'ouvre" "appli arrêtée"
  timeout 20 adb -s $PH shell cmd uimode night no >/dev/null 2>&1
  timeout 20 adb -s $PH shell am force-stop $PKG_PH
  timeout 60 adb -s $PH shell monkey -p $PKG_PH -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4
else info "Thème sombre : commande uimode indisponible sur cet émulateur"; fi

# ---------- 2d. Banc « Tous les Android » : écran en paysage, puis tour de tous les écrans (grands formats) ----------
if [ "$CIBLE" != les-deux ]; then
  timeout 20 adb -s $PH shell settings put system accelerometer_rotation 0
  timeout 20 adb -s $PH shell settings put system user_rotation 1; sleep 5; cap $PH 02d-telephone-paysage
  vivant $PH $PKG_PH && ok "Écran tourné (paysage) : l'appli tient" "capture 02d" || ko "Écran tourné (paysage) : l'appli tient" "appli arrêtée"
  timeout 20 adb -s $PH shell settings put system user_rotation 0; sleep 3
  if [ "${TOUR_MIN:-0}" != 0 ]; then
    timeout $((TOUR_MIN*60+240)) python3 -I "$HERE/tour.py" $PH $PKG_PH "$OUT/tour" --minutes "$TOUR_MIN" > "$OUT/journaux/tour-telephone.txt" 2>&1
    n=$(python3 -I -c 'import json,sys; print(len(json.load(open(sys.argv[1]))["ecrans"]))' "$OUT/tour/ecrans.json" 2>/dev/null || echo 0)
    [ "${n:-0}" -gt 0 ] && info "Tour des écrans (captures de chaque écran)" "$n écrans, galerie tour/index.html" || info "Tour des écrans" "rien relevé (voir journaux/tour-telephone.txt)"
    timeout 60 adb -s $PH shell monkey -p $PKG_PH -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 3
  fi
fi
# ---------- 4. Téléphone : appui au hasard (graine fixe, reproductible) ----------
# --ignore-* : un plantage d'une AUTRE appli de l'émulateur (ex. Musique d'Android 7.1) n'arrête plus le passage ;
# seuls les plantages et blocages (ANR) de notre appli comptent, les autres sont signalés à part.
diag_anr_telephone() { # fenêtres, activités et traces du blocage (émulateurs userdebug : adb root possible)
  mkdir -p "$OUT/journaux/anr"
  timeout 30 adb -s $PH shell dumpsys window windows > "$OUT/journaux/anr/fenetres.txt" 2>/dev/null
  timeout 30 adb -s $PH shell dumpsys activity activities > "$OUT/journaux/anr/activites.txt" 2>/dev/null
  if timeout 30 adb -s $PH root 2>&1 | grep -qiE "restarting|already"; then
    sleep 4; timeout 60 adb -s $PH wait-for-device
    timeout 60 adb -s $PH pull /data/anr "$OUT/journaux/anr/traces" >/dev/null 2>&1
  fi
}
if zone appuis; then
m=$OUT/journaux/monkey-telephone.txt
timeout 300 adb -s $PH shell monkey -p $PKG_PH -s 4242 --throttle 120 --pct-syskeys 0 --pct-appswitch 0 \
  --ignore-crashes --ignore-timeouts --ignore-security-exceptions -v "$APPUIS" > "$m" 2>&1
if grep -qE "(CRASH|NOT RESPONDING): fr\.paul|ANR in fr\.paul" "$m"; then
  ko "$APPUIS appuis au hasard sur le téléphone" "$(grep -m2 -oE "(CRASH|NOT RESPONDING): fr\.paul[^ ]*|Reason: .*" "$m" | tr '\n' ' ' | cut -c1-160) — voir journaux/monkey-telephone.txt et journaux/anr"
  diag_anr_telephone
elif ! grep -q "Monkey finished" "$m"; then ko "$APPUIS appuis au hasard sur le téléphone" "interrompus avant la fin : voir journaux/monkey-telephone.txt"
else
  ok "$APPUIS appuis au hasard sur le téléphone" "graine 4242"
  autre=$(grep -m1 -oE "(CRASH: |ANR in |NOT RESPONDING: )[a-z0-9_.]+" "$m")
  [ -n "$autre" ] && info "Appuis au hasard : plantage d'une autre appli de l'émulateur (pas la nôtre)" "$autre"
fi
cap $PH 03-telephone-apres-monkey
fi
}   # fin de la partie téléphone

# ---------- 4b. Appli enfant (Contrat parental Enfant 1.0.0) : sur l'émulateur téléphone, après la partie téléphone ----------
# (la partie téléphone lit ses écrans avec uiautomator, qui suspendrait le service d'accessibilité de l'appli enfant)
partie_enfant() {
if [ "$(api_num "$API_PHONE")" -lt 23 ]; then info "Appli enfant" "non testable : elle demande Android 6 ou plus récent"; return; fi
installer $PH "$APK_ENFANT" "$API_PHONE" "Installation appli enfant"
# « Coloriage », l'appli d'essai du banc (module essai, jamais publiée) : la même sur tous les Android, l'enfant l'ouvre au
# doigt depuis l'accueil et la protection doit la recouvrir. Installée avant l'appli enfant lancée (elle la voit tout de suite).
if [ -n "${APK_ESSAI:-}" ] && [ -f "$APK_ESSAI" ]; then installer $PH "$APK_ESSAI" "$API_PHONE" "Installation appli d'essai (Coloriage)"
else info "Appli d'essai (Coloriage)" "APK absent : le banc reprend une appli de l'émulateur"; fi
if [ -n "$AAPT" ]; then
  be=$(timeout 60 "$AAPT" dump badging "$APK_ENFANT" 2>/dev/null)
  [[ $be == *"application-label:'Contrat parental Enfant'"* ]] && ok "Nom de l'appli enfant" "Contrat parental Enfant" || ko "Nom de l'appli enfant" "attendu : Contrat parental Enfant"
  timeout 60 "$AAPT2" dump resources "$APK_ENFANT" 2>/dev/null | grep -A6 "drawable/ic_launcher$" | grep -q "anydpi-v26" && ok "Icône adaptative enfant" "Android 8+" || ko "Icône adaptative enfant" "icône adaptative absente"
fi
# Protection activée comme le ferait le parent (Réglages › Accessibilité), accès aux statistiques d'utilisation accordé
timeout 20 adb -s $PH shell settings put secure enabled_accessibility_services $PKG_EN/.EnfantService
timeout 20 adb -s $PH shell settings put secure accessibility_enabled 1
timeout 20 adb -s $PH shell appops set $PKG_EN GET_USAGE_STATS allow
timeout 60 adb -s $PH shell monkey -p $PKG_EN -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 6; cap $PH e01-enfant-accueil
vivant $PH $PKG_EN && ok "Appli enfant lancée" || ko "Appli enfant lancée"
timeout 20 adb -s $PH forward tcp:7365 tcp:7363 >/dev/null    # 127.0.0.1:7365 ici : vu par l'appli comme venant de 127.0.0.1
timeout 20 adb -s $PH emu redir add tcp:7366:7363 >/dev/null  # 127.0.0.1:7366 ici : vu comme un autre appareil (10.0.2.2)
# Protection vraiment en marche ? (revue du 02/12/2026) : l'ancienne attente ouvrait le port local d'adb forward, toujours
# ouvert même si l'appli n'écoute pas. Sur Android 15/16 la protection ne démarrait parfois pas (écran « Deux étapes, une
# seule fois » resté à l'étape 1) : tout l'appairage tombait en « SSL EOF » et deux tests passaient à tort. On regarde si
# l'appli écoute sur 7363 (port 1CC3, état 0A) ; sinon on fait comme le parent : protection coupée puis remise, une fois.
ecoute_enfant() { timeout 10 adb -s $PH shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null | grep -qiE ':1CC3 [0-9A-F:]+ 0A'; }
pret=0
for essai in 1 2; do
  for i in $(seq 1 20); do ecoute_enfant && { pret=1; break; }; sleep 3; done
  [ $pret = 1 ] && break
  info "Appli enfant : protection pas démarrée" "coupée puis remise dans les Réglages (capture e01b-enfant-protection-arretee)"
  cap $PH e01b-enfant-protection-arretee
  timeout 20 adb -s $PH shell settings put secure enabled_accessibility_services null
  sleep 2
  timeout 20 adb -s $PH shell settings put secure enabled_accessibility_services $PKG_EN/.EnfantService
  timeout 20 adb -s $PH shell settings put secure accessibility_enabled 1
done
if [ $pret = 1 ]; then ok "Appli enfant : protection en marche" "elle attend le téléphone du parent"
else ko "Appli enfant : protection en marche" "l'appli n'écoute pas après 2 activations (capture e01b) : tests de l'appli enfant non faits"; return; fi
sortie=$(ID="$ID_ENFANT" BOX=127.0.0.1:7365 AUTRE=127.0.0.1:7366 PH=$PH OUT="$OUT" timeout 600 python3 -I "$HERE/test_enfant.py" 2>&1)
echo "$sortie" > "$OUT/journaux/test-enfant.txt"
while IFS='|' read -r etat nom detail; do
  case "$etat" in OK) ok "$nom" "$detail" ;; KO) ko "$nom" "$detail" ;; INFO) info "$nom" "$detail" ;; esac
done <<< "$sortie"
grep -qE '^(OK|KO)\|' <<< "$sortie" || ko "Tests de l'appli enfant" "le script n'a rien rendu : $(tail -c 150 <<< "$sortie" | tr '\n' ' ')"
# Appuis au hasard sur l'appli enfant (le test a coupé les règles) : ni plantage ni blocage
m=$OUT/journaux/monkey-enfant.txt
timeout 240 adb -s $PH shell monkey -p $PKG_EN -s 4242 --throttle 150 --pct-syskeys 0 --pct-appswitch 0 \
  --ignore-crashes --ignore-timeouts --ignore-security-exceptions -v 150 > "$m" 2>&1
# Android 10 (émulateur) : la fenêtre relancée par-dessus elle-même reste sans entrée (« no registered input channel »,
# « No local sync point found » dans SurfaceFlinger), et plus aucun appui n'arrive ; le même message touche l'appli du
# parent sur le même émulateur (veilles du 02 au 09/12/2026). Sans plantage ni ANR : on revient à l'accueil, on rouvre
# l'appli comme l'enfant et on refait les appuis une fois (autre graine), sans relance de l'appli sur elle-même.
relance_en=""; graine_en=4242
if ! grep -qE "(CRASH|NOT RESPONDING): fr\.paul|ANR in fr\.paul|Monkey finished" "$m" && grep -q "Injection Failed" "$m"; then
  mv "$m" "${m%.txt}-1.txt"
  timeout 20 adb -s $PH shell input keyevent KEYCODE_HOME; sleep 3
  timeout 60 adb -s $PH shell monkey -p $PKG_EN -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 4
  timeout 240 adb -s $PH shell monkey -p $PKG_EN -s 4243 --throttle 150 --pct-syskeys 0 --pct-appswitch 0 \
    --ignore-crashes --ignore-timeouts --ignore-security-exceptions -v 150 > "$m" 2>&1
  graine_en=4243; relance_en=" (refaits une fois : appuis bloqués au 1er essai, voir monkey-enfant-1.txt)"
fi
if grep -qE "(CRASH|NOT RESPONDING): fr\.paul|ANR in fr\.paul" "$m"; then ko "150 appuis au hasard sur l'appli enfant" "$(grep -m2 -oE "(CRASH|NOT RESPONDING): fr\.paul[^ ]*|Reason: .*" "$m" | tr '\n' ' ' | cut -c1-160) — voir journaux/monkey-enfant.txt"
elif ! grep -q "Monkey finished" "$m"; then ko "150 appuis au hasard sur l'appli enfant" "interrompus avant la fin : voir journaux/monkey-enfant.txt"
else ok "150 appuis au hasard sur l'appli enfant" "graine $graine_en$relance_en"; fi
sleep 2; cap $PH e10-enfant-fin
vivant $PH $PKG_EN && ok "Appli enfant toujours en marche" || ko "Appli enfant toujours en marche" "arrêtée après les appuis au hasard"
}   # fin de la partie enfant

# Banc normal : la partie téléphone tourne EN MÊME TEMPS que la partie TV (≈ 3 min de gagnées). Ses lignes vont dans un
# résumé à part, recollé à la fin ; ses échecs sont comptés via un fichier (un sous-shell ne modifie pas ECHECS).
TEL_PID=
if cote_tel || cote_enfant; then
  if [ "$CIBLE" = les-deux ]; then
    ( RESUME="$OUT/.resume-telephone.md"; ECHECS=0; : > "$RESUME"
      if cote_tel; then partie_telephone; fi
      if cote_enfant; then partie_enfant; fi
      echo "$ECHECS" > "$OUT/.echecs-telephone" ) &
    TEL_PID=$!
  else
    if cote_tel; then partie_telephone; fi
    if cote_enfant; then partie_enfant; fi
  fi
fi

if cote_tv; then
# ---------- 3. Sécurité du serveur de la Box (port 7363) ----------
timeout 20 adb -s $TV forward tcp:7363 tcp:7363 >/dev/null   # 127.0.0.1:7363 ici : vu par la TV comme venant de 127.0.0.1
timeout 20 adb -s $TV emu redir add tcp:7364:7363 >/dev/null  # 127.0.0.1:7364 ici : vu par la TV comme venant de 10.0.2.2 (un autre appareil)
# Protection de la TV vraiment en marche ? (revue du 07/12/2026) : l'attente sur 127.0.0.1:7363 ouvrait le port local
# d'adb forward, toujours ouvert même quand l'appli n'écoute pas. Android TV 16 (veille 47810792395, deux passages) :
# écran « Activez la protection » resté affiché, tout le serveur en « SSL EOF », « sans certificat refusée » vert à tort.
# Même leçon que l'appli enfant le 02/12 : on regarde si l'appli écoute sur la TV (port 7363 = 1CC3, état 0A) ; sinon on
# fait comme le parent : accès redonnés et appli TV rouverte (elle démarre la protection), une fois.
ecoute_tv() { timeout 10 adb -s $TV shell cat /proc/net/tcp6 /proc/net/tcp 2>/dev/null | grep -qiE ':1CC3 [0-9A-F:]+ 0A'; }
pret_tv=0
for essai in 1 2; do
  for i in $(seq 1 20); do ecoute_tv && { pret_tv=1; break; }; sleep 3; done
  [ $pret_tv = 1 ] && break
  info "TV : protection pas démarrée" "accès redonnés, appli TV rouverte (capture 01b-tv-protection-arretee)"
  cap $TV 01b-tv-protection-arretee
  timeout 20 adb -s $TV shell appops set $PKG_TV SYSTEM_ALERT_WINDOW allow
  timeout 20 adb -s $TV shell appops set $PKG_TV GET_USAGE_STATS allow
  timeout 60 adb -s $TV shell monkey -p $PKG_TV -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1
done
if [ $pret_tv = 1 ]; then ok "TV : protection en marche" "l'appli écoute, elle attend le téléphone du parent"
  # Box 1.6.0 : service de premier plan (plus d'accessibilité) — Android ne l'arrête pas en arrière-plan
  svc=$(timeout 30 adb -s $TV shell dumpsys activity services $PKG_TV 2>/dev/null | tr -d '\r')
  if grep -q "GuardService" <<< "$svc" && grep -q "isForeground=true" <<< "$svc"; then ok "TV : protection en service de premier plan" "sans accessibilité"
  elif grep -q "GuardService" <<< "$svc"; then ko "TV : protection en service de premier plan" "service en marche mais pas au premier plan : Android peut l'arrêter"
  else ko "TV : protection en service de premier plan" "GuardService absent des services de l'appli"; fi
else ko "TV : protection en marche" "l'appli n'écoute pas après 2 lancements (capture 01b) : sécurité du serveur et appairage non testés"; fi
if [ $pret_tv = 1 ]; then
r=$(cli nocert); [[ $r == *"refusé"* ]] && ok "Connexion sans certificat refusée" || ko "Connexion sans certificat refusée" "$r"
r=$(cli status); [[ $r == *'"ok": false'* || $r == *"non appairé"* ]] && ok "Téléphone inconnu refusé" "${r:0:120}" || ko "Téléphone inconnu refusé" "$r"

r=$(cli pair_start); info "Demande d'appairage" "${r:0:120}"
# Code lu sur l'écran TV : jusqu'à 3 codes affichés, 3 lectures (tools/analyse/lire_code.py : la ligne des 6 grands
# chiffres est découpée et lue seule, en noir sur blanc ; avant le 29/11/2026, tesseract sur l'écran entier lisait
# souvent les 5 comme des 9). Ne PAS lire l'écran avec uiautomator (avant la Box 1.6.0 il suspendait son service d'accessibilité,
# qui referme alors sa fenêtre d'appairage (vu le 28/11/2026 : code bien lu, appairage refusé).
appaire=0; faux_fait=0; code=""; ocr_absent=0
for essai in 1 2 3; do
  [ $essai = 1 ] || { sleep 5; cli pair_start >/dev/null; }
  nom=02-tv-code-appairage; [ $essai = 1 ] || nom=$nom-$essai
  sleep 4; cap $TV $nom
  code=""; command -v tesseract >/dev/null && code=$(timeout 120 python3 -I "$HERE/lire_code.py" "$OUT/captures/$nom.png" 2>/dev/null)
  # Sans OCR (miroir apt du runner muet, veille du 10/12/2026), le dire en clair : la capture est nette, rien à relire.
  command -v tesseract >/dev/null || { ocr_absent=1; info "Code non lu" "OCR absent du runner (installation ratée) : capture $nom.png nette, pas un bug de l'appli"; break; }
  if [ ${#code} != 6 ]; then info "Code illisible, nouvel essai" "essai $essai"; continue; fi
  if [ $faux_fait = 0 ]; then
    faux=$(printf '%06d' $(( (10#$code + 1) % 1000000 ))); faux_fait=1
    r=$(cli pair "$faux"); [[ $r == *'"ok": false'* || $r != *'"ok": true'* ]] && ok "Mauvais code d'appairage refusé" || ko "Mauvais code d'appairage refusé" "$r"
  fi
  r=$(cli pair "$code")
  [[ $r == *'"ok": true'* ]] && { appaire=1; break; }
  info "Code mal lu, nouvel essai" "essai $essai (lu : $code)"
done
if [ $appaire = 1 ]; then
  if [[ $r == *'"box_prouve_le_code": true'* ]]; then ok "Appairage SPAKE2 avec le code affiché"; else ko "Appairage SPAKE2 avec le code affiché" "$r"; fi
  r=$(cli status); [[ $r == *'"ok": true'* ]] && ok "Téléphone appairé accepté" || ko "Téléphone appairé accepté" "${r:0:160}"
  # Canal des mises à jour (versions d'essai) choisi par le téléphone du parent (Box 1.4.72)
  r=$(cli update_channel '{"essai":true}'); [[ $r == *'"ok": true'* ]] && ok "Canal « versions d'essai » reçu par la TV" || ko "Canal « versions d'essai » reçu par la TV" "${r:0:120}"
  cli update_channel '{"essai":false}' >/dev/null
  # Activité : la TV envoie le détail des séances [appli, début, fin] (diagrammes du téléphone, Box 1.4.56)
  if zone activite; then
  maint=$(( $(date +%s) * 1000 ))
  r=$(timeout 90 python3 -I "$HERE/boxcli.py" usage "{\"from\":$((maint - 7*86400000)),\"to\":$maint}" 2>&1 | python3 -I -c '
import json, sys
try:
    d = json.loads(sys.stdin.read()); s = d.get("sessions")
    ok = isinstance(s, list) and all(isinstance(x, list) and len(x) == 3 and x[1] < x[2] for x in s)
    print(("OUI " if ok else "NON ") + str(len(s) if isinstance(s, list) else "absent"))
except Exception as e: print("NON " + str(e)[:80])')
  [[ $r == OUI* ]] && ok "Activité : détail des séances envoyé par la TV" "${r#OUI } séance(s)" || ko "Activité : détail des séances envoyé par la TV" "$r"
  fi
  # Code parent refusé (TV, téléphone, validation) : toujours affiché sur la TV (Box 1.4.58)
  if zone code-parent; then
  sortie=$(TV=$TV OUT="$OUT" timeout 240 python3 -I "$HERE/test_code_parent.py" 2>&1); echo "$sortie" > "$OUT/journaux/test-code-parent.txt"
  while IFS='|' read -r etat nom detail; do
    case "$etat" in OK) ok "$nom" "$detail" ;; KO) ko "$nom" "$detail" ;; INFO) info "$nom" "$detail" ;; esac
  done <<< "$sortie"
  grep -qE '^(OK|KO)\|' <<< "$sortie" || ko "Tests du code parent" "le script n'a rien rendu : $(tail -c 150 <<< "$sortie" | tr '\n' ' ')"
  fi
  # Plusieurs téléphones (Téléphone 2.6.11 / Box 1.4.63) : mêmes règles partout, récupérées par un nouveau téléphone, un code parent par téléphone
  if zone multi; then
  sortie=$(TV=$TV OUT="$OUT" timeout 420 python3 -I "$HERE/test_multi_telephones.py" 2>&1); echo "$sortie" > "$OUT/journaux/test-multi-telephones.txt"
  while IFS='|' read -r etat nom detail; do
    case "$etat" in OK) ok "$nom" "$detail" ;; KO) ko "$nom" "$detail" ;; INFO) info "$nom" "$detail" ;; esac
  done <<< "$sortie"
  grep -qE '^(OK|KO)\|' <<< "$sortie" || ko "Tests plusieurs téléphones" "le script n'a rien rendu : $(tail -c 150 <<< "$sortie" | tr '\n' ' ')"
  fi

  # Pastille de profil : retirée en Box 1.4.66 (on vérifie qu'elle n'apparaît plus)
  touche() { for k in "$@"; do timeout 20 adb -s $TV shell input keyevent KEYCODE_$k; sleep 0.8; done; }
  # Vraie télécommande : un clavier USB virtuel branché sur la TV (outil « hid » d'Android, comme un vrai appareil).
  # Les touches « adb input » sont simulées : Android ne les montre pas au service de la Box, contrairement à une vraie télécommande.
  telecommande() {
    [ "${SANS_HID:-0}" = 1 ] && { touche "$@"; return; }
    local f=${RUNNER_TEMP:-/tmp}/telecommande.json
    python3 -I -c '
import json, sys
usage = {"DPAD_UP": 82, "DPAD_DOWN": 81, "DPAD_LEFT": 80, "DPAD_RIGHT": 79}
desc = [5,1,9,6,161,1,5,7,25,224,41,231,21,0,37,1,117,1,149,8,129,2,149,1,117,8,129,1,149,6,117,8,21,0,37,101,5,7,25,0,41,101,129,0,192]
out = [{"id": 1, "command": "register", "name": "Telecommande du banc", "vid": 4660, "pid": 22136, "bus": "usb", "descriptor": desc},
       {"id": 1, "command": "delay", "duration": 1500}]
for k in sys.argv[1:]:
    out += [{"id": 1, "command": "report", "report": [0, 0, usage.get(k, 40), 0, 0, 0, 0, 0]}, {"id": 1, "command": "delay", "duration": 80},
            {"id": 1, "command": "report", "report": [0] * 8}, {"id": 1, "command": "delay", "duration": 700}]
print("\n".join(json.dumps(o) for o in out))' "$@" > "$f"
    timeout 20 adb -s $TV push "$f" /data/local/tmp/telecommande.json >/dev/null 2>&1
    local t0 dt attendu; t0=$(date +%s%3N)
    timeout 90 adb -s $TV shell hid /data/local/tmp/telecommande.json >> "$OUT/journaux/console-touches.txt" 2>&1
    dt=$(( $(date +%s%3N) - t0 )); attendu=$(( 1500 + $# * 780 ))
    # Le clavier virtuel met ≈ 1,5 s à se brancher puis 0,8 s par touche. S'il rend la main bien plus tôt, il n'a rien
    # tapé : sur les vieux Android, le shell n'a pas le droit d'ouvrir /dev/uhid (vu sur Android TV 6.0 à 8.0).
    if [ "$dt" -lt $(( attendu / 2 )) ]; then
      echo "hid : rendu en $dt ms pour $# touche(s), ≈ $attendu ms attendus" >> "$OUT/journaux/console-touches.txt"
      if [ "$CIBLE" = les-deux ]; then ko "Télécommande du banc" "clavier virtuel hid inopérant ($dt ms pour $# touches)"
      else SANS_HID=1; info "Télécommande du banc" "clavier virtuel hid inopérant sur cet Android ($dt ms pour $# touches) : vraies touches non testables, touches simulées (adb)"; fi
      touche "$@"; return
    fi
    sleep 1
  }
  SANS_HID=0
  if [ -n "$(timeout 20 adb -s $TV shell ls /system/bin/hid 2>/dev/null | tr -d '\r' | grep -v 'No such')" ]; then info "Télécommande du banc" "clavier USB virtuel (hid)"
  elif [ "$CIBLE" = les-deux ]; then ko "Télécommande du banc" "outil hid absent de l'émulateur"
  else SANS_HID=1; info "Télécommande du banc" "outil hid absent de cet Android : vraies touches non testables, touches simulées (adb)"; fi
  ko_touches() { # échec qui dépend des vraies touches : seulement « non testable » quand l'Android de l'émulateur n'a pas hid
    if [ "$SANS_HID" = 1 ]; then info "$1" "non testable sans clavier virtuel (hid) sur cette version : ${2:-}"; else ko "$1" "${2:-}"; fi; }
  pastille() { timeout 90 python3 -I "$HERE/boxcli.py" status 2>&1 | python3 -I -c 'import json,sys
try:
    d=json.loads(sys.stdin.read()); b=d.get("badge") or {}; p=d.get("profile") or {}
    print(" ".join(k for k in ("visible","selected","home","who","pin") if b.get(k)) + " | profil=" + str(p.get("name","aucun")) + " | accueil=" + str(b.get("homeApp","")))
except Exception as e: print("erreur " + str(e)[:80])'; }
  if zone accueil; then
  cli set_rules '{"rules":{"enabled":true,"protectSettings":false,"stillThereMin":0,"version":9001,"profiles":[{"id":"leo","name":"Léo","emoji":"🦖"},{"id":"zoe","name":"Zoé","emoji":"🦄"}]}}' >/dev/null
  sleep 4; cap $TV 05-tv-qui-regarde; touche DPAD_CENTER; sleep 3
  touche HOME; sleep 5; b=$(pastille); cap $TV 06-tv-pastille-accueil
  # Box 1.4.66 : pastille de profil retirée (demande de Paul). Elle ne doit plus apparaître, même en allant tout en haut à droite.
  [[ $b != *visible* && $b != erreur* ]] && ok "Pastille de profil retirée de l'accueil" "${b:0:140}" || ko "Pastille de profil retirée de l'accueil" "${b:0:160}"
  telecommande DPAD_UP DPAD_UP DPAD_UP DPAD_UP DPAD_UP DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT DPAD_RIGHT
  sleep 1; b=$(pastille); cap $TV 07-tv-haut-droite-sans-pastille
  [[ $b != *visible* && $b != *selected* && $b != *who* && $b != erreur* ]] && ok "Haut puis droite sur l'accueil : pas de pastille" "${b:0:140}" || ko "Haut puis droite sur l'accueil : pas de pastille" "${b:0:160}"
  # Vraies touches de télécommande sur l'écran de l'appli Box : avant Box 1.4.63, chaque touche restait bloquée 5 s
  # (le service lisait l'écran… de sa propre appli depuis son propre fil), jusqu'à l'ANR. 12 touches ≈ 12 s si tout va bien.
  touche HOME; sleep 2
  timeout 60 adb -s $TV shell monkey -p $PKG_TV -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1; sleep 4
  timeout 20 adb -s $TV logcat -c 2>/dev/null
  t0=$SECONDS; telecommande DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_UP DPAD_UP DPAD_UP DPAD_UP DPAD_UP DPAD_UP; duree=$((SECONDS - t0))
  anr=$(timeout 20 adb -s $TV logcat -d 2>/dev/null | grep -cE "ANR in fr\.paul|Input dispatching timed out.*fr\.paul")
  cap $TV 09c-tv-appli-box-touches
  if [ "$duree" -le 30 ] && [ "${anr:-0}" = 0 ] && vivant $TV $PKG_TV; then ok "Touches de télécommande sur l'écran de l'appli Box : sans blocage" "12 touches en $duree s"
  else ko_touches "Touches de télécommande sur l'écran de l'appli Box : sans blocage" "12 touches en $duree s, ANR : ${anr:-?}"; fi
  touche HOME; sleep 2

  cli set_rules '{"rules":{"enabled":false,"version":9002}}' >/dev/null; sleep 2; touche HOME
  fi

  # Contournements par l'enfant : Paramètres par une entrée directe, heure changée, accès retiré, arrêt forcé (Box 1.4.63, 1.6.0)
  if zone protection; then
  sortie=$(TV=$TV OUT="$OUT" APK_BOX="$APK_BOX" timeout 540 python3 -I "$HERE/test_contournement.py" 2>&1); echo "$sortie" > "$OUT/journaux/test-contournement.txt"
  while IFS='|' read -r etat nom detail; do
    case "$etat" in OK) ok "$nom" "$detail" ;; KO) ko "$nom" "$detail" ;; INFO) info "$nom" "$detail" ;; esac
  done <<< "$sortie"
  grep -qE '^(OK|KO)\|' <<< "$sortie" || ko "Tests de contournement" "le script n'a rien rendu : $(tail -c 150 <<< "$sortie" | tr '\n' ' ')"
  fi
  for i in $(seq 1 20); do timeout 5 bash -c '</dev/tcp/127.0.0.1/7363' 2>/dev/null && break; sleep 3; done

  # Stress : « Code refusé » affiché 10 fois sur 10 (il ratait une fois sur 4 avant Box 1.4.63)
  if [ "${STRESS:-0}" = 1 ]; then
    bons=0
    for i in $(seq 1 10); do
      s2=$(TV=$TV OUT="$OUT" timeout 240 python3 -I "$HERE/test_code_parent.py" 2>&1); echo "--- passage $i" >> "$OUT/journaux/test-code-parent-x10.txt"; echo "$s2" >> "$OUT/journaux/test-code-parent-x10.txt"
      grep -q '^OK|Code faux sur la TV' <<< "$s2" && bons=$((bons+1))
      timeout 20 adb -s $TV shell input keyevent KEYCODE_HOME; sleep 2
    done
    [ $bons = 10 ] && ok "« Code refusé » affiché 10 passages sur 10" || ko "« Code refusé » affiché 10 passages sur 10" "$bons/10 (voir journaux/test-code-parent-x10.txt)"
  fi
else
  if [ $ocr_absent = 1 ]; then ko "Appairage SPAKE2 avec le code affiché" "OCR absent du runner (bug du banc, pas de l'appli) : tests appairés non faits"
  else ko "Appairage SPAKE2 avec le code affiché" "code illisible ou faux après 3 essais (voir captures 02-tv-code-appairage*.png) : tests appairés non faits"; fi
fi

# Un autre appareil ouvre 12 connexions muettes : le téléphone du parent doit toujours passer
r=$(FLOOD=127.0.0.1:7364 cli flood 12); [[ $r == *"BLOQUÉ"* || $r != *'"ok"'* ]] && ko "Parent servi malgré 12 connexions muettes d'un autre appareil" "$r" || ok "Parent servi malgré 12 connexions muettes d'un autre appareil"
cli profond 5000 >/dev/null; sleep 3
vivant $TV $PKG_TV && ok "Message JSON très imbriqué : Box toujours en marche" || ko "Message JSON très imbriqué : la Box a planté"
fi   # pret_tv : protection en marche

fi   # fin de la partie TV (sécurité, appairage, pastille, contournements)

if [ -n "$TEL_PID" ]; then   # fin de la partie téléphone lancée en parallèle
  wait "$TEL_PID"
  cat "$OUT/.resume-telephone.md" >> "$RESUME" 2>/dev/null
  ECHECS=$(( ECHECS + $(cat "$OUT/.echecs-telephone" 2>/dev/null || echo 1) ))
  rm -f "$OUT/.resume-telephone.md" "$OUT/.echecs-telephone"
fi

# ---------- 4c. Famille : la TV et la tablette de l'enfant partagent son contrat et son temps du jour, entre elles ----------
# (les deux applis se joignent par les redirections console : 10.0.2.2:7364 → TV, 10.0.2.2:7366 → appli enfant)
if cote_tv && cote_enfant && zone famille; then
if [[ ${GITHUB_REF_NAME:-} == vitrine/* ]]; then   # branche vitrine/… : captures du site (captures/vitrine-tv, vitrine-tablette), avant le bonus du test
  sortie=$(ADB_TV=$TV ID_TV="$ID" ID_ENFANT="$ID_ENFANT" TV=127.0.0.1:7363 ENFANT=127.0.0.1:7365 PH=$PH CAPTURES="$OUT/captures" \
    timeout 420 python3 -I "$HERE/test_famille.py" vitrine 2>&1)
  echo "$sortie" > "$OUT/journaux/vitrine.txt"
  while IFS='|' read -r etat nom detail; do
    case "$etat" in OK) ok "$nom" "$detail" ;; KO) ko "$nom" "$detail" ;; INFO) info "$nom" "$detail" ;; esac
  done <<< "$sortie"
  grep -qE '^(OK|KO|INFO)\|' <<< "$sortie" || ko "Vitrine du site" "le script n'a rien rendu : $(tail -c 150 <<< "$sortie" | tr '\n' ' ')"
fi
sortie=$(ADB_TV=$TV ID_TV="$ID" ID_ENFANT="$ID_ENFANT" TV=127.0.0.1:7363 ENFANT=127.0.0.1:7365 PH=$PH timeout 360 python3 -I "$HERE/test_famille.py" 2>&1)
echo "$sortie" > "$OUT/journaux/test-famille.txt"
while IFS='|' read -r etat nom detail; do
  case "$etat" in OK) ok "$nom" "$detail" ;; KO) ko "$nom" "$detail" ;; INFO) info "$nom" "$detail" ;; esac
done <<< "$sortie"
grep -qE '^(OK|KO|INFO)\|' <<< "$sortie" || ko "Tests de la famille" "le script n'a rien rendu : $(tail -c 150 <<< "$sortie" | tr '\n' ' ')"
cap $TV 05-tv-famille
fi


# ---------- 4d. Scénarios tirés au sort (veille de nuit seulement, SCENARIOS=1) ----------
# Une soirée de famille au hasard (contrats, bonus, profils, applis, messages, couvre-feu, appels, intrus, veille), les
# règles qui doivent toujours tenir vérifiées après chaque action ; graine au journal pour rejouer (tools/analyse/scenarios.py).
if [ "${SCENARIOS:-0}" = 1 ] && cote_tv && cote_enfant; then
  sortie=$(ADB_TV=$TV ID_TV="$ID" ID_ENFANT="$ID_ENFANT" TV=127.0.0.1:7363 ENFANT=127.0.0.1:7365 PH=$PH \
    SUITES="${SUITES:-3}" ACTIONS="${ACTIONS:-50}" timeout "${SCENARIOS_MAX_S:-5400}" python3 -I "$HERE/scenarios.py" 2>&1)
  echo "$sortie" > "$OUT/journaux/scenarios.txt"
  while IFS='|' read -r etat nom detail; do
    case "$etat" in OK) ok "$nom" "$detail" ;; KO) ko "$nom" "$detail" ;; INFO) info "$nom" "$detail" ;; esac
  done <<< "$sortie"
  grep -qE '^(OK|KO|INFO)\|' <<< "$sortie" || ko "Scénarios tirés au sort" "le script n'a rien rendu : $(tail -c 150 <<< "$sortie" | tr '\n' ' ')"
fi

# ---------- 5. TV : navigation à la télécommande ----------
if cote_tv; then
for k in DPAD_DOWN DPAD_DOWN DPAD_RIGHT DPAD_CENTER BACK HOME; do timeout 20 adb -s $TV shell input keyevent KEYCODE_$k; sleep 1; done
cap $TV 04-tv-apres-navigation
vivant $TV $PKG_TV && ok "Navigation télécommande sur la TV" || ko "Navigation télécommande sur la TV" "appli Box arrêtée"
fi

video_fin
if [ "${VIDEO:-1}" = 1 ]; then
  n=$(ls "$OUT/videos"/*.mp4 2>/dev/null | wc -l); [ "$n" -gt 0 ] && info "Vidéos du passage" "$n fichier(s) dans videos/" || info "Vidéos du passage" "aucune vidéo enregistrée"
fi

# ---------- 5b. Stress test complet (STRESS=1 : branche stress/…, [stress] dans le commit ou « Run workflow ») ----------
if [ "${STRESS:-0}" = 1 ]; then
  if [ "${appaire:-0}" = 1 ]; then source "$HERE/stress.sh"
  else ko "Stress test complet" "non lancé : le téléphone de test n'a pas pu être appairé"; fi
fi

# ---------- 6. Plantages ----------
for d in $( { cote_tel || cote_enfant; } && echo $PH) $(cote_tv && echo $TV); do
  n=$([ $d = $PH ] && echo telephone || echo tv)
  timeout 30 adb -s $d logcat -d -b crash > "$OUT/journaux/plantages-$n.txt" 2>/dev/null
  # Journal limité aux applis testées (les émulateurs ne contiennent aucune donnée personnelle)
  timeout 30 adb -s $d logcat -d -v time 2>/dev/null | grep -iE "telecommande|AndroidRuntime" | tail -n 2000 > "$OUT/journaux/logcat-$n.txt"
  autres=$(grep -oE "Process: [a-z0-9_.]+" "$OUT/journaux/plantages-$n.txt" | grep -v "fr\.paul" | sort -u | cut -d' ' -f2 | tr '\n' ' ')
  # Plantage natif (signal, moteur graphique…) : Android l'écrit « >>> fr.paul… <<< », sans ligne « Process: ».
  # Avant le 29/11/2026 il passait inaperçu (vu : Box arrêtée net par « EGL_BAD_CONTEXT » en fermant une fenêtre).
  natif=$(grep -m1 -oE ">>> fr\.paul[a-z.]* <<<" "$OUT/journaux/plantages-$n.txt")
  if grep -qE "Process: fr\.paul" "$OUT/journaux/plantages-$n.txt"; then ko "Aucun plantage ($n)" "voir journaux/plantages-$n.txt"
  elif [ -n "$natif" ]; then ko "Aucun plantage ($n)" "plantage natif ${natif//[<>]/} : $(grep -m1 -oE "Abort message: '[^']{0,140}" "$OUT/journaux/plantages-$n.txt" | cut -d"'" -f2) — voir journaux/plantages-$n.txt"
  else ok "Aucun plantage ($n)" "$([ -n "$autres" ] && echo "(plantages hors de nos applis, dans l’émulateur : $autres)")"; fi
done

rm -rf "$ID" "$ID-b" "$ID-c" "$ID_ENFANT"   # les clés des téléphones de test ne quittent jamais le runner
echo >> "$RESUME"; [ $ECHECS = 0 ] && echo "**Tout est vert.**" >> "$RESUME" || echo "**$ECHECS vérification(s) en échec.**" >> "$RESUME"
[ "${KEEP:-0}" = 1 ] || emu_arreter   # KEEP=1 : on garde les émulateurs (session en direct)
[ $ECHECS = 0 ]
