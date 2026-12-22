import os
import stat
import subprocess
import sys

from helpers import SERVER, Case, store
from novrin_home import __version__
from novrin_home.alerts import Alerts


class AlertRules(Case):
    def setUp(self):
        super().setUp()
        self.folder = store.Folder(os.path.join(self.temp, "state"))
        self.alerts = Alerts(self.folder)

    def disk(self, level, now, complete=("disk",)):
        self.alerts.update({"disks": [{"id": "/m", "name": "Media", "percent": 88.0, "free": 480 * 10 ** 9,
                                       "level": level}]}, complete, now)
        return [(a["id"], a["level"], a["ended"]) for a in self.alerts.list(0)]

    def test_two_in_a_row(self):
        self.assertEqual(self.disk("warning", 1000), [])
        self.assertEqual(self.disk("ok", 1015), [])
        self.assertEqual(self.disk("warning", 1030), [])
        self.assertEqual(self.disk("warning", 1045), [(1, "warning", None)])
        alert = self.alerts.list(0)[0]
        self.assertEqual((alert["title"], alert["message"], alert["started"]),
                         ("Media is almost full", "88 % is used. 480 GB is free.", 1045))
        self.assertEqual(self.disk("unknown", 1060), [(1, "warning", None)])
        self.assertEqual(self.disk("ok", 1075), [(1, "warning", 1075)])

    def test_border_opens_the_old_one_for_30_minutes(self):
        for t in (0, 1):
            self.disk("warning", t)
        self.disk("ok", 100)
        self.disk("warning", 1800)
        self.assertEqual(self.disk("warning", 1899), [(1, "warning", None)])
        self.disk("ok", 2000)
        self.disk("warning", 3799)
        self.assertEqual(self.disk("warning", 3800), [(2, "warning", None), (1, "warning", 2000)])

    def test_worse_is_a_new_alert_once(self):
        for t, level in enumerate(["warning", "warning", "critical", "critical"]):
            result = self.disk(level, t)
        self.assertEqual(result, [(2, "critical", None), (1, "warning", 3)])
        for t, level in enumerate(["warning", "critical", "critical"]):
            result = self.disk(level, 10 + t)
        self.assertEqual(result, [(2, "critical", None), (1, "warning", 3)])

    def test_services_at_once_and_restart(self):
        def service(level, now):
            self.alerts.update({"services": [{"id": "immich", "name": "Immich", "kind": "app", "detail": None,
                                              "level": level}]}, ("service",), now)
            return [(a["id"], a["ended"]) for a in self.alerts.list(0)]
        self.assertEqual(service("critical", 5), [(1, None)])
        self.alerts = Alerts(self.folder)
        self.assertEqual(service("critical", 6), [(1, None)])
        self.assertEqual(self.alerts.counts(0), {"open": 1, "unseen": 1, "latest_id": 1})
        self.assertEqual(self.alerts.seen_for_new_device(), 0)
        self.assertEqual(service("ok", 7), [(1, 7)])
        self.assertEqual(self.alerts.seen_for_new_device(), 1)

    def test_gone_part_ends_only_when_measured(self):
        for t in (0, 1):
            self.disk("critical", t)
        self.alerts.update({"disks": []}, (), 2)
        self.assertEqual(self.alerts.counts(0)["open"], 1)
        self.alerts.update({"disks": []}, ("disk",), 3)
        self.assertEqual(self.alerts.counts(0)["open"], 0)


    def test_numbers_go_on_when_the_file_was_deleted(self):
        devices = store.Devices(self.folder)
        device_id, _ = devices.add("Phone", 0)
        devices.mark_seen(device_id, 40)
        self.alerts = Alerts(self.folder)
        self.assertEqual((self.alerts.latest_id(), self.alerts.seen_for_new_device()), (40, 40))
        for t in (0, 1):
            self.disk("critical", t)
        self.assertEqual([(a["id"], a["seen"]) for a in self.alerts.list(40)], [(41, False)])
        self.assertEqual(self.alerts.counts(40), {"open": 1, "unseen": 1, "latest_id": 41})

    def test_old_open_alerts_are_always_listed(self):
        def service(name, level, now):
            self.alerts.update({"services": [{"id": name, "name": name, "kind": "app", "detail": None, "level": level}]}, (), now)
        service("old", "critical", 0)
        for n in range(210):
            service("s%d" % n, "critical", n)
            service("s%d" % n, "ok", n)
        found = self.alerts.list(0)
        self.assertEqual((len(found), found[-1]["source"], found[-1]["ended"]), (201, "old", None))
        self.assertEqual(sum(a["ended"] is None for a in found), self.alerts.counts(0)["open"])


class HistoryAndFiles(Case):
    def test_thinning_gaps_and_age(self):
        history = store.History(store.Folder(self.temp))
        now = 1766412000
        self.assertEqual(history.read(24, now), {"hours": 24, "step_seconds": 300, "points": []})
        history.add(now - 31 * 86400, {"cpu": 1})
        for minute in range(0, 720 * 60, 7):
            history.add(now - minute * 60, {"cpu": 10.04, "memory": 20, "received_per_second": 5.7})
        self.assertEqual(history.db.execute("SELECT count(*) FROM points WHERE cpu = 1").fetchone(), (0,))
        for hours, step in ((1, 60), (24, 300), (720, 8640)):
            answer = history.read(hours, now)
            times = [p["time"] for p in answer["points"]]
            self.assertEqual(answer["step_seconds"], step)
            self.assertLessEqual(len(times), 300)
            self.assertEqual({b - a for a, b in zip(times, times[1:])}, {step})
        self.assertEqual(answer["points"][-1], {"cpu": 10.0, "memory": 20.0, "temperature": None,
                                                "received_per_second": 5, "sent_per_second": None, "time": times[-1]})
        self.assertIn(None, [p["cpu"] for p in history.read(1, now)["points"]])   # a gap is null, not left out

    def test_rights_and_broken_files(self):
        folder = store.Folder(os.path.join(self.temp, "s"))
        with open(folder.file("history.db"), "w") as file:
            file.write("this is no database, but long enough to be noticed" * 50)
        store.History(folder).add(60, {})
        store.certificate(folder)
        store.Devices(folder).add("x", 0)
        self.assertEqual(stat.S_IMODE(os.stat(folder.path).st_mode), 0o700)
        for name in ("server.pem", "devices.json", "history.db", "lock"):
            self.assertEqual(stat.S_IMODE(os.stat(folder.file(name)).st_mode), 0o600, name)
        folder.write("devices.json", b"{ broken")
        with self.assertRaises(store.StateError):
            store.Devices(folder).add("y", 0)

    def test_version_and_install(self):
        with open(os.path.join(SERVER, "..", "VERSION")) as file:
            self.assertEqual(file.read().strip(), __version__)
        os.makedirs(self.temp + "/etc/novrin-home")
        with open(self.temp + "/etc/novrin-home/config.json", "w") as file:
            file.write("mine")
        subprocess.run(["bash", SERVER + "/install.sh"], check=True, env=dict(os.environ, DESTDIR=self.temp),
                       stdout=subprocess.DEVNULL)
        program = self.temp + "/usr/local/bin/novrin-home-server"
        output = subprocess.run([sys.executable, program, "--version"], check=True, stdout=subprocess.PIPE).stdout
        self.assertIn(__version__, output.decode())
        with open(self.temp + "/etc/novrin-home/config.json") as file:
            self.assertEqual(file.read(), "mine")
        with open(self.temp + "/etc/systemd/system/novrin-home-server.service") as file:
            text = file.read()
        self.assertIn("ExecStart=/usr/local/bin/novrin-home-server run\n", text)
        self.assertEqual([line for line in text.splitlines() if line.startswith(("PrivateDevices", "Device"))],
                         ["DevicePolicy=closed", "DeviceAllow=/dev/zfs rw"])   # the pool sizes, and no disk
