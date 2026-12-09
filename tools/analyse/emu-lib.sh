#!/usr/bin/env bash
# Fonctions communes du banc (à « sourcer ») : démarrage des émulateurs téléphone + TV avec KVM.
#   source tools/analyse/emu-lib.sh ; emu_demarrer "$OUT"   → 0 si les deux émulateurs ont démarré
# Variables : API_PHONE, API_TV (défaut 30). Téléphone = emulator-5554, TV = emulator-5556.
API_PHONE=${API_PHONE:-30}; API_TV=${API_TV:-30}
PH=emulator-5554; TV=emulator-5556
PKG_PH=fr.paul.telecommande; PKG_TV=fr.paul.telecommande.box
export ANDROID_AVD_HOME=${ANDROID_AVD_HOME:-${RUNNER_TEMP:-/tmp}/avd}; mkdir -p "$ANDROID_AVD_HOME"
export PATH=$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH

emu_sdk() { # outils + images Android (déjà là si le cache les a restaurés : sdkmanager ne retélécharge rien)
  yes | sdkmanager --licenses >/dev/null 2>&1 || true
  sdkmanager --install "emulator" "platform-tools" \
    "system-images;android-$API_PHONE;default;x86_64" "system-images;android-$API_TV;android-tv;x86" >/dev/null || return 1
  [ -f "$ANDROID_AVD_HOME/phone.ini" ] || echo no | avdmanager create avd -f -n phone -k "system-images;android-$API_PHONE;default;x86_64" -d pixel
  [ -f "$ANDROID_AVD_HOME/tv.ini" ] || echo no | avdmanager create avd -f -n tv -k "system-images;android-$API_TV;android-tv;x86" -d tv_1080p
  return 0
}

# Instantanés (« fantômes ») : EMU_MODE=froid (défaut, aucun instantané), preparer (démarrage à froid puis instantané
# enregistré à l'arrêt), instantane (réveil depuis l'instantané, rien n'est réenregistré : chaque passage repart propre).
emu_demarrer() { # emu_demarrer <dossier des journaux>
  local log=$1; mkdir -p "$log"
  emu_sdk || return 1
  adb start-server >/dev/null 2>&1   # crée la clé adb AVANT les émulateurs (sinon « device unauthorized »)
  local opts=(-no-audio -no-boot-anim -gpu swiftshader_indirect -accel on -memory 2048 -netfast)
  case "${EMU_MODE:-froid}" in
    froid) opts+=(-no-snapshot) ;;
    preparer) opts+=(-no-snapshot-load) ;;
    instantane) opts+=(-no-snapshot-save) ;;
  esac
  local t0; t0=$(date +%s)
  # EMU_FENETRE=1 : émulateurs avec fenêtre (écran virtuel DISPLAY_TV / DISPLAY_PH), pour les regarder en direct
  if [ "${EMU_FENETRE:-0}" = 1 ]; then
    DISPLAY=${DISPLAY_TV:-:2} nohup emulator -avd tv -port 5556 "${opts[@]}" > "$log/emulateur-tv.log" 2>&1 &
    DISPLAY=${DISPLAY_PH:-:1} nohup emulator -avd phone -port 5554 "${opts[@]}" > "$log/emulateur-telephone.log" 2>&1 &
  else
    nohup emulator -avd tv -port 5556 -no-window "${opts[@]}" > "$log/emulateur-tv.log" 2>&1 &
    nohup emulator -avd phone -port 5554 -no-window "${opts[@]}" > "$log/emulateur-telephone.log" 2>&1 &
  fi
  local a b i
  for i in $(seq 1 300); do
    a=$(timeout 10 adb -s $TV shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')
    b=$(timeout 10 adb -s $PH shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')
    [ "$a" = 1 ] && [ "$b" = 1 ] && break
    if [ "$i" = 40 ] && timeout 10 adb devices | grep -q unauthorized; then adb kill-server; adb start-server >/dev/null 2>&1; fi
    pgrep -f "avd tv" >/dev/null && pgrep -f "avd phone" >/dev/null || { tail -5 "$log"/emulateur-*.log; break; }
    sleep 2
  done
  EMU_SECONDES=$(( $(date +%s) - t0 ))
  EMU_REVEIL=froid   # réveil = les DEUX émulateurs ont chargé leur instantané
  grep -q "Successfully loaded snapshot" "$log"/emulateur-tv.log 2>/dev/null && grep -q "Successfully loaded snapshot" "$log"/emulateur-telephone.log 2>/dev/null && EMU_REVEIL=instantane
  [ "$a" = 1 ] && [ "$b" = 1 ] || { echo "TV=$a téléphone=$b"; return 1; }
  local d s
  for d in $PH $TV; do for s in window_animation_scale transition_animation_scale animator_duration_scale; do
    timeout 20 adb -s $d shell settings put global $s 0; done; done
}

emu_preparer_instantanes() { # démarrage à froid, réglages, puis arrêt : l'émulateur enregistre son instantané « default_boot »
  EMU_MODE=preparer emu_demarrer "$1" || return 1
  sleep 20   # laisse Android finir ses tâches de premier démarrage avant de figer l'état
  emu_arreter
  local i; for i in $(seq 1 60); do pgrep -f "qemu-system" >/dev/null || break; sleep 2; done
  ls "$ANDROID_AVD_HOME"/phone.avd/snapshots/default_boot "$ANDROID_AVD_HOME"/tv.avd/snapshots/default_boot >/dev/null 2>&1
}

emu_installer() { # emu_installer <apk téléphone> <apk box> ; protection Box activée comme le ferait le parent
  timeout 180 adb -s $PH install -r -g "$1" >/dev/null 2>&1 || return 1
  timeout 180 adb -s $TV install -r -g "$2" >/dev/null 2>&1 || return 2
  # Box 1.6 : sans accessibilité → données d'utilisation + superposition, protection démarrée en ouvrant l'appli
  timeout 20 adb -s $TV shell appops set $PKG_TV GET_USAGE_STATS allow
  timeout 20 adb -s $TV shell appops set $PKG_TV SYSTEM_ALERT_WINDOW allow
  timeout 60 adb -s $TV shell monkey -p $PKG_TV -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1
  # Port 7363 de la Box : 127.0.0.1:7363 ici (adb forward) et 10.0.2.2:7363 depuis le téléphone ;
  # 127.0.0.1:7364 ici = redirection console, vue par la TV comme un autre appareil (10.0.2.2)
  timeout 20 adb -s $TV forward tcp:7363 tcp:7363 >/dev/null
  timeout 20 adb -s $TV emu redir add tcp:7364:7363 >/dev/null
}

emu_arreter() { timeout 20 adb -s $PH emu kill >/dev/null 2>&1; timeout 20 adb -s $TV emu kill >/dev/null 2>&1; }

# Vidéo de ce qui se passe sur un émulateur, par tranches de 170 s (limite d'Android) :
#   video_debut <dossier> ; … ; video_fin   → <dossier>/telephone-N.mp4, tv-N.mp4
video_boucle() { # video_boucle <appareil> <nom> <taille>
  local i=0
  while [ -f "$VIDEO_DIR/.en-cours" ]; do
    i=$((i+1))
    timeout 200 adb -s "$1" shell screenrecord --time-limit 170 --size "$3" --bit-rate 2000000 "/sdcard/video-$i.mp4" >/dev/null 2>&1
    timeout 60 adb -s "$1" pull "/sdcard/video-$i.mp4" "$VIDEO_DIR/$2-$i.mp4" >/dev/null 2>&1
    timeout 20 adb -s "$1" shell rm -f "/sdcard/video-$i.mp4"
  done
}
video_debut() {
  VIDEO_DIR=$1; mkdir -p "$VIDEO_DIR"; touch "$VIDEO_DIR/.en-cours"
  video_boucle $PH telephone 720x1280 & VIDEO_PID1=$!
  video_boucle $TV tv 1280x720 & VIDEO_PID2=$!
}
video_fin() {
  [ -n "${VIDEO_DIR:-}" ] || return 0
  rm -f "$VIDEO_DIR/.en-cours"
  # SIGINT : screenrecord termine proprement le fichier en cours
  timeout 20 adb -s $PH shell pkill -INT screenrecord >/dev/null 2>&1; timeout 20 adb -s $TV shell pkill -INT screenrecord >/dev/null 2>&1
  wait "$VIDEO_PID1" "$VIDEO_PID2" 2>/dev/null || true   # borné : chaque commande adb de la boucle a un délai
}
