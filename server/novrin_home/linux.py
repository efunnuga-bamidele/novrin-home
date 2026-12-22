"""Reading the numbers of a Linux computer from /proc and /sys. None means: could not be found out."""

import os
import re
from collections import Counter, namedtuple

from . import programs

REAL_FILESYSTEMS = {"ext2", "ext3", "ext4", "xfs", "btrfs", "f2fs", "zfs", "bcachefs", "jfs", "reiserfs", "vfat",
                    "exfat", "ntfs", "ntfs3", "fuseblk", "hfsplus", "apfs"}
SYSTEM_PATHS = ("/", "/sysroot", "/etc", "/var")   # image-based systems have a made-up "/"; the disk is under these
HIDDEN_PATHS = ("/boot/efi", "/efi")
PROCESSOR_CHIPS = ("k10temp", "zenpower", "coretemp", "cpu_thermal", "soc_thermal")
UNRELIABLE_CHIPS = re.compile(r"(nct|it8|f71|w83|asus|gigabyte)")   # mainboard chips with sockets that measure nothing
CHIP_NAMES = {"amdgpu": "Graphics", "nouveau": "Graphics", "xe": "Graphics", "i915": "Graphics", "acpitz": "Mainboard",
              "iwlwifi_1": "Wi-Fi", "spd5118": "Memory", "jc42": "Memory"}
Mount = namedtuple("Mount", "device root path filesystem source")


def root(path):
    """NOVRIN_HOME_ROOT puts a folder with recorded files in place of / (used by the tests)."""
    return os.environ.get("NOVRIN_HOME_ROOT", "") + path


def read(path):
    try:
        with open(root(path), encoding="utf-8", errors="replace") as file:
            return file.read()
    except OSError:
        return None


def number(text, scale=1.0):
    try:
        return float(text) / scale
    except (TypeError, ValueError):
        return None


def pretty(name):
    text = re.sub(r"[-_]+", " ", name).strip()
    return text[:1].upper() + text[1:] if text else name


def basics():
    release = dict(re.findall(r'^([A-Z_]+)="?([^"\n]*)"?$', read("/etc/os-release") or "", re.M))
    name = " ".join(x for x in (release.get("NAME"), release.get("VERSION_ID")) if x) or "Linux"
    kernel = re.match(r"\d+\.\d+", read("/proc/sys/kernel/osrelease") or "")
    info = read("/proc/cpuinfo") or ""
    model = re.search(r"^model name\s*:\s*(.+)$", info, re.M)
    board = (read("/proc/device-tree/model") or "").strip("\0\n ")
    booted = re.search(r"^btime (\d+)$", read("/proc/stat") or "", re.M)
    uptime = number((read("/proc/uptime") or "").split(" ")[0])
    return {"os": name + (" (Linux %s)" % kernel.group() if kernel else ""),
            "cores": len(re.findall(r"^processor\s*:", info, re.M)) or None,
            "model": model.group(1).strip() if model else board or None,
            "booted": int(booted.group(1)) if booted else None,
            "uptime_seconds": None if uptime is None else int(uptime)}


def load():
    values = [number(x) for x in (read("/proc/loadavg") or "").split()[:3]]
    return values if len(values) == 3 and None not in values else None


def cpu_ticks():
    """(busy, all) since the start. Guest time is already inside user time, so only the first 8 numbers count."""
    match = re.match(r"cpu +([\d ]+)", read("/proc/stat") or "")
    ticks = [int(x) for x in match.group(1).split()[:8]] if match else []
    return (sum(ticks) - ticks[3] - ticks[4], sum(ticks)) if len(ticks) >= 5 else None


def memory():
    """(total, used, swap total, swap used) in bytes."""
    kb = {k: int(v) * 1024 for k, v in re.findall(r"^(\w+):\s+(\d+) kB$", read("/proc/meminfo") or "", re.M)}

    def used(total, free):
        return kb[total] - kb[free] if total in kb and free in kb else None

    return kb.get("MemTotal"), used("MemTotal", "MemAvailable"), kb.get("SwapTotal"), used("SwapTotal", "SwapFree")


def network():
    """(interface with the way out, bytes received, bytes sent)."""
    routes = []
    for line in (read("/proc/net/route") or "").splitlines()[1:]:
        f = line.split()
        if len(f) > 7 and f[1] == f[7] == "00000000":
            routes.append((int(f[6]), f[0]))
    for line in ([] if routes else (read("/proc/net/ipv6_route") or "").splitlines()):
        f = line.split()
        if len(f) == 10 and f[0] == "0" * 32 and f[1] == "00" and f[9] != "lo":
            routes.append((int(f[5], 16), f[9]))
    if not routes:
        return None, None, None
    name = min(routes)[1]
    line = re.search(r"^\s*%s:(.*)$" % re.escape(name), read("/proc/net/dev") or "", re.M)
    f = line.group(1).split() if line else []
    return (name, int(f[0]), int(f[8])) if len(f) >= 9 else (name, None, None)


def mounts():
    """The real filesystems as mounted now, or None. A later mount on the same path hides the earlier one."""
    text = read("/proc/self/mountinfo")
    if text is None:
        return None
    found = {}
    for line in text.splitlines():
        left, _, right = line.partition(" - ")
        f, r = left.split(" "), right.split(" ")
        if len(f) >= 6 and len(r) >= 2:
            where, path = (re.sub(r"\\(\d{3})", lambda m: chr(int(m.group(1), 8)), x) for x in (f[3], f[4]))
            found[path] = Mount(f[2], where, path, r[0], r[1])
    return [m for m in found.values() if m.filesystem in REAL_FILESYSTEMS]


def disks():
    """One entry per real disk space: subvolumes, bind mounts and datasets of one pool count once."""
    all_mounts = mounts()
    if all_mounts is None:
        return None
    groups = {}
    for m in all_mounts:
        if m.path not in HIDDEN_PATHS:
            key = {"btrfs": m.source, "zfs": m.source.split("/")[0]}.get(m.filesystem, m.device)
            groups.setdefault(key, []).append(m)
    system = next((k for p in SYSTEM_PATHS for k, g in groups.items() if any(m.path == p for m in g)), None)
    result = []
    for key, group in groups.items():
        best = min(group, key=lambda m: (m.root != "/", len(m.path), m.path))
        if key == system:
            best = min((m for m in group if m.path in SYSTEM_PATHS), key=lambda m: SYSTEM_PATHS.index(m.path))
        path = "/" if key == system else best.path
        result.append({"id": path, "path": path, "filesystem": best.filesystem, "measure": best.path,
                       "name": "System" if key == system else pretty(os.path.basename(path)),
                       "all_paths": [m.path for m in group], "pool": key if best.filesystem == "zfs" else None})
    return sorted(result, key=lambda d: (d["path"] != "/", d["path"]))


def space(disk):
    """(total, used, free) in bytes; free is what normal users can still fill, as `df` shows it."""
    if disk["pool"]:   # statvfs only knows one dataset of the pool
        used, free = (programs.run(["zfs", "list", "-Hp", "-o", "used,available", disk["pool"]], 5) or "").split()
        return int(used) + int(free), int(used), int(free)
    s = os.statvfs(root(disk["measure"]))
    return s.f_blocks * s.f_frsize, (s.f_blocks - s.f_bfree) * s.f_frsize, s.f_bavail * s.f_frsize


def temperatures():
    """The processor first. Sensors that are known to show nonsense are left out."""
    base, chips = "/sys/class/hwmon", []
    try:
        folders = sorted(os.listdir(root(base)))
    except OSError:
        return []
    for folder in folders:
        path = "%s/%s" % (base, folder)
        chip = (read(path + "/name") or "").strip()
        if chip and not UNRELIABLE_CHIPS.match(chip):
            chips.append((path, chip, os.path.basename(os.path.realpath(root(path + "/device")))))
    count = Counter(chip for _, chip, _ in chips)
    system = next((m.source for m in mounts() or [] if m.path in SYSTEM_PATHS), "")
    found = []
    for path, chip, device in chips:
        name = "Processor" if chip in PROCESSOR_CHIPS else CHIP_NAMES.get(chip, pretty(chip))
        if chip in ("nvme", "drivetemp"):
            try:
                chip = device if chip == "nvme" else os.listdir(root(path + "/device/block"))[0]
            except (OSError, IndexError):
                pass
            name = "System disk" if system.startswith("/dev/" + chip) else "Disk " + chip
        elif count[chip] > 1:
            chip = "%s-%s" % (chip, device)   # hwmon numbers change between starts, this does not
        sensors = []
        for file in sorted(os.listdir(root(path))):
            match = re.fullmatch(r"(temp\d+)_input", file)
            if match:
                label = (read("%s/%s_label" % (path, match.group(1))) or match.group(1)).strip()
                sensors.append((match.group(1), label))
        # One number for each part is enough: the whole processor or disk, not every core or chip of it.
        main = [s for s in sensors if re.match(r"(Tctl|Package id|Composite|edge)", s[1])] or sensors[:1]
        for key, label in main:
            def value(kind, low, high):
                degrees = number(read("%s/%s_%s" % (path, key, kind)), 1000)
                return round(degrees, 1) if degrees is not None and low < degrees < high else None

            found.append({"id": "%s/%s" % (chip, label), "name": name if len(main) == 1 else "%s %s" % (name, label),
                          "celsius": value("input", -40, 150), "high": value("max", 20, 130),
                          "critical": value("crit", 20, 130)})
    return sorted(found, key=lambda t: not t["name"].startswith("Processor"))
