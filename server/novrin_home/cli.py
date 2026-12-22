"""The commands of novrin-home-server."""

import argparse
import json
import os
import signal
import socket
import sys
import threading
import time

from . import __version__, config, pairing, programs, store
from .alerts import Alerts
from .monitor import Monitor, measure_once
from .server import Server, web_files


def web_folder():
    here = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    for path in (os.path.join(here, "../web"), os.path.join(here, "../../share/novrin-home/web"),
                 "/usr/share/novrin-home/web"):
        if os.path.isfile(os.path.join(path, "index.html")):
            return os.path.realpath(path)
    return None


def run(settings, args):
    folder = store.Folder(store.default_folder())
    certificate = store.certificate(folder)
    devices = store.Devices(folder)
    devices.all()   # a broken file must stop the start, not every request
    monitor = Monitor(settings, Alerts(folder), store.History(folder))
    files = web_files(web_folder())
    try:
        server = Server(monitor, devices, folder, certificate, files)
    except OSError as error:
        raise store.StateError("Port %d cannot be used: %s." % (settings.port, error.strerror))
    monitor.start()

    def stop(*_):
        threading.Thread(target=server.shutdown).start()   # must not run in the thread that serves

    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGINT, stop)
    print("Novrin Home %s answers on port %d. Fingerprint of the certificate: %s"
          % (__version__, server.server_address[1], certificate[1]), flush=True)
    if not files:
        print("The web page was not found. The apps work without it.", flush=True)
    server.serve_forever()
    monitor.stopping.set()
    server.server_close()
    devices.save()


def own_address():
    """The address this computer uses at home. Connecting a UDP socket sends nothing."""
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        try:
            s.connect(("192.0.2.1", 9))
            return s.getsockname()[0]
        except OSError:
            return None


def pair(settings, args):
    folder = store.Folder(store.default_folder())
    fingerprint = store.certificate(folder)[1]
    host = args.host or own_address()
    if not host:
        raise store.StateError("The address of this computer was not found. Give it: pair --host 192.168.1.10")
    code = pairing.new_code(folder, time.time())
    link = pairing.link(host, settings.port, fingerprint, code)
    print("Code:     %s-%s\nAddress:  %s   Port: %d\nLink:     %s\n"
          % (code[:5], code[5:], host.strip("[]"), settings.port, link))
    picture = programs.run(["qrencode", "-t", "ansiutf8"], 10, text_in=link)   # not as an argument: others see those
    if picture:
        print(picture)
    print("The code works once, for the next 10 minutes. Over the VPN, use the address the server has there (--host).")
    try:
        socket.create_connection((settings.bind.strip("[]") or "127.0.0.1", settings.port), 2).close()
    except OSError:
        print("The server does not seem to be running. Start it before you use the code.")


def devices(settings, args):
    found = store.Devices(store.Folder(store.default_folder())).all()
    for d in found:
        print("%s  %s  last seen %s" % (d["id"], d["name"], time.strftime("%Y-%m-%d %H:%M", time.localtime(d["last_seen"]))))
    if not found:
        print("No app is paired yet. Start with: novrin-home-server pair")


def forget(settings, args):
    if not store.Devices(store.Folder(store.default_folder())).remove(args.id):
        raise store.StateError("There is no app with this id. See: novrin-home-server devices")
    print("Forgotten. This app has no access any more.")


def check(settings, args):
    print(json.dumps(measure_once(settings), indent=2, ensure_ascii=False))


def main(argv=None):
    parser = argparse.ArgumentParser(prog="novrin-home-server", description="Shows how this computer is doing to your "
                                     "own devices, at home and over the VPN.")
    parser.add_argument("--version", action="version", version="novrin-home-server " + __version__)
    parser.add_argument("--config", metavar="FILE", help="settings file (default: %s)" % config.PATH)
    commands = parser.add_subparsers(dest="command", metavar="COMMAND", required=True)
    commands.add_parser("run", help="start the server").set_defaults(do=run)
    command = commands.add_parser("pair", help="make a code that lets one app in")
    command.add_argument("--host", help="address or name for the link, for example the VPN address")
    command.set_defaults(do=pair)
    commands.add_parser("devices", help="list the paired apps").set_defaults(do=devices)
    command = commands.add_parser("forget", help="take the access away from one app")
    command.add_argument("id")
    command.set_defaults(do=forget)
    commands.add_parser("check", help="measure once and print it, without the server").set_defaults(do=check)
    args = parser.parse_args(argv)
    os.umask(0o077)
    try:
        args.do(config.load(args.config), args)
    except (config.ConfigError, store.StateError) as error:
        print(error, file=sys.stderr)
        return 1
    except PermissionError as error:
        print("Not allowed: %s. Try it with sudo." % error.filename, file=sys.stderr)
        return 1
    return 0
