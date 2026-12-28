#!/usr/bin/env bash
set -euo pipefail

# Debian 13 (Trixie) — ONLY the local non-API AI backend for the SkyDroid Android app.
# Zero cloud APIs · Zero thinking · Keeps model hot in RAM/VRAM · No web app or Docker.

MODEL="${MODEL:-}"
BIND_HOST="${OLLAMA_HOST:-0.0.0.0:11434}"

if [[ -z "$MODEL" ]]; then
  if command -v nvidia-smi >/dev/null 2>&1 && nvidia-smi --query-gpu=memory.total --format=csv,noheader >/dev/null 2>&1; then
    VRAM_MB="$(nvidia-smi --query-gpu=memory.total --format=csv,noheader,nounits | head -n1 | tr -d ' ')"
    if [[ "${VRAM_MB:-0}" -ge 6000 ]]; then
      MODEL="qwen3-vl:4b-instruct-q4_K_M"
    else
      MODEL="qwen3-vl:2b-instruct-q4_K_M"
    fi
  else
    MODEL="qwen3-vl:2b-instruct-q4_K_M"
  fi
fi

SUDO=""
if [[ "${EUID:-$(id -u)}" -ne 0 ]]; then SUDO="sudo"; fi

echo "==> [1/3] Installing Debian 13 prerequisites..."
$SUDO apt-get update -qq
$SUDO apt-get install -y -qq ca-certificates curl zstd >/dev/null

echo "==> [2/3] Installing & tuning Ollama (bind: $BIND_HOST)..."
if ! command -v ollama >/dev/null 2>&1; then
  curl -fsSL https://ollama.com/install.sh | $SUDO sh
fi

$SUDO mkdir -p /etc/systemd/system/ollama.service.d
$SUDO tee /etc/systemd/system/ollama.service.d/skydroid.conf >/dev/null <<EOF
[Service]
Environment="OLLAMA_HOST=${BIND_HOST}"
Environment="OLLAMA_KEEP_ALIVE=-1"
Environment="OLLAMA_NUM_PARALLEL=1"
Environment="OLLAMA_FLASH_ATTENTION=1"
Environment="OLLAMA_KV_CACHE_TYPE=q8_0"
Environment="OLLAMA_ORIGINS=*"
EOF

$SUDO systemctl daemon-reload
$SUDO systemctl enable --now ollama
$SUDO systemctl restart ollama

for _ in $(seq 1 30); do
  curl -fsS "http://127.0.0.1:11434/api/tags" >/dev/null 2>&1 && break
  sleep 0.5
done

echo "==> [3/3] Pulling zero-thinking model: $MODEL..."
ollama pull "$MODEL"

# Pre-warm model so the very first tap from Android is instant
curl -fsS "http://127.0.0.1:11434/api/generate" \
  -H "Content-Type: application/json" \
  -d "{\"model\":\"${MODEL}\",\"keep_alive\":-1}" >/dev/null || true

IP="$(hostname -I 2>/dev/null | awk '{print $1}' || echo '<VPS_IP>')"
echo ""
echo "Done! Put this in the SkyDroid Android app:"
echo "  VPS URL : http://${IP}:11434"
echo "  Model   : ${MODEL}"
echo "TIP: For security, restrict port 11434 with ufw or bind OLLAMA_HOST to your Tailscale IP."
