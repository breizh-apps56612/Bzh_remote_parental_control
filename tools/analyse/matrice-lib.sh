#!/usr/bin/env bash
# Banc « Tous les Android » (.github/workflows/matrice.yml) : UN émulateur par passage, image et format au choix.
# Sourcé par ci-emulateurs.sh APRÈS emu-lib.sh quand CIBLE vaut « telephone » ou « tv » : redéfinit le démarrage,
# l'arrêt et la vidéo. emu-lib.sh n'est pas modifié : les émulateurs figés du banc normal (clé de cache) restent valables.
#
# Variables : CIBLE (telephone | tv), IMG (paquet sdkmanager de l'image, ex. system-images;android-30;android-tv;x86),
#             FORMAT (telephone, tablette, pliable, ordinateur, tv, googletv), CANAL (0 stable, 1 bêta, 2 dev : préversion).
#             Ports inchangés : téléphone 5554, TV 5556.
# Démarrage à froid, sans instantané ni cache : le cache GitHub (10 Go) reste aux émulateurs figés du banc normal.

emu_appareil() { # profil d'appareil d'avdmanager pour un format (le premier qui existe dans cette version des outils)
  local ids d; ids=$(avdmanager list device -c 2>/dev/null)
  case "$1" in
    tv|googletv) echo tv_1080p; return ;;
    tablette) for d in pixel_tablet pixel_c "Nexus 10" "Nexus 9"; do grep -qx "$d" <<< "$ids" && { echo "$d"; return; }; done ;;
    pliable) for d in pixel_9_pro_fold pixel_fold; do grep -qx "$d" <<< "$ids" && { echo "$d"; return; }; done ;;
    ordinateur) d=$(grep -iE "desktop" <<< "$ids" | grep -iE "medium" | head -1); [ -n "$d" ] || d=$(grep -iE "desktop" <<< "$ids" | head -1)
      [ -n "$d" ] && { echo "$d"; return; } ;;
  esac
  echo pixel
}

emu_sdk() {
  yes | sdkmanager --licenses >/dev/null 2>&1 || true
  local canal=(); [ "${CANAL:-0}" -gt 0 ] 2>/dev/null && canal=(--channel="$CANAL")   # préversion (bêta, dev) de Google
  sdkmanager --install "${canal[@]}" "emulator" "platform-tools" "$IMG" >/dev/null || return 1
  local nom=phone; [ "$CIBLE" = tv ] && nom=tv
  EMU_APPAREIL=$(emu_appareil "$FORMAT")
  echo no | avdmanager create avd -f -n "$nom" -k "$IMG" -d "$EMU_APPAREIL" >/dev/null || return 1
  # Stockage plus large pour les grands formats (captures, vidéos, tour) ; clavier physique pour l'ordinateur
  { echo "disk.dataPartition.size=6G"; [ "$FORMAT" = ordinateur ] && echo "hw.keyboard=yes"; } >> "$ANDROID_AVD_HOME/$nom.avd/config.ini"
  return 0
}

emu_demarrer() { # emu_demarrer <dossier des journaux> → 0 si l'émulateur a démarré
  local log=$1; mkdir -p "$log"
  emu_sdk || return 1
  adb start-server >/dev/null 2>&1
  local mem=2048; [ "$FORMAT" = ordinateur ] && mem=4096
  local opts=(-no-audio -no-boot-anim -gpu swiftshader_indirect -accel on -memory $mem -netfast -no-snapshot -no-window)
  local nom=phone port=5554 dev=$PH; [ "$CIBLE" = tv ] && { nom=tv; port=5556; dev=$TV; }
  local t0 a i; t0=$(date +%s)
  nohup emulator -avd $nom -port $port "${opts[@]}" > "$log/emulateur-$([ $nom = tv ] && echo tv || echo telephone).log" 2>&1 &
  for i in $(seq 1 360); do
    a=$(timeout 10 adb -s $dev shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')
    [ "$a" = 1 ] && break
    if [ "$i" = 40 ] && timeout 10 adb devices | grep -q unauthorized; then adb kill-server; adb start-server >/dev/null 2>&1; fi
    pgrep -f "avd $nom" >/dev/null || { tail -5 "$log"/emulateur-*.log; break; }
    sleep 2
  done
  EMU_SECONDES=$(( $(date +%s) - t0 )); EMU_REVEIL=froid
  [ "$a" = 1 ] || { echo "boot_completed=$a"; return 1; }
  sleep 8   # démarrage à froid : le lanceur et les services finissent de s'installer
  # Écran allumé et déverrouillé (les vieux Android démarrent sur l'écran de verrouillage), animations coupées
  timeout 20 adb -s $dev shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1
  timeout 20 adb -s $dev shell wm dismiss-keyguard >/dev/null 2>&1 || timeout 20 adb -s $dev shell input keyevent 82 >/dev/null 2>&1
  timeout 20 adb -s $dev shell input keyevent 82 >/dev/null 2>&1
  timeout 20 adb -s $dev shell settings put global stay_on_while_plugged_in 7 >/dev/null 2>&1
  local s; for s in window_animation_scale transition_animation_scale animator_duration_scale; do
    timeout 20 adb -s $dev shell settings put global $s 0; done
  # Google TV : sans compte Google, l'accueil s'ouvre sur « Set up Google TV » puis la connexion au compte.
  # Essai : configuration marquée comme terminée (sans compte). Si l'accueil reste inaccessible, le banc le dit
  # (vérifications de la pastille « non testables ») au lieu de compter des échecs.
  if [ "$FORMAT" = googletv ]; then
    for s in "secure user_setup_complete 1" "global device_provisioned 1" "secure tv_user_setup_complete 1"; do
      timeout 20 adb -s $dev shell settings put $s >/dev/null 2>&1; done
    timeout 20 adb -s $dev shell am force-stop com.google.android.apps.tv.launcherx >/dev/null 2>&1
    timeout 20 adb -s $dev shell input keyevent KEYCODE_HOME >/dev/null 2>&1; sleep 3
  fi
  # Taille d'écran (pour la vidéo) : relevée une fois
  EMU_TAILLE=$(timeout 20 adb -s $dev shell wm size 2>/dev/null | grep -oE '[0-9]+x[0-9]+' | tail -1)
  return 0
}

emu_arreter() { timeout 20 adb -s $PH emu kill >/dev/null 2>&1; timeout 20 adb -s $TV emu kill >/dev/null 2>&1; }

# Vidéo : un seul appareil ; s'arrête d'elle-même si l'enregistrement échoue tout de suite (vieil Android, pas d'encodeur)
video_boucle() { # video_boucle <appareil> <nom> <taille>
  local i=0 rates=0 t
  while [ -f "$VIDEO_DIR/.en-cours" ] && [ $rates -lt 3 ]; do
    i=$((i+1)); t=$SECONDS
    timeout 200 adb -s "$1" shell screenrecord --time-limit 170 --size "$3" --bit-rate 2000000 "/sdcard/video-$i.mp4" >/dev/null 2>&1
    [ $((SECONDS - t)) -lt 5 ] && { rates=$((rates+1)); sleep 2; }
    timeout 60 adb -s "$1" pull "/sdcard/video-$i.mp4" "$VIDEO_DIR/$2-$i.mp4" >/dev/null 2>&1
    timeout 20 adb -s "$1" shell rm -f "/sdcard/video-$i.mp4"
  done
}
video_taille() { # plus grand côté ramené à 1280 (largeur et hauteur paires), d'après la taille réelle de l'écran
  local w=${EMU_TAILLE%x*} h=${EMU_TAILLE#*x}
  [[ $w =~ ^[0-9]+$ && $h =~ ^[0-9]+$ && $w -gt 0 && $h -gt 0 ]] || { echo "$1"; return; }
  if [ "$w" -ge "$h" ]; then echo "1280x$(( (h * 1280 / w) / 2 * 2 ))"; else echo "$(( (w * 1280 / h) / 2 * 2 ))x1280"; fi
}
video_debut() {
  VIDEO_DIR=$1; mkdir -p "$VIDEO_DIR"; touch "$VIDEO_DIR/.en-cours"; VIDEO_PID1=; VIDEO_PID2=
  if [ "$CIBLE" = tv ]; then video_boucle $TV tv "$(video_taille 1280x720)" & VIDEO_PID2=$!
  else video_boucle $PH telephone "$(video_taille 720x1280)" & VIDEO_PID1=$!; fi
}
video_fin() {
  [ -n "${VIDEO_DIR:-}" ] || return 0
  rm -f "$VIDEO_DIR/.en-cours"
  local d; for d in $PH $TV; do timeout 20 adb -s $d shell pkill -INT screenrecord >/dev/null 2>&1; done
  [ -n "${VIDEO_PID1:-}" ] && wait "$VIDEO_PID1" 2>/dev/null
  [ -n "${VIDEO_PID2:-}" ] && wait "$VIDEO_PID2" 2>/dev/null
  return 0
}
