#!/usr/bin/env bash
# Veille de nuit : un groupe d'appareils synchronisés sur une seule machine GitHub (jusqu'à 4 émulateurs ensemble),
# puis le crible de tools/analyse/groupes.py. Lancé par .github/workflows/veille.yml (job « Groupes »).
# Fichier à part exprès : emu-lib.sh n'est pas touché (son empreinte fait partie de la clé du cache des émulateurs figés).
#
# Entrées : GROUPE (clé, voir groupes.py), ROLES (ex. « tv,tablette,tel-leo » : ordre d'appairage), APK_BOX, APK_ENFANT,
#           APK_PHONE (vraie appli du parent, sur un émulateur « parent » en plus ; PARENT_APPLI=0 pour s'en passer),
#           OUT (résultats : resume.md, captures/, journaux/), API (défaut 30).
# Wi-Fi partagé (émulateur 36.5 et plus) : tous les émulateurs de la machine sont sur un même Wi-Fi virtuel, comme à la
# maison : la vraie appli du parent les trouve et leur parle par leur adresse Wi-Fi. Vérifié à chaque passage.
# Réseau : chaque émulateur i a son port 7363 (appli) joignable ici par adb forward (127.0.0.1:74i0, vu comme 127.0.0.1)
# et par les autres émulateurs à 10.0.2.2:74i1 (redirection console) : comme des appareils d'un même Wi-Fi.
# Code de sortie : 0 si tout est vert.
set -uo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=${OUT:-$PWD/groupe-resultats}; API=${API:-30}
mkdir -p "$OUT/captures" "$OUT/journaux"
export ANDROID_AVD_HOME=${ANDROID_AVD_HOME:-${RUNNER_TEMP:-/tmp}/avd-groupes}; mkdir -p "$ANDROID_AVD_HOME"
export PATH=$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH
RESUME=$OUT/resume.md; ECHECS=0
IFS=',' read -r -a ROLE <<< "${ROLES:?ROLES manquant}"
[ "${PARENT_APPLI:-1}" = 1 ] && [ -n "${APK_PHONE:-}" ] && ROLE+=(parent)   # le téléphone du parent, avec la vraie appli
ok()   { echo "| ✅ | $1 | ${2:-} |" >> "$RESUME"; echo "OK   $1 ${2:-}"; }
ko()   { echo "| ❌ | $1 | ${2:-} |" >> "$RESUME"; echo "ECHEC $1 ${2:-}"; ECHECS=$((ECHECS+1)); }
info() { echo "| ℹ️ | $1 | ${2:-} |" >> "$RESUME"; echo "INFO $1 ${2:-}"; }
serie() { echo "emulator-$((5554 + 2 * $1))"; }
pkg()   { case ${ROLE[$1]} in tv) echo fr.paul.telecommande.box ;; parent) echo fr.paul.telecommande ;; *) echo fr.paul.telecommande.enfant ;; esac; }

{ echo "# Groupe ${GROUPE:-?} : ${ROLES}"; echo
  echo "Commit \`${GITHUB_SHA:-local}\` — Android API $API — $(date -u '+%d/%m/%Y %H:%M UTC')"; echo
  echo "| | Vérification | Détail |"; echo "|---|---|---|"; } > "$RESUME"

# ---------- 1. Images et appareils virtuels ----------
yes | sdkmanager --licenses >/dev/null 2>&1 || true
imgs=("emulator" "platform-tools")
[[ " ${ROLE[*]} " == *" tv "* ]] && imgs+=("system-images;android-$API;android-tv;x86")
[[ " ${ROLE[*]} " == *" tablette "* || " ${ROLE[*]} " == *" tel-"* || " ${ROLE[*]} " == *" parent "* ]] && imgs+=("system-images;android-$API;default;x86_64")
sdkmanager --install "${imgs[@]}" >/dev/null || { ko "Images Android" "sdkmanager en échec"; exit 1; }
for i in "${!ROLE[@]}"; do
  r=${ROLE[$i]}
  case $r in
    tv) img="system-images;android-$API;android-tv;x86"; dev=tv_1080p ;;
    tablette) img="system-images;android-$API;default;x86_64"; dev=pixel_c ;;
    *) img="system-images;android-$API;default;x86_64"; dev=pixel ;;
  esac
  echo no | avdmanager create avd -f -n "grp-$r" -k "$img" -d "$dev" >/dev/null 2>&1 || { ko "Appareil virtuel $r" "avdmanager en échec ($dev)"; exit 1; }
done

# ---------- 2. Démarrage ensemble (à froid : chaque nuit repart propre) ----------
adb start-server >/dev/null 2>&1   # clé adb créée AVANT les émulateurs (sinon « device unauthorized »)
t0=$(date +%s)
for i in "${!ROLE[@]}"; do
  mem=1536; [ "${ROLE[$i]}" = tv ] && mem=2048
  nohup emulator -avd "grp-${ROLE[$i]}" -port $((5554 + 2 * i)) -no-window -no-audio -no-boot-anim -no-snapshot \
    -gpu swiftshader_indirect -accel on -memory $mem -cores 2 -netfast > "$OUT/journaux/emulateur-${ROLE[$i]}.log" 2>&1 &
  sleep 5   # démarrages décalés : 4 machines virtuelles d'un coup saturent les 4 processeurs du runner
done
prets=0
for essai in $(seq 1 300); do
  prets=0
  for i in "${!ROLE[@]}"; do
    [ "$(timeout 10 adb -s "$(serie $i)" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && prets=$((prets+1))
  done
  [ $prets = ${#ROLE[@]} ] && break
  [ "$essai" = 40 ] && timeout 10 adb devices | grep -q unauthorized && { adb kill-server; adb start-server >/dev/null 2>&1; }
  sleep 3
done
if [ $prets != ${#ROLE[@]} ]; then ko "Démarrage des ${#ROLE[@]} émulateurs" "$prets prêt(s) sur ${#ROLE[@]} en 15 min"; exit 1; fi
ok "Démarrage des ${#ROLE[@]} émulateurs ensemble" "$(( $(date +%s) - t0 )) s : ${ROLE[*]} · $(emulator -version 2>/dev/null | head -1 | grep -oE '[0-9]+\.[0-9]+\.[0-9]+' | head -1 | sed 's/^/émulateur /')"
free -m | awk '/Mem:/ {print "Mémoire du runner : " $3 " Mo utilisés sur " $2}' > "$OUT/journaux/memoire.txt"

# ---------- 3. À l'heure, animations coupées, applis installées et protection activée ----------
for i in "${!ROLE[@]}"; do
  d=$(serie $i); r=${ROLE[$i]}; p=$(pkg $i)
  timeout 20 adb -s $d shell cmd alarm set-time "$(date +%s%3N)" >/dev/null 2>&1
  t=$(timeout 20 adb -s $d shell date +%s 2>/dev/null | tr -d '\r'); [[ $t =~ ^[0-9]+$ ]] || t=0
  e=$(( t - $(date +%s) )); e=${e#-}
  [ "$e" -le 120 ] && ok "$r à l'heure" "écart $e s" || ko "$r à l'heure" "écart $e s : la famille ne partagerait pas le même jour"
  for s in window_animation_scale transition_animation_scale animator_duration_scale; do timeout 20 adb -s $d shell settings put global $s 0; done
  apk=$APK_ENFANT; svc=.EnfantService; cat=android.intent.category.LAUNCHER
  [ "$r" = tv ] && { apk=$APK_BOX; svc=.GuardService; cat=android.intent.category.LEANBACK_LAUNCHER; }
  [ "$r" = parent ] && apk=$APK_PHONE
  res=$(timeout 180 adb -s $d install -r -g "$apk" 2>&1 | tr -d '\r' | tail -c 200)
  [[ $res == *Success* ]] && ok "Installation sur $r" "$(basename "$apk")" || { ko "Installation sur $r" "$res"; continue; }
  if [ "$r" = parent ]; then timeout 20 adb -s $d logcat -c; continue; fi   # lancée par le crible (visite guidée lue à l'écran)
  timeout 20 adb -s $d shell settings put secure enabled_accessibility_services "$p/$svc"
  timeout 20 adb -s $d shell settings put secure accessibility_enabled 1
  timeout 20 adb -s $d shell appops set "$p" GET_USAGE_STATS allow
  timeout 20 adb -s $d logcat -c
  timeout 60 adb -s $d shell monkey -p "$p" -c $cat 1 >/dev/null 2>&1
  timeout 20 adb -s $d forward tcp:$((7400 + 10 * i)) tcp:7363 >/dev/null
  timeout 20 adb -s $d emu redir add tcp:$((7401 + 10 * i)):7363 >/dev/null
done
# Adresse réseau de l'appareil : Wi-Fi (wlan0) ; la TV Android est souvent en filaire (eth0)
wifi_ip() { for itf in wlan0 eth0; do a=$(timeout 20 adb -s "$1" shell ip -4 addr show $itf 2>/dev/null | grep -oE 'inet [0-9.]+' | cut -d' ' -f2 | head -1)
  [ -n "$a" ] && { echo "$a"; return; }; done; }
APPAREILS="["; PARENT=""; n=0; IPS=()
for i in "${!ROLE[@]}"; do IPS[$i]=$(wifi_ip "$(serie $i)"); done
for i in "${!ROLE[@]}"; do
  if [ "${ROLE[$i]}" = parent ]; then PARENT="{\"serie\":\"$(serie $i)\",\"ip\":\"${IPS[$i]}\"}"; continue; fi
  for k in $(seq 1 20); do timeout 5 bash -c "</dev/tcp/127.0.0.1/$((7400 + 10 * i))" 2>/dev/null && break; sleep 3; done
  timeout 5 bash -c "</dev/tcp/127.0.0.1/$((7400 + 10 * i))" 2>/dev/null && ok "Appli de ${ROLE[$i]} en écoute" "port 7363" || ko "Appli de ${ROLE[$i]} en écoute" "port 7363 fermé après 60 s"
  [ $n -gt 0 ] && APPAREILS+=","; n=$((n+1))
  APPAREILS+="{\"role\":\"${ROLE[$i]}\",\"serie\":\"$(serie $i)\",\"local\":\"127.0.0.1:$((7400 + 10 * i))\",\"port\":$((7401 + 10 * i)),\"ip\":\"${IPS[$i]}\"}"
done
APPAREILS+="]"
# Wi-Fi partagé : chaque émulateur joint l'appli de chacun des autres par son adresse Wi-Fi (port 7363), comme à la maison
WIFI_PARTAGE=1
info "Adresses réseau" "$(for i in "${!ROLE[@]}"; do printf '%s %s · ' "${ROLE[$i]}" "${IPS[$i]:-aucune}"; done)"
for i in "${!ROLE[@]}"; do
  [ -n "${IPS[$i]}" ] || { WIFI_PARTAGE=0; info "Réseau de ${ROLE[$i]}" "pas d'adresse (wlan0 ni eth0)"; }
done
[ $WIFI_PARTAGE = 1 ] && [ "$(printf '%s\n' "${IPS[@]}" | sort -u | wc -l)" -lt ${#ROLE[@]} ] && { WIFI_PARTAGE=0; info "Wi-Fi partagé" "plusieurs appareils ont la même adresse : ancien réseau, chacun derrière son routeur"; }
if [ $WIFI_PARTAGE = 1 ]; then
  for i in "${!ROLE[@]}"; do for j in "${!ROLE[@]}"; do
    [ $i = $j ] || [ "${ROLE[$j]}" = parent ] && continue
    timeout 20 adb -s "$(serie $i)" shell "nc -z -w 3 ${IPS[$j]} 7363 2>/dev/null || toybox nc -z -w 3 ${IPS[$j]} 7363" >/dev/null 2>&1 || {
      WIFI_PARTAGE=0; info "Wi-Fi partagé" "${ROLE[$i]} (${IPS[$i]}) ne joint pas ${ROLE[$j]} (${IPS[$j]}:7363)"; }
  done; done
fi
[ $WIFI_PARTAGE = 1 ] && ok "Wi-Fi partagé : chaque appareil joint les autres par leur adresse" "$(for i in "${!ROLE[@]}"; do printf '%s %s · ' "${ROLE[$i]}" "${IPS[$i]}"; done)" \
  || info "Wi-Fi partagé indisponible" "liaisons par les redirections 10.0.2.2 ; vraie appli du parent non testable dans ce passage"

# ---------- 4. Le crible ----------
export ID_A=${RUNNER_TEMP:-/tmp}/id-parent-a ID_B=${RUNNER_TEMP:-/tmp}/id-parent-b   # certificats de test : jamais dans les résultats
sortie=$(GROUPE=$GROUPE APPAREILS=$APPAREILS PARENT=$PARENT WIFI_PARTAGE=$WIFI_PARTAGE OUT=$OUT timeout "${CRIBLE_MAX_S:-5400}" python3 -I "$HERE/groupes.py" 2>&1)
echo "$sortie" > "$OUT/journaux/crible.txt"
while IFS='|' read -r etat nom detail; do
  case "$etat" in OK) ok "$nom" "$detail" ;; KO) ko "$nom" "$detail" ;; INFO) info "$nom" "$detail" ;; esac
done <<< "$sortie"
grep -qE '^(OK|KO|INFO)\|' <<< "$sortie" || ko "Crible du groupe" "le script n'a rien rendu : $(tail -c 200 <<< "$sortie" | tr '\n' ' ')"
grep -q "Traceback" <<< "$sortie" && ko "Crible du groupe" "erreur du banc : $(grep -A3 Traceback <<< "$sortie" | tail -1 | cut -c1-150)"

# ---------- 5. Plantages, captures finales ----------
for i in "${!ROLE[@]}"; do
  d=$(serie $i); n=${ROLE[$i]}
  timeout 30 adb -s $d exec-out screencap -p > "$OUT/captures/$n-fin.png" 2>/dev/null || true
  timeout 30 adb -s $d logcat -d -b crash > "$OUT/journaux/plantages-$n.txt" 2>/dev/null
  timeout 30 adb -s $d logcat -d -v time 2>/dev/null | grep -iE "telecommande|AndroidRuntime" | tail -n 2000 > "$OUT/journaux/logcat-$n.txt"
  natif=$(grep -m1 -oE ">>> fr\.paul[a-z.]* <<<" "$OUT/journaux/plantages-$n.txt")
  if grep -qE "Process: fr\.paul" "$OUT/journaux/plantages-$n.txt"; then ko "Aucun plantage ($n)" "voir journaux/plantages-$n.txt"
  elif [ -n "$natif" ]; then ko "Aucun plantage ($n)" "plantage natif ${natif//[<>]/} — voir journaux/plantages-$n.txt"
  else ok "Aucun plantage ($n)"; fi
done

rm -rf "$ID_A" "$ID_B" "$ID_A-intrus"   # les clés des téléphones de test ne quittent jamais le runner
echo >> "$RESUME"; [ $ECHECS = 0 ] && echo "**Tout est vert.**" >> "$RESUME" || echo "**$ECHECS vérification(s) en échec.**" >> "$RESUME"
for i in "${!ROLE[@]}"; do timeout 20 adb -s "$(serie $i)" emu kill >/dev/null 2>&1; done
[ $ECHECS = 0 ]
