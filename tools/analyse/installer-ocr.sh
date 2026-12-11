#!/usr/bin/env bash
# Installe la lecture des écrans (OCR : tesseract, Pillow, numpy) sur le runner GitHub, en arrière-plan.
#
#   bash tools/analyse/installer-ocr.sh [paquets en plus]      → crée $RUNNER_TEMP/ocr-pret quand c'est fini
#
# Pourquoi (revue du 11/12/2026) : la veille du 10/12 a eu « E: Unable to locate package tesseract-ocr » sur deux runners
# (banc complet, ordinateur 13) : le miroir apt de GitHub n'a rien rendu. L'installation se faisait en une seule fois, en
# silence ; le banc lisait ensuite « code illisible » sur des captures parfaitement nettes et tout le banc complet tombait.
# → Trois essais espacés, puis un repère clair : $RUNNER_TEMP/ocr-absent si tesseract manque malgré tout (le banc le dit
# alors en toutes lettres au lieu de « code illisible »). Aucun secret, aucune donnée personnelle.
T=${RUNNER_TEMP:-/tmp}
rm -f "$T/ocr-pret" "$T/ocr-absent"
paquets="tesseract-ocr python3-pil python3-numpy $*"
for essai in 1 2 3; do
  if sudo apt-get update -qq -o Acquire::Retries=3 \
     && sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq -o Acquire::Retries=3 $paquets >/dev/null \
     && command -v tesseract >/dev/null; then
    break
  fi
  echo "OCR : installation ratée (essai $essai sur 3)"
  [ $essai = 3 ] || sleep $((essai * 15))
done
if command -v tesseract >/dev/null; then
  echo "OCR prêt : $(tesseract --version 2>&1 | head -1)"
else
  echo "OCR absent après 3 essais (miroir apt du runner)" | tee "$T/ocr-absent"
fi
touch "$T/ocr-pret"
