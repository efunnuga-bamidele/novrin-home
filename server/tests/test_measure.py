import json
import os
import subprocess
import time
import types
from unittest import mock

from helpers import SERVER, Case, config, fixture
from novrin_home import linux, measure, programs
from novrin_home.monitor import compose
from test_server import shape

G = 10 ** 9
MOUNTS = """22 1 0:30 / / ro,relatime - overlay composefs ro
23 22 0:35 /root /sysroot rw - btrfs /dev/nvme0n1p3 rw
24 22 0:35 /root/ostree/etc /etc rw - btrfs /dev/nvme0n1p3 rw
25 22 0:36 /var /var rw - btrfs /dev/nvme0n1p3 rw
26 25 0:37 /home /var/home rw - btrfs /dev/nvme0n1p3 rw
27 22 259:1 / /boot rw - ext4 /dev/nvme0n1p2 rw
28 27 259:0 / /boot/efi rw - vfat /dev/nvme0n1p1 rw
29 25 8:1 / /var/mnt/media rw shared:5 - ext4 /dev/sda1 rw
30 25 8:1 /films /srv rw - ext4 /dev/sda1 rw
31 25 8:17 / /var/mnt/my\\040disk rw - xfs /dev/sdb1 rw
32 25 8:33 / /var/mnt/hidden rw - xfs /dev/sdc1 rw
33 32 0:50 / /var/mnt/hidden rw - tmpfs tmpfs rw
34 25 0:60 / /tank rw - zfs tank rw
35 25 0:61 / /tank/data rw - zfs tank/data rw
36 22 0:22 / /proc rw - proc proc rw
"""
HW = "/sys/class/hwmon/"
FILES = {
    "/proc/uptime": "1052400.51 9000.0\n", "/proc/loadavg": "1.20 0.90 0.70 1/900 1234\n",
    "/proc/stat": "cpu  100 0 100 700 100 0 0 0 50 0\ncpu0 1 1 1 1\nbtime 1765359600\n",
    "/proc/meminfo": "MemTotal: 1000 kB\nMemFree: 10 kB\nMemAvailable: 80 kB\nSwapTotal: 500 kB\nSwapFree: 500 kB\n"
    .replace(": ", ":    "),
    "/proc/cpuinfo": "processor\t: 0\nmodel name\t: AMD Ryzen 7 7700\nprocessor\t: 1\nmodel name\t: AMD Ryzen 7 7700\n",
    "/proc/sys/kernel/osrelease": "6.18.3-200.fc45.x86_64\n",
    "/etc/os-release": 'NAME="Novrin"\nVERSION_ID=45\nPRETTY_NAME="Novrin 45 (Server)"\n',
    "/proc/net/route": "Iface\tDestination\tGateway\tFlags\tRefCnt\tUse\tMetric\tMask\tMTU\tWindow\tIRTT\n"
                       "wlan0\t00000000\t0101A8C0\t0003\t0\t0\t600\t00000000\t0\t0\t0\n"
                       "enp5s0\t00000000\t0101A8C0\t0003\t0\t0\t100\t00000000\t0\t0\t0\n",
    "/proc/net/dev": "Inter-|   Receive\n face |bytes\n    lo: 5 0 0 0 0 0 0 0 5 0 0 0 0 0 0 0\n"
                     "enp5s0: 1000 9 0 0 0 0 0 0 500 9 0 0 0 0 0 0\n",
    "/proc/self/mountinfo": MOUNTS,
    HW + "hwmon0/name": "acpitz\n", HW + "hwmon0/temp1_input": "27800\n",
    HW + "hwmon1/name": "nvme\n", HW + "hwmon1/temp1_input": "41000\n", HW + "hwmon1/temp1_label": "Composite\n",
    HW + "hwmon1/temp1_max": "65261850\n", HW + "hwmon1/temp1_crit": "84800\n",
    HW + "hwmon1/temp2_input": "60000\n", HW + "hwmon1/temp2_label": "Sensor 1\n",
    HW + "hwmon2/name": "k10temp\n", HW + "hwmon2/temp1_input": "81500\n", HW + "hwmon2/temp1_label": "Tctl\n",
    HW + "hwmon3/name": "nct6798\n", HW + "hwmon3/temp1_input": "127000\n",
}
SPACE = {"/sysroot": (1000 * G, 580 * G, 580 * G), "/boot": (G, G // 2, G // 2),
         "/var/mnt/media": (4000 * G, 480 * G, 480 * G), "/var/mnt/my disk": (100 * G, 6 * G, 1 * G)}


def statvfs(path):
    total, free, available = SPACE[path[len(os.environ["NOVRIN_HOME_ROOT"]):]]
    return types.SimpleNamespace(f_blocks=total, f_bfree=free, f_bavail=available, f_frsize=1)


class Linux(Case):
    def setUp(self):
        super().setUp()
        self.tree(FILES)
        os.makedirs(self.temp + "/root/sys/devices/nvme0")
        os.symlink("../../../devices/nvme0", self.temp + "/root/sys/class/hwmon/hwmon1/device")
        self.program("zfs", 'printf "60\\t40\\n"')
        for patch in (mock.patch.object(linux.os, "statvfs", statvfs), mock.patch.object(measure, "system", linux)):
            patch.start()
            self.addCleanup(patch.stop)

    def test_all_numbers(self):
        m = measure.Measurer(config.Config({"names": {"nvme0/Composite": "Fast disk"}}))
        m.fast()
        self.tree({"/proc/stat": "cpu  150 0 150 850 150 0 0 0 99 0\nbtime 1765359600\n",
                   "/proc/net/dev": "enp5s0: 1001000 9 0 0 0 0 0 0 400 9 0 0 0 0 0 0\n"})
        m.last_traffic = m.last_traffic[:3] + (time.monotonic() - 10,)
        fast, complete = m.fast()
        self.assertEqual(complete, {"memory", "temperature", "disk"})
        self.assertEqual((fast["os"], fast["uptime_seconds"], fast["booted"]), ("Novrin 45 (Linux 6.18)", 1052400, 1765359600))
        self.assertEqual(fast["cpu"], {"percent": 33.3, "cores": 2, "load": [1.2, 0.9, 0.7], "model": "AMD Ryzen 7 7700", "level": "ok"})
        self.assertEqual(fast["memory"], {"total": 1024000, "used": 942080, "percent": 92.0, "swap_total": 512000,
                                          "swap_used": 0, "level": "warning"})
        self.assertAlmostEqual(fast["network"]["received_per_second"], 100000, delta=500)
        self.assertIsNone(fast["network"]["sent_per_second"])   # the counter started again: not known, not negative
        self.assertEqual(fast["network"]["interface"], "enp5s0")
        self.assertEqual([(d["id"], d["name"], d["filesystem"], d["percent"], d["level"]) for d in fast["disks"]], [
            ("/", "System", "btrfs", 42.0, "ok"), ("/boot", "Boot", "ext4", 50.0, "ok"),
            ("/tank", "Tank", "zfs", 60.0, "ok"), ("/var/mnt/media", "Media", "ext4", 88.0, "warning"),
            ("/var/mnt/my disk", "My disk", "xfs", 98.9, "critical")])
        self.assertEqual([(t["id"], t["name"], t["celsius"], t["high"], t["critical"], t["level"])
                          for t in fast["temperatures"]], [
            ("k10temp/Tctl", "Processor", 81.5, None, None, "warning"),
            ("acpitz/temp1", "Mainboard", 27.8, None, None, "ok"),
            ("nvme0/Composite", "Fast disk", 41.0, None, 84.8, "ok")])

    def test_nothing_readable_is_null(self):
        self.set_env("NOVRIN_HOME_ROOT", self.temp + "/empty")
        m = measure.Measurer(config.Config())
        m.fast()
        fast, complete = m.fast()
        self.assertNotIn("disk", complete)
        status = dict(compose("x", fast, m.slow()[0]), alerts={"open": 0, "unseen": 0, "latest_id": 0})
        shape(self, fixture("status"), status)
        for value in (fast["cpu"]["percent"], fast["cpu"]["load"], fast["memory"]["used"], fast["uptime_seconds"],
                      fast["network"]["interface"]):
            self.assertIsNone(value)
        self.assertEqual((status["level"], fast["memory"]["level"]), ("ok", "unknown"))

    def test_dead_disk_does_not_block(self):
        with mock.patch.object(linux, "space", lambda d: time.sleep(3)), \
                mock.patch.object(measure, "bounded", lambda key, s, work: programs.bounded(key, 0.05, work)):
            disks = measure.Measurer(config.Config({"hide_disks": ["/boot"]})).fast()[0]["disks"]
        self.assertEqual({(d["total"], d["level"]) for d in disks}, {(None, "unknown")})
        self.assertNotIn("/boot", [d["id"] for d in disks])


GOOD = """case "$1 $2" in
"list --json") echo '[{"id":"immich","name":"Immich","on":true,"soon":false,"units":[{"name":"a","active":true}]},
 {"id":"jellyfin","name":"Jellyfin","on":true,"soon":false,"units":[{"name":"b","active":null}]},
 {"id":"cloud","name":"Cloud","on":true,"soon":false,"units":[{"name":"c","active":false},{"name":"d","active":true}]},
 {"id":"off","name":"Off","on":false,"units":[]},{"id":"later","name":"Later","on":true,"soon":true,"units":[]}]';;
"vpn status") printf 'enabled=yes\\nport=51820\\nendpoint=h:1\\ndevices=3\\npeer.phone.key=SECRET\\npeer.phone.handshake=%s\\npeer.my.tab.handshake=1000\\npeer.laptop.handshake=0\\n' $(date +%s);;
"overview --json") echo '{"backup":{"targets":["usb"],"last_ok":1000,"stale":true},"autoupdate":{"next_run":"Wed 04:00"}}';;
esac
"""


class Programs(Case):
    def slow(self, data=None):
        return measure.Measurer(config.Config(data)).slow()

    def test_good(self):
        self.program("novrin-server", GOOD)
        slow, complete = self.slow()
        self.assertEqual([(s["id"], s["running"], s["level"], s["detail"]) for s in slow["services"]], [
            ("immich", True, "ok", None), ("jellyfin", None, "unknown", "Not known"),
            ("cloud", False, "critical", "1 of 2 parts are not running")])
        self.assertEqual([(d["name"], d["online"], d["last_seen"] and d["last_seen"] > 1000) for d in slow["vpn"]["devices"]],
                         [("Phone", True, True), ("My.tab", False, False), ("Laptop", False, None)])
        self.assertNotIn("SECRET", json.dumps(slow))
        self.assertEqual((slow["backups"][0]["last_ok"], slow["backups"][0]["level"]), (1000, "critical"))
        self.assertEqual(slow["updates"], {"next_run": "Wed 04:00", "level": "ok"})
        self.assertEqual(complete, {"service", "backup"})

    def test_bad_answers_are_not_known(self):
        never = '{"backup":{"targets":["usb"],"last_ok":null},"autoupdate":null}'
        for script in ("echo null", "echo '{\"backup\":null}'", "echo '[[[ garbage'", "exit 3", "echo '[1,{\"on\":true}]'",
                       "echo '{\"backup\":{\"targets\":[\"usb\"],\"last_ok\":\"soon\"}}'", "yes"):
            with self.subTest(script):
                self.program("novrin-server", script)
                slow, _ = self.slow()
                self.assertEqual((slow["vpn"]["enabled"], slow["vpn"]["level"], slow["updates"]["level"]),
                                 (None, "unknown", "unknown"))
                self.assertEqual((slow["backups"][0]["last_ok"], slow["backups"][0]["level"]), (None, "unknown"))
        self.program("novrin-server", "echo '%s'" % never)
        self.assertEqual(self.slow()[0]["backups"][0]["level"], "warning")   # set up and never ran

    def test_the_helper_asks_for_the_server(self):
        """As a normal user novrin-server says less; the helper's answers count while they are fresh."""
        place = os.path.join(self.temp, "root", "run", "novrin-home-ask")
        os.makedirs(place)
        self.set_env("NOVRIN_HOME_ROOT", os.path.join(self.temp, "root"))
        self.program("novrin-server", GOOD)
        subprocess.run([os.path.join(SERVER, "novrin-home-ask"), place], check=True, env=dict(os.environ))
        self.assertEqual(sorted(os.listdir(place)), ["list", "overview", "vpn"])
        self.program("novrin-server", 'case "$1 $2" in "vpn status") echo enabled=yes; echo devices=3;; '
                     '"overview --json") echo \'{"backup":{"targets":null,"last_ok":%d,"stale":false}}\';; esac' % time.time())
        slow, _ = self.slow()
        self.assertEqual(([d["name"] for d in slow["vpn"]["devices"]], len(slow["services"]), slow["backups"][0]["targets"]),
                         (["Phone", "My.tab", "Laptop"], 3, ["usb"]))
        for name in os.listdir(place):
            os.utime(os.path.join(place, name), (time.time() - 600,) * 2)
        slow, _ = self.slow()
        self.assertEqual((slow["vpn"]["enabled"], slow["vpn"]["devices"]), (True, []))
        self.assertEqual((slow["backups"][0]["targets"], slow["backups"][0]["level"]), ([], "ok"))   # known without targets

    def test_known_apps_stay_when_the_answer_fails(self):
        self.program("novrin-server", GOOD)
        m = measure.Measurer(config.Config())
        m.slow()
        self.program("novrin-server", "exit 1")
        slow, complete = m.slow()
        self.assertEqual({(s["running"], s["level"]) for s in slow["services"]}, {(None, "unknown")})
        self.assertNotIn("service", complete)

    def test_hanging_program_is_stopped_with_its_helpers(self):
        self.program("hang", "sleep 30 &\necho $! > %s/helper\nsleep 30" % self.temp)
        started = time.monotonic()
        self.assertIsNone(programs.run(["hang"], 1))
        self.assertLess(time.monotonic() - started, 5)
        time.sleep(0.3)
        with open(self.temp + "/helper") as file, self.assertRaises(ProcessLookupError):
            os.kill(int(file.read()), 0)

    def test_services(self):
        self.program("systemctl", """printf 'LoadState=loaded\\nActiveState=active\\nSubState=running\\n
LoadState=loaded\\nActiveState=activating\\nSubState=auto-restart\\n\\nLoadState=not-found\\nActiveState=inactive\\n'""")
        data = {"services": ["smb.service", "loop", {"unit": "typo", "name": "Typo"}]}
        self.assertEqual([(s["id"], s["running"], s["level"]) for s in self.slow(data)[0]["services"]],
                         [("smb.service", True, "ok"), ("loop", False, "critical"), ("typo", False, "critical")])
        self.program("systemctl", "exit 1")
        self.assertEqual({s["level"] for s in self.slow(data)[0]["services"]}, {"unknown"})
        with self.assertRaises(config.ConfigError):
            config.Config({"services": ["--help"]})

    def test_website_is_down_after_two_tries(self):
        m = measure.Measurer(config.Config({"websites": [{"name": "My site", "url": "http://127.0.0.1:9/"}]}))
        self.assertEqual([m.slow()[0]["services"][0]["level"] for _ in range(2)], ["unknown", "critical"])

    def test_own_backups(self):
        path = os.path.join(self.temp, "b")
        data = {"backups": [{"name": "Photos", "path": path, "max_age_hours": 1}]}
        self.assertEqual(self.slow(data)[0]["backups"][0]["level"], "warning")
        os.makedirs(path + "/deep")
        open(path + "/deep/file", "w").close()
        now = int(time.time())
        for age, level in ((60, "ok"), (5000, "warning"), (8000, "critical")):
            os.utime(path + "/deep/file", (now - age, now - age))
            row = self.slow(data)[0]["backups"][0]
            self.assertEqual((row["last_ok"], row["level"], row["max_age"]), (now - age, level, 3600))
