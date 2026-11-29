#!/usr/bin/env bash
# One-command setup for hosting the DigitalDost / PockoBots backend on an Ubuntu OCI VM.
# Usage (on your Ubuntu OCI VM):
#   git clone https://github.com/ZunairaAli18/DigitalDost.git && cd DigitalDost
#   bash scripts/deploy-oci.sh
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PORT="${POCKET_PORT:-8787}"
STATE_DIR="${POCKET_STATE:-$HOME/.local/share/pocket-agent}"
WORKSPACE_DIR="${POCKET_WORKSPACE:-$HOME/pocket-workspaces}"

echo "=== 1. Checking Node.js 22+ ==="
if ! command -v node >/dev/null 2>&1 || [ "$(node -v | sed 's/^v//' | cut -d. -f1)" -lt 22 ]; then
  curl -fsSL https://deb.nodesource.com/setup_22.x | sudo -E bash -
  sudo apt-get install -y nodejs
fi
node -v

echo "=== 2. Installing dependencies & building backend ==="
cd "$REPO_DIR"
npm ci
npm run build

echo "=== 3. Opening firewall port $PORT (iptables + ufw if present) ==="
if command -v ufw >/dev/null 2>&1; then
  sudo ufw allow "${PORT}/tcp" || true
fi
if command -v iptables >/dev/null 2>&1; then
  sudo iptables -C INPUT -p tcp --dport "$PORT" -j ACCEPT 2>/dev/null || \
    sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport "$PORT" -j ACCEPT || true
fi

echo "=== 4. Creating systemd service (digitaldost-backend) ==="
mkdir -p "$STATE_DIR" "$WORKSPACE_DIR"
SERVICE_FILE="/etc/systemd/system/digitaldost-backend.service"
sudo tee "$SERVICE_FILE" >/dev/null <<EOF
[Unit]
Description=DigitalDost Backend Server
After=network.target

[Service]
Type=simple
User=$USER
WorkingDirectory=$REPO_DIR
Environment=POCKET_HOST=0.0.0.0
Environment=POCKET_PORT=$PORT
Environment=POCKET_ALLOW_REMOTE=1
Environment=POCKET_STATE=$STATE_DIR
Environment=POCKET_WORKSPACE=$WORKSPACE_DIR
ExecStart=$(command -v node) $REPO_DIR/dist/server.js
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
EOF

sudo systemctl daemon-reload
sudo systemctl enable --now digitaldost-backend.service
sleep 2
sudo systemctl --no-pager status digitaldost-backend.service || true

PUBLIC_IP="$(curl -fsS --max-time 5 https://api.ipify.org 2>/dev/null || hostname -I | awk '{print $1}')"
TOKEN=""
if [ -f "$STATE_DIR/token.json" ]; then
  TOKEN="$(tr -d '\"' < "$STATE_DIR/token.json")"
fi

echo ""
echo "================================================================"
echo " DigitalDost Backend is live!"
echo " URL:   http://${PUBLIC_IP}:${PORT}"
echo " Token: ${TOKEN}"
echo ""
echo " Make sure TCP port ${PORT} is open in OCI Console:"
echo "   Networking -> VCN -> Security Lists -> Add Ingress Rule (0.0.0.0/0, TCP ${PORT})"
echo ""
echo " Then in the Android app:"
echo "   Settings -> Remote Backend (OCI / Server) -> paste URL & Token -> Save & Connect"
echo "================================================================"
