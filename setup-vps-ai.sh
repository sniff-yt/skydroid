#!/usr/bin/env bash
set -euo pipefail

# Debian 13 (Trixie) — CPU-only local non-API AI backend for SkyDroid Android app.
# Zero cloud APIs · Zero thinking · Keeps model hot in RAM · No web app or Docker.

MODEL="${MODEL:-qwen3-vl:2b-instruct-q4_K_M}"
BIND_HOST="${OLLAMA_HOST:-0.0.0.0:11434}"

SUDO=""
if [[ "${EUID:-$(id -u)}" -ne 0 ]]; then SUDO="sudo"; fi

CORES="$(nproc 2>/dev/null || echo 2)"
RAM_GB="$(awk '/MemTotal/ {printf "%.0f", $2/1024/1024}' /proc/meminfo 2>/dev/null || echo '?')"
echo "==> Detected CPU VPS: ${CORES} vCPU, ~${RAM_GB} GB RAM"
if ! grep -qiE 'avx2|asimd|neon' /proc/cpuinfo 2>/dev/null; then
  echo "WARNING: No AVX2/NEON detected; CPU inference will be slow." >&2
fi

echo "==> [1/3] Installing Debian 13 prerequisites..."
$SUDO apt-get update -qq
$SUDO apt-get install -y -qq ca-certificates curl zstd >/dev/null

echo "==> [2/3] Installing & tuning Ollama for CPU-only VPS (bind: $BIND_HOST)..."
if ! command -v ollama >/dev/null 2>&1; then
  curl -fsSL https://ollama.com/install.sh | $SUDO sh
fi

$SUDO mkdir -p /etc/systemd/system/ollama.service.d
$SUDO tee /etc/systemd/system/ollama.service.d/skydroid.conf >/dev/null <<EOF
[Service]
Environment="OLLAMA_HOST=${BIND_HOST}"
Environment="OLLAMA_KEEP_ALIVE=-1"
Environment="OLLAMA_MAX_LOADED_MODELS=1"
Environment="OLLAMA_NUM_PARALLEL=1"
Environment="OLLAMA_ORIGINS=*"
Environment="OMP_NUM_THREADS=2"
EOF

$SUDO systemctl daemon-reload
$SUDO systemctl enable --now ollama
$SUDO systemctl restart ollama

for _ in $(seq 1 30); do
  curl -fsS "http://127.0.0.1:11434/api/tags" >/dev/null 2>&1 && break
  sleep 0.5
done

echo "==> [3/3] Pulling smallest zero-thinking GUI model: $MODEL (~1.9 GB)..."
ollama pull "$MODEL"

# Pre-warm model into RAM with small context so first Android action is faster
curl -fsS "http://127.0.0.1:11434/api/generate" \
  -H "Content-Type: application/json" \
  -d "{\"model\":\"${MODEL}\",\"keep_alive\":-1,\"options\":{\"num_thread\":2,\"num_ctx\":1024}}" >/dev/null || true

IP="$(hostname -I 2>/dev/null | awk '{print $1}' || echo '<VPS_IP>')"
echo ""
echo "Ready! Put this in the SkyDroid Android app:"
echo "  VPS URL : http://${IP}:11434"
echo "  Model   : ${MODEL}"
echo "TIP: Restrict port 11434 with ufw or bind OLLAMA_HOST to your Tailscale IP."
