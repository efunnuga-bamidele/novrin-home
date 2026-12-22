# Known small faults

Found in the last review of the Android app (22 December 2026). None of them stops a release.

- A server that is forgotten while it is being paired again comes back when that pairing ends (`HomeModel.pair`).
- A screen that is rebuilt during a pairing, for example by a change of language, does not show that the pairing goes on (`Questions.kt`, `AddServer.kt`).
- A pairing that fails after its screen is gone is not reported (`HomeModel.pair`).
- Two apps removed quickly one after the other: the second can show again until the next look (`HomeModel.removeDevice`).
- The notification of an alert that opened again can stay after the alert was seen in the app (`HomeModel.markSeen`).
- On a full disk, a failed "Pair again" can cost the old pairing (`ServerStore`).

Also known: the server keeps `alerts.json` only in memory while its disk is full.
