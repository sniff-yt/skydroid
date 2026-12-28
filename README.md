# SkyDroid

Free, open-source, **zero-API** Android AI agent inspired by Skydive — connects directly to a local **non-thinking** `qwen3-vl:2b-instruct-q4_K_M` model running on your own Debian 13 VPS.

## 1. Debian 13 VPS Setup (AI only)
Run as `root` (or with `sudo` if non-root):
```bash
bash setup-vps-ai.sh
```
Or inline as `root`:
```bash
apt-get update -qq && apt-get install -y -qq ca-certificates curl zstd && curl -fsSL https://ollama.com/install.sh | sh && mkdir -p /etc/systemd/system/ollama.service.d && printf '[Service]\nEnvironment="OLLAMA_HOST=0.0.0.0:11434"\nEnvironment="OLLAMA_KEEP_ALIVE=-1"\nEnvironment="OLLAMA_NUM_PARALLEL=1"\nEnvironment="OLLAMA_FLASH_ATTENTION=1"\nEnvironment="OLLAMA_KV_CACHE_TYPE=q8_0"\nEnvironment="OLLAMA_ORIGINS=*"\n' > /etc/systemd/system/ollama.service.d/skydroid.conf && systemctl daemon-reload && systemctl enable --now ollama && systemctl restart ollama && sleep 3 && ollama pull qwen3-vl:2b-instruct-q4_K_M
```

## 2. Install Android App (Android 11+)
Download the APK from the **Releases** page, install it, then:
1. Open **SkyDroid** → **Enable Accessibility Service** → turn on **SkyDroid**.
2. Enter your VPS URL (`http://<TAILSCALE_OR_VPS_IP>:11434`) and model (`qwen3-vl:2b-instruct-q4_K_M`) → tap **Save & Test VPS Connection**.
3. Tap **Launch Floating AI Bar**, enter a command, and tap **Run**.

> Security tip: Restrict port `11434` with `ufw` or bind `OLLAMA_HOST` to your Tailscale IP instead of exposing it publicly.
