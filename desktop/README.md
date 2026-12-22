# Novrin Home for Windows and Linux

Shows how your home server is doing, and tells you when something needs attention. It shows the same page as the server
itself (`../web`), but keeps the key to the server in a safe place and can watch several servers.

## Using it

1. On the server, type `novrin-home-server pair`. It shows a link and a code.
2. In the app, type the server's address and the code, or paste the link. A click on the link opens the app too, and the app asks first.
3. Closing the window leaves the app running next to the clock. It looks for new alerts every 30 seconds. **Paired apps** has
   the switch for starting with the computer, and the button for quitting.

Good to know:

- The app talks only to the server you paired with. If another computer answers at that address, nothing is sent to it and the
  app says so. If you set up the server again yourself, forget it in the app and pair again.
- On Linux the key needs GNOME Keyring or KWallet. Without one the app still works, but only until you quit it: it remembers the
  address and never writes the key down. Then you pair again.
- Some Linux desktops show no icons next to the clock. Open the app again to see its window.
- The installer is not signed, so Windows warns about it the first time.

## Working on it

Needs Node 22 or newer and `openssl` (for the tests).

| Command | Does |
|---|---|
| `npm install` | gets Electron and the packager |
| `npm start` | opens the app |
| `npm test` | all tests; they talk only to this computer |
| `npm run try -- <folder>` | runs the whole app hidden against a pretended server and saves pictures |
| `npm run look -- <folder>` | pictures of the page alone |
| `npm run dist:win` | the Windows installer, in `dist/` |
| `npm run dist:appimage` | the Linux AppImage, in `dist/` |
| `npm run dist:linux` | AppImage and rpm; needs `rpmbuild` (package `rpm-build` on Fedora, `rpm` on Ubuntu) |

If `npm start` says that Electron is not installed properly: some newer versions of Node unpack it wrongly. Unpack the zip from
Electron's download folder into `node_modules/electron/dist` yourself, and write the path of the program in there into
`node_modules/electron/path.txt`. The packager fetches its own copies and does not need this.

## Where things are

| File | Does |
|---|---|
| `src/app.js` | window, tray, links from outside, notifications |
| `src/client.js` | every call to a server; compares the certificate before anything is sent |
| `src/pairing.js` | links, addresses, codes and proofs |
| `src/bridge.js` | what the page may ask for, and the checks |
| `src/store.js` | the paired servers and their encrypted keys |
| `src/alerts.js` | which alerts are new |
| `src/start.js` | starting with the computer, and `novrinhome:` links |
