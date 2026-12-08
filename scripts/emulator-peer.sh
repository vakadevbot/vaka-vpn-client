#!/usr/bin/env bash
set -euo pipefail
umask 077
fixture=$(mktemp -d)
trap 'rm -rf "$fixture"' EXIT
wg genkey > "$fixture/server"
wg genkey > "$fixture/client"
server_public=$(wg pubkey < "$fixture/server")
client_public=$(wg pubkey < "$fixture/client")
sudo ip link add testvpn type wireguard
sudo ip address add 10.77.0.1/24 dev testvpn
sudo wg set testvpn listen-port 51820 private-key "$fixture/server" peer "$client_public" allowed-ips 10.77.0.2/32
sudo ip link set testvpn up
mkdir -p app/src/androidTest/assets
cat > app/src/androidTest/assets/tunnel.conf <<CONFIG
[Interface]
PrivateKey = $(cat "$fixture/client")
Address = 10.77.0.2/32
[Peer]
PublicKey = $server_public
Endpoint = 10.0.2.2:51821
AllowedIPs = 0.0.0.0/0
PersistentKeepalive = 5
CONFIG
python3 -c 'import socketserver
class Peer(socketserver.BaseRequestHandler):
    def handle(self): self.request.sendall(b"V")
socketserver.ThreadingTCPServer(("10.77.0.1",8081), Peer).serve_forever()' </dev/null >/dev/null 2>&1 &
