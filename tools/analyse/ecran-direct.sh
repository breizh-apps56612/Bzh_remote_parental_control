#!/usr/bin/env bash
# Écran en direct : lance le serveur d'images et un tunnel Cloudflare temporaire (sans compte, sans secret),
# puis publie l'adresse en annotation du job (« ::notice title=Écran en direct:: »), lue par l'appli Banc.
# Tout tourne en arrière-plan jusqu'à la fin du job. Ce script ne fait jamais échouer le job.
#
# Variables : DIRECT_NOMS (ex. "emulator-5554=Téléphone,emulator-5556=TV"), DIRECT_DEMO=1 (essai sans émulateur).

set -u
ICI=$(cd "$(dirname "$0")" && pwd)
D="${RUNNER_TEMP:-/tmp}/direct"
mkdir -p "$D"
PORT=${PORT_DIRECT:-8765}

# Version figée et empreinte vérifiée (comme les actions du dépôt).
CF_VERSION=${CF_VERSION:-2026.8.1}
CF_SHA256=${CF_SHA256:-98d8eadbfdf8c7ec994e08260599c9be991e7833c746f98692b18bdf71c9b9dc}

info() { echo "INFO  écran en direct : $*"; }

if ! curl -fsSL --max-time 60 -o "$D/cloudflared" \
  "https://github.com/cloudflare/cloudflared/releases/download/${CF_VERSION}/cloudflared-linux-amd64"; then
  info "téléchargement du tunnel impossible, pas de direct pour ce passage"; exit 0
fi
EMPREINTE=$(sha256sum "$D/cloudflared" | cut -d' ' -f1)
if [ -n "$CF_SHA256" ] && [ "$EMPREINTE" != "$CF_SHA256" ]; then
  info "empreinte du tunnel inattendue ($EMPREINTE), pas de direct"; exit 0
fi
chmod +x "$D/cloudflared"
info "tunnel cloudflared $CF_VERSION ($EMPREINTE)"

python3 -c "import PIL" 2>/dev/null || pip install -q --user --break-system-packages pillow >/dev/null 2>&1 || true

PORT_DIRECT=$PORT nohup python3 "$ICI/ecran_direct.py" > "$D/serveur.log" 2>&1 &
nohup "$D/cloudflared" tunnel --no-autoupdate --url "http://127.0.0.1:$PORT" > "$D/tunnel.log" 2>&1 &

URL=""
for _ in $(seq 1 60); do
  URL=$(grep -oE 'https://[a-z0-9-]+\.trycloudflare\.com' "$D/tunnel.log" | head -1)
  [ -n "$URL" ] && break
  sleep 1
done
if [ -z "$URL" ]; then
  info "le tunnel n'a pas donné d'adresse, pas de direct"; tail -5 "$D/tunnel.log" || true; exit 0
fi

info "adresse $URL"

# Annonce en direct : un « statut de commit » (lisible tout de suite par l'API publique, sans e-mail ni ticket).
# Il faut la permission « statuses: write » sur le job et GH_TOKEN = github.token.
if [ -n "${GH_TOKEN:-}" ] && [ -n "${DIRECT_JOB:-}" ] && [ -n "${GITHUB_SHA:-}" ]; then
  if gh api -X POST "repos/$GITHUB_REPOSITORY/statuses/$GITHUB_SHA" \
       -f state=success -f target_url="$URL" \
       -f context="Écran en direct · ${DIRECT_JOB:0:80}" \
       -f description="run ${GITHUB_RUN_ID:-?} passage ${GITHUB_RUN_ATTEMPT:-1}" > /dev/null 2>"$D/statut.err"; then
    info "adresse annoncée à l'appli Banc"
  else
    info "annonce impossible ($(head -c 200 "$D/statut.err"))"
  fi
fi

# Contrôle depuis Internet (l'adresse met quelques secondes à être joignable).
JOIGNABLE=0
for _ in $(seq 1 30); do
  if curl -fsS --max-time 8 "$URL/etat" > /dev/null 2>&1; then JOIGNABLE=1; break; fi
  sleep 2
done
[ "$JOIGNABLE" = 1 ] || { info "adresse pas encore joignable depuis Internet (le tunnel continue d'essayer)"; exit 0; }
info "joignable depuis Internet"

# Dès qu'un émulateur est démarré : une image à travers le tunnel, pour prouver que le direct marche.
for _ in $(seq 1 120); do
  SERIE=$(curl -fsS --max-time 8 "$URL/etat" 2>/dev/null | python3 -c "import json,sys; e=json.load(sys.stdin)['ecrans']; print(e[0]['serie'] if e else '')" 2>/dev/null)
  if [ -n "$SERIE" ]; then
    sleep 20   # laisser l'écran s'afficher
    R=$(curl -fsS --max-time 20 -o "$D/essai.img" -w '%{http_code} %{content_type} %{size_download}' "$URL/image/$SERIE" 2>/dev/null)
    info "image de $SERIE reçue par Internet : $R"
    exit 0
  fi
  sleep 10
done
info "aucun émulateur vu en 20 min"
exit 0
