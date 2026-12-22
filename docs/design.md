# Novrin Home: design

A dashboard for the home server: uptime, disks, temperatures, VPN devices, backups and alerts.
One small server program measures; every app only shows what it says.

| Part | Folder | Made with |
|---|---|---|
| Server | `server/` | Python 3.9+, standard library only, plus the `openssl` program once for the certificate. Linux first, Mac too |
| Web page | `web/` | plain HTML, CSS and JS, no build step, no outside requests. Served by the server; also the inside of the desktop app |
| Windows and Linux app | `desktop/` | Electron, showing `web/` |
| Mac app | `macos/` | Swift and SwiftUI with `../novrin-kit` |
| Android app | `android/` | Kotlin and Jetpack Compose |

The server only reads. No request can change the computer, run a command or read a file. It refuses callers that are not on
the home network or the VPN (allowed: loopback, 10/8, 172.16/12, 192.168/16, 169.254/16, 100.64/10, fc00::/7, fe80::/10).

## Security

- HTTPS only, port 8686. The certificate is made on first start (EC P-256, `openssl`), kept 0600 with its key.
  Its **fingerprint** is the lower-case hex SHA-256 of the DER certificate. Apps accept exactly that certificate and nothing else;
  names, dates and authorities are not looked at. A changed certificate is an error ("This is not the server you paired with"),
  never a question with a Continue button.
- Pairing: `novrin-home-server pair` prints a **code** and a link (and a QR code when `qrencode` is there). The code is 10
  characters of `0123456789ABCDEFGHJKMNPQRSTVWXYZ` (shown as `ABCDE-FGHJK`), lives 10 minutes, works once, and dies after 5 wrong tries.
  Apps ignore case, spaces and dashes, and read O as 0 and I and L as 1.
- Link: `novrinhome://pair?h=<host>&p=<port>&f=<fingerprint>&c=<code>`. IPv6 hosts stand without brackets.
- With the link the app knows the fingerprint before it connects. With only an address and a code it takes the fingerprint it
  sees and proves both sides know the code (below), so a stranger in the middle cannot pair.
- After pairing every app has its own token (32 random bytes, base64url without padding). The server keeps only its SHA-256.
  Apps keep the token in the system's safe place: Keychain (Mac), Keystore-encrypted (Android), `safeStorage` (Electron).
- Tokens, codes and keys never go into a log, a URL (except the pairing link) or an error text.

## API

JSON, UTF-8. Times are whole seconds since 1970, sizes are bytes, percentages 0 to 100, temperatures °C. A value the server
cannot find is `null`, never 0 and never left out; lists may be empty. Apps ignore fields they do not know.
Errors: `{"error": {"code": "...", "message": "plain words"}}` with 400, 401 (`unauthorized`), 403 (`not_home_network`, `wrong_code`, `code_expired`), 404, 413, 429 (`too_many_tries`), 500.
All but the two pairing calls need `Authorization: Bearer <token>` or the web cookie.

| Call | Does |
|---|---|
| `GET /api/v1/hello` | no token: `{"app":"novrin-home","api":1}` and nothing else about the server |
| `POST /api/v1/pair` | `{"name":"My phone","proof":"<hex>"}` gives `{"token","device_id","server_name","proof"}` |
| `POST /api/v1/login` | browser only: `{"name":"...","code":"..."}` sets the cookie `novrin_home` (HttpOnly, Secure, SameSite=Strict, Path=/, one year) and gives `{"device_id","server_name"}` |
| `POST /api/v1/logout` | this device forgets itself: its token stops working |
| `GET /api/v1/status` | everything, see `fixtures/status.json` |
| `GET /api/v1/history?hours=24` | 1 to 720 hours, at most 300 points, see `fixtures/history.json` |
| `GET /api/v1/alerts` | newest first: the last 200, and older ones that are still open, see `fixtures/alerts.json` |
| `POST /api/v1/alerts/seen` | `{"up_to": <alert id>}` marks these as seen, for this device only |
| `GET /api/v1/devices` | the paired apps: `{"devices":[{"id","name","added","last_seen","this_one"}]}` |
| `POST /api/v1/devices/remove` | `{"id":"..."}` |

Proofs, HMAC-SHA256 as lower-case hex, key = the 10 characters of the code in capitals:
- app to server: message `novrin-home-pair-v1|<fingerprint the app sees>|<name>`
- server to app: message `novrin-home-server-v1|<fingerprint>|<token>`. The app checks it and keeps nothing when it is wrong.

`POST` needs `Content-Type: application/json` and, with the cookie, an `Origin` that equals the server's own address. Bodies over 16 KB: 413.

## What the numbers mean

`level` is `ok`, `warning`, `critical` or `unknown` (could not be measured). `status.level` is the worst of the parts, where
`unknown` counts as `ok`; only until the first full round of measuring is done it is `unknown` instead of `ok`. `time` is when the
quick numbers were measured. The server decides the levels; apps never do their own arithmetic on them.

- Disk: warning from 85 % used, critical from 95 %. Temperature: warning from the sensor's own high mark or 80 °C, critical from its critical mark or 95 °C.
- Backup: warning after `max_age` without a good one, critical after twice that. A target that is set up and never ran: warning.
- Memory: warning from 90 %, critical from 97 %. Service that should run and does not: critical, also when it is still or again starting after 5 minutes. Website that does not answer: critical after 2 tries.
- An **alert** is made when a part goes to warning or critical for two measurements in a row (services and backups at once), and gets `ended` when it is good again.
  A part that hangs around the border does not make a new alert within 30 minutes: the old one opens again.
- An empty list means that there is none. What could not be asked has rows instead: a service with `running: null`, a backup with
  `level: "unknown"` (its `detail` says why), a VPN device with `online: null` and `last_seen: null`. When even the names are not
  known, one row stands for all of them ("3 devices", "Apps of Novrin Server").

## What every app shows

1. **Overview**: server name, one sentence ("Everything is fine", "2 things need attention"), uptime, processor, memory, temperature, network, and one card each for disks, backups and VPN devices.
2. **Disks, Temperatures, Services, VPN devices, Backups** in full, with a 24-hour graph for processor, memory, temperature and network.
3. **Alerts**, open ones first, and a system notification for each new one (Mac, Windows, Linux: checked every 30 s while the app runs in the menu bar or tray; Android: about every 15 minutes, the shortest Android allows; the web page: only a number in the title).
4. **Pairing**: link or QR code or address and code; several servers; forget a server. `novrinhome:` links open the app.
5. States that are never mixed up: loading, never reached, was reached but not now ("Not reached since 14:02", with the old numbers greyed), token refused ("Pair again"), another certificate, and a value that is unknown ("Not known", not 0).

Look: the Novrin family (see `../novrin-kit`: dark gradient backdrop, side list with emblems, glass cards, one round button). Home's palette is teal:
main `#2AA195`, deep `#14616B`, dark `#072A35`, bright `#9FFFF0`. State is always shown with a word or symbol too, never with colour alone.
Plain words: no "node", "daemon", "endpoint". Screen readers can use everything; text stays readable at large sizes.

## Later, not now

Windows as the server, SMART health, push through ntfy, starting and stopping apps.
