"""Android boxes and TVs with network debugging on. Uses the `adb` program."""
import json
import pathlib
import re
import shlex
import struct
import subprocess
import time

from .base import Driver, NeedsPairing, TvError

KEYS = {k: v["android"] for k, v in json.loads(
    (pathlib.Path(__file__).parents[2] / "spec" / "keys.json").read_text("utf-8"))["keys"].items()}


def run(*a, timeout=20, data=None):
    try:
        return subprocess.run(["adb", *a], input=data, capture_output=True, timeout=timeout)
    except FileNotFoundError:
        raise TvError("adb is missing. Install Android platform-tools first.") from None
    except subprocess.TimeoutExpired:
        raise OSError("The TV did not answer in time") from None


class Adb(Driver):
    port = 5555

    @property
    def serial(self):
        return f"{self.host}:{self.port}"

    @property
    def pointer(self):
        return bool(self.wifi.get("pointer_input"))

    def pair(self, ask):
        ask("The TV may ask to allow debugging. Tick Always allow and choose OK. Press Enter here first.")
        for _ in range(30):
            try:
                self.open()
                return
            except NeedsPairing:
                time.sleep(2)
        raise NeedsPairing("Nobody allowed debugging on the TV in time")

    def open(self):
        run("connect", self.serial)
        state = (run("-s", self.serial, "get-state").stdout + run("-s", self.serial, "get-state").stderr).decode()
        if "unauthorized" in state:
            raise NeedsPairing("Allow debugging on the TV")
        if "device" not in state or "not found" in state:
            raise OSError("The TV does not answer. Check that network debugging is on.")
        self.mouse = None
        name = self.wifi.get("pointer_input")
        if name:
            self.mouse = find_pointer(self.shell("cat /proc/bus/input/devices"), name)

    def shell(self, cmd):
        return run("-s", self.serial, "shell", cmd).stdout.decode("utf-8", "replace")

    def _events(self, node, *ev):
        # struct input_event is 24 bytes on a 64-bit kernel ABI and 16 on a 32-bit one
        if not hasattr(self, "wide"):
            self.wide = "64" in self.shell("getprop ro.product.cpu.abi")
        fmt = "<qqHHi" if self.wide else "<iiHHi"
        data = b"".join(struct.pack(fmt, 0, 0, *e) for e in ev)
        run("-s", self.serial, "exec-in", f"cat > {node}", data=data)

    def press(self, key, hold=0.0):
        code, node = (self.wifi.get("scancodes") or {}).get(key), self.wifi.get("key_input")
        if code and node:
            self._events(node, (1, code, 1), (0, 0, 0))
            time.sleep(hold)
            self._events(node, (1, code, 0), (0, 0, 0))
        else:
            self.shell(f"input keyevent {'--longpress ' if hold else ''}{KEYS[key]}")

    def _need_mouse(self):
        if not self.mouse:
            raise TvError("This TV has no input device that can move a pointer")
        return self.mouse

    def move(self, dx, dy):
        self._events(self._need_mouse(), (2, 0, dx), (2, 1, dy), (0, 0, 0))

    def click(self):
        self._events(self._need_mouse(), (1, 272, 1), (0, 0, 0), (1, 272, 0), (0, 0, 0))

    def text(self, s):
        self.shell("input text " + shlex.quote(s.replace(" ", "%s")))

    def apps(self):
        out = self.shell("cmd package query-activities --brief -a android.intent.action.MAIN "
                         "-c android.intent.category.LEANBACK_LAUNCHER")
        return [(c, c.split("/")[0]) for c in re.findall(r"^\s*([\w.]+/[\w.$]+)\s*$", out, re.M)]

    def launch(self, app):
        self.shell("am start -n " + shlex.quote(app))


def find_pointer(devices, name):
    """Event node of the first input device with this name that reports X and Y movement."""
    for block in re.split(r"\n\s*\n", devices.replace("\r", "")):
        rel = re.search(r"^B: REL=(.*)$", block, re.M)
        node = re.search(r"^H: Handlers=.*\b(event\d+)\b", block, re.M)
        n = re.search(r'^N: Name="(.*)"$', block, re.M)
        if rel and node and n and name in n[1] and int(rel[1].split()[-1], 16) & 3 == 3:
            return "/dev/input/" + node[1]
    return None
