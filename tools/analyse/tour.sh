#!/usr/bin/env bash
# Tour automatique des deux applis (téléphone + TV) sur émulateurs — lancé par .github/workflows/tour.yml.
# Résultat dans $OUT/telephone et $OUT/tv : ecrans.json, captures/, index.html (galerie à ouvrir dans un navigateur).
set -uo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=${OUT:-$PWD/tour-resultats}; MINUTES=${MINUTES:-12}
source "$HERE/emu-lib.sh"
emu_demarrer "$OUT/journaux" || exit 1
emu_installer "$APK_PHONE" "$APK_BOX" || { echo "installation impossible"; exit 1; }
# Box 1.6.0 : accès « Afficher par-dessus les autres applis » donné comme le ferait le parent (emu-lib.sh inchangé : son
# empreinte est dans la clé du cache des émulateurs ; ses lignes d'accessibilité n'ont plus d'effet sur la TV)
timeout 20 adb -s $TV shell appops set $PKG_TV SYSTEM_ALERT_WINDOW allow
timeout 20 adb -s $TV logcat -c; timeout 20 adb -s $PH logcat -c
timeout $((MINUTES*60+300)) python3 -I "$HERE/tour.py" $PH $PKG_PH "$OUT/telephone" --minutes "$MINUTES" > "$OUT/journaux/tour-telephone.txt" 2>&1 &
p1=$!
timeout $((MINUTES*60+300)) python3 -I "$HERE/tour.py" $TV $PKG_TV "$OUT/tv" --minutes "$MINUTES" --launcher LEANBACK_LAUNCHER > "$OUT/journaux/tour-tv.txt" 2>&1 &
p2=$!
wait "$p1" "$p2"   # seulement les deux tours : un « wait » seul attendrait aussi les émulateurs, qui ne s'arrêtent jamais d'eux-mêmes
tail -n 3 "$OUT"/journaux/tour-*.txt
for d in $PH $TV; do timeout 30 adb -s $d logcat -d -b crash > "$OUT/journaux/plantages-$d.txt" 2>/dev/null; done
emu_arreter
