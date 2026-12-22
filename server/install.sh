#!/usr/bin/env bash
# Installs the Novrin Home server on Linux with systemd. Run it again to update.
#   sudo ./install.sh              the server gets a user of its own
#   sudo ./install.sh --as NAME    the server runs as this user (when only this user may ask novrin-server)
# PREFIX (default /usr/local) and DESTDIR (for packages: only copies, starts nothing) can be set.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
prefix="${PREFIX:-/usr/local}"
dest="${DESTDIR:-}"
user=""
if [[ "${1:-}" == "--as" && -n "${2:-}" ]]; then
    user="$2"
elif [[ $# -gt 0 ]]; then
    echo "Usage: sudo ./install.sh [--as NAME]" >&2; exit 2
fi
if [[ -z "${dest}" ]]; then
    [[ "$(uname -s)" == Linux ]] || { echo "This installs the server on Linux. On a Mac, start it by hand (see README.md)." >&2; exit 1; }
    [[ "${EUID}" -eq 0 ]] || { echo "Put sudo in front of this command." >&2; exit 1; }
    for program in python3 openssl systemctl; do
        command -v "${program}" >/dev/null || { echo "The program ${program} is missing. Install it first." >&2; exit 1; }
    done
fi
if [[ -n "${user}" ]]; then
    uid="$(id -u "${user}")" || { echo "There is no user ${user}." >&2; exit 1; }
fi

echo "Copying the program to ${prefix} ..."
umask 022
mkdir -p "${dest}${prefix}/bin" "${dest}${prefix}/lib/novrin-home/novrin_home" "${dest}${prefix}/share/novrin-home" "${dest}/etc/systemd/system"
cp "${here}"/novrin_home/*.py "${dest}${prefix}/lib/novrin-home/novrin_home/"
cp "${here}/novrin-home-server" "${dest}${prefix}/bin/novrin-home-server"
cp "${here}/novrin-home-ask" "${dest}${prefix}/bin/novrin-home-ask"
chmod 755 "${dest}${prefix}/bin/novrin-home-server" "${dest}${prefix}/bin/novrin-home-ask"
if [[ -f "${here}/../web/index.html" ]]; then
    rm -rf "${dest}${prefix}/share/novrin-home/web"
    cp -R "${here}/../web" "${dest}${prefix}/share/novrin-home/web"
else
    echo "The web page is not in this folder, so only the apps will work."
fi

unit="${dest}/etc/systemd/system/novrin-home-server.service"
sed "s|^ExecStart=/usr/bin/|ExecStart=${prefix}/bin/|" "${here}/novrin-home-server.service" > "${unit}"
sed "s|^ExecStart=/usr/bin/|ExecStart=${prefix}/bin/|" "${here}/novrin-home-ask.service" > "${dest}/etc/systemd/system/novrin-home-ask.service"
cp "${here}/novrin-home-ask.timer" "${dest}/etc/systemd/system/novrin-home-ask.timer"
if [[ -n "${user}" ]]; then
    echo "The server will run as ${user}."
    mkdir -p "${unit}.d"
    printf '[Service]\nDynamicUser=no\nUser=%s\nEnvironment=XDG_RUNTIME_DIR=/run/user/%s\n' "${user}" "${uid}" > "${unit}.d/user.conf"
fi

if [[ -e "${dest}/etc/novrin-home/config.json" ]]; then
    echo "Your settings in /etc/novrin-home/config.json stay as they are."
else
    echo "There are no settings yet, and none are needed. README.md shows what can go into /etc/novrin-home/config.json."
fi
[[ -z "${dest}" ]] || exit 0

echo "Starting the server, now and with every start of the computer ..."
systemctl daemon-reload
systemctl enable novrin-home-server.service
systemctl restart novrin-home-server.service
if command -v novrin-server >/dev/null; then
    echo "Novrin Server is here: a small helper asks it once a minute for VPN devices, apps and backups."
    systemctl enable novrin-home-ask.timer
    systemctl restart novrin-home-ask.timer
fi

if command -v firewall-cmd >/dev/null && firewall-cmd --state >/dev/null 2>&1; then
    echo
    echo "A firewall is on. To let your other devices reach the server, run:"
    echo "  sudo firewall-cmd --permanent --add-port=8686/tcp && sudo firewall-cmd --reload"
fi
echo
echo "Done. Pair your first device with:  sudo ${prefix}/bin/novrin-home-server pair"
