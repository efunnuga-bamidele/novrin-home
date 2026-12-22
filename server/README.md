# Novrin Home server

A small program for the computer at home that is always on. It looks at uptime, processor, memory, disks, temperatures,
services, VPN devices and backups, and shows the numbers to your own paired devices. It only reads: nobody can change
anything on the computer through it. It answers at home and over the VPN, never to the rest of the internet.

It needs Python 3.9 or newer and the program `openssl`, nothing else.

## Install on Linux

```
sudo ./install.sh
sudo novrin-home-server pair
```

The installer says what it does. When a firewall is on, it prints the command that opens port 8686; it does not run it.
`sudo ./uninstall.sh` removes the program again, and with `--all` also settings, paired devices and history.

`novrin-server` tells only the administrator which VPN devices there are. So the installer adds a small helper,
`novrin-home-ask`, that asks it three fixed questions once a minute and writes the answers down for the Home server. The
server itself never gets the administrator's rights. Other users of this computer can read these answers: the names of the
VPN devices and when they were last seen, the apps, and where backups go and when. They hold no keys and no addresses.

## Try it, or use it on a Mac

```
./novrin-home-server run
./novrin-home-server pair      (in a second window)
```

A Mac shows no temperatures: they cannot be read there without special rights.

## Commands

| Command | Does |
|---|---|
| `run` | starts the server |
| `pair [--host ADDRESS]` | makes a code for one app: works once, for 10 minutes. `--host` puts another address in the link, for example the one in the VPN. With `qrencode` installed it also shows a QR code |
| `devices` | lists the paired apps |
| `forget ID` | takes the access away from one app, at once |
| `check` | measures once and prints the result |

When the server runs as a system service, put `sudo` in front of `pair`, `devices` and `forget`.

## Settings

All of them are optional, in `/etc/novrin-home/config.json`. Everybody may read this file, so put no passwords in it.
Restart the server after a change: `sudo systemctl restart novrin-home-server`.

```json
{
  "name": "Home server",
  "port": 8686,
  "bind": "",
  "backups": [{"name": "Photos", "path": "/var/mnt/backup/photos", "max_age_hours": 48}],
  "services": ["smb.service", {"unit": "sshd", "name": "Remote access"}],
  "websites": [{"name": "Family website", "url": "https://home.example.org/"}],
  "hide_disks": ["/boot"],
  "names": {"/var/mnt/media": "Films", "nvme0/Composite": "Fast disk", "phone": "Ada's phone"}
}
```

- `bind`: answer only on this address. Empty means all.
- `backups`: the newest file under `path` counts as the last good backup. Looked at every 30 minutes.
  When the folder is not there, or not all of it may be read, the backup is "not known" and makes no alert.
- `services`: must be running, or there is an alert.
- `websites`: must answer. Two tries without an answer, about a minute apart, make an alert. The certificate is not checked.
- `names`: other names for disks, temperatures, services, backups (by the `id` that `check` prints) and VPN devices.

## Where things are

Paired devices, alerts, 30 days of history and the certificate are in `/var/lib/novrin-home` (Linux service),
`~/.local/state/novrin-home` (started by hand) or `~/Library/Application Support/Novrin Home Server` (Mac). Only the
server's own user can read them. Of every app only a fingerprint of its key is kept, never the key.
If `server.pem` is deleted, the server makes a new certificate and every device has to be paired again.

Messages: `journalctl -u novrin-home-server`.

## Tests

`python3 -m unittest discover -s tests`. The Linux numbers are tested with recorded sample files.
