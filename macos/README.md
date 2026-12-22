# Novrin Home for Mac

Shows how your home server is doing: processor, memory, temperatures, disks, apps and websites, VPN devices and backups. It lives in the menu bar and tells you about each new alert once.

The app only looks. It cannot change anything on the server, and it talks to no one else.

## Pair with your server

1. On the server, run `novrin-home-server pair`. It shows an address, a code and a link.
2. Open the link on this Mac, or type the address and the code into the app. A link only asks a question; nothing happens before you say yes.

Use the server's **address**, like `192.168.1.10`. Short names like `server` and names that end in `.local` work too. Full names like `server.lan` do not: macOS does not let the app accept your server's own certificate there.

The app remembers exactly which server you paired with. If another one answers at that address, it stops and says so. If you set up the server anew, forget it in Settings and pair again.

## What macOS may ask

- **Local network**: allow it, or the app cannot reach the server. You can change it later in System Settings, Privacy & Security, Local Network.
- **Notifications**: asked after the first pairing. Without them, alerts are only in the app.
- **Keychain**: the key for your server is kept there. After an update macOS may ask again whether Novrin Home may use it. Enter your Mac's password and choose Always Allow.
- **Opening the app the first time**: it is not signed with a paid Apple account, so macOS may refuse at first. Choose Open Anyway in System Settings, Privacy & Security.

## The menu bar

The symbol shows how things are: a tick when everything is fine, a triangle when something needs attention, a question mark when it is not known, a clock while the app asks. Click it for the main numbers and the open alerts.

Closing the window does not quit the app. It goes on asking the server every 30 seconds, and every 10 seconds while you look. To quit, click the symbol and choose Quit. Alerts can only reach you while the app runs, so you may want to turn on Start at login in Settings.

## Build

Needs macOS 14 or later, Xcode 16 or later, and [novrin-kit](https://github.com/efunnuga-bamidele/novrin-kit) in the folder next to the one of Novrin Home.

```bash
cd macos
swift test
../../novrin-kit/scripts/package-app.sh .
```

The app and the disk image are then in `dist`.

For trying things out, in a debug build only:

| Setting | Does |
|---|---|
| `NOVRIN_DATA=<folder>` | keeps the list of servers there, and keys only until you quit |
| `NOVRIN_DEMO=../fixtures` | shows example numbers without a server; `NOVRIN_DEMO_STATE` and `NOVRIN_DEMO_ASK` pick a state or a question |
| `NOVRIN_SNAPSHOT=<file.png>` | draws the window into a file and quits; with `NOVRIN_PANEL=1` the panel of the menu bar |
| `NOVRIN_SELFTEST=<empty folder>` | drives the app against a pretend server, and ends with code 0 when all was right |
