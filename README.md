# Novrin Home

See how your home server is doing, from your computer, phone or browser: how long it has been on, its disks, temperatures, apps and services, VPN devices, backups and alerts.

- **Server** – a small program for your Linux home server, in [`server`](server/README.md). Everything is measured there and stays there: no account, no cloud
- **Web page** – comes with the server, in `web`
- **Mac** – a native app with a menu bar item and notifications, in [`macos`](macos/README.md)
- **Windows and Linux** – in [`desktop`](desktop/README.md)
- **Android** – in [`android`](android/README.md)

What the server cannot find out is shown as "Not known", never as good or as zero.

Every app pairs with a code that works once, for ten minutes. The connection is encrypted, and an app only talks to the server it was paired with. Use it at home or through your VPN; do not open its port to the internet. How the parts talk to each other is in [`docs/design.md`](docs/design.md).

## Start

On the server, in the unpacked server download or a copy of this repository:

```bash
sudo ./server/install.sh
sudo novrin-home-server pair
```

Then type the address and the code into an app, or open the address in a browser.

## State

Early version. It was tested with made-up servers; the server program has not run on many real ones yet, and the Windows, Linux and Android apps have not been tried on real devices. Small known faults are in [`docs/known-issues.md`](docs/known-issues.md).
