#!/usr/bin/env bash
# Removes the Novrin Home server. Settings, paired devices and history stay, unless --all is given.
set -euo pipefail

prefix="${PREFIX:-/usr/local}"
if [[ $# -gt 1 || ( $# -eq 1 && "$1" != "--all" ) ]]; then
    echo "Usage: sudo ./uninstall.sh [--all]" >&2; exit 2
fi
[[ "$(uname -s)" == Linux ]] || { echo "This is for Linux." >&2; exit 1; }
[[ "${EUID}" -eq 0 ]] || { echo "Put sudo in front of this command." >&2; exit 1; }

echo "Stopping the server ..."
systemctl disable --now novrin-home-server.service novrin-home-ask.timer || true
echo "Removing the program ..."
rm -rf /etc/systemd/system/novrin-home-server.service /etc/systemd/system/novrin-home-server.service.d \
    /etc/systemd/system/novrin-home-ask.service /etc/systemd/system/novrin-home-ask.timer /run/novrin-home-ask \
    "${prefix}/bin/novrin-home-ask" "${prefix}/bin/novrin-home-server" "${prefix}/lib/novrin-home" "${prefix}/share/novrin-home"
systemctl daemon-reload
if [[ "${1:-}" == "--all" ]]; then
    echo "Removing settings, paired devices and history ..."
    rm -rf /etc/novrin-home /var/lib/novrin-home /var/lib/private/novrin-home
else
    echo "Kept: /etc/novrin-home (settings) and /var/lib/novrin-home (paired devices, history). Remove them with --all."
fi
echo "Done. If you opened port 8686 in the firewall, close it again:"
echo "  sudo firewall-cmd --permanent --remove-port=8686/tcp && sudo firewall-cmd --reload"
