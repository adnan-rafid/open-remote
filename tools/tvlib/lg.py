"""LG webOS TVs."""
import json
import time

from .base import Driver, NeedsPairing, TvError
from .ws import WebSocket

PERMISSIONS = ["LAUNCH", "CONTROL_AUDIO", "CONTROL_POWER", "CONTROL_INPUT_TEXT", "CONTROL_MOUSE_AND_KEYBOARD",
               "CONTROL_INPUT_JOYSTICK", "CONTROL_INPUT_MEDIA_PLAYBACK", "READ_INSTALLED_APPS", "READ_CURRENT_CHANNEL",
               "READ_RUNNING_APPS", "READ_POWER_STATE"]
BUTTONS = {"home": "HOME", "back": "BACK", "menu": "MENU", "settings": "QMENU", "info": "INFO", "exit": "EXIT",
           "up": "UP", "down": "DOWN", "left": "LEFT", "right": "RIGHT", "ok": "ENTER", "volume_up": "VOLUMEUP",
           "volume_down": "VOLUMEDOWN", "mute": "MUTE", "channel_up": "CHANNELUP", "channel_down": "CHANNELDOWN",
           "play": "PLAY", "pause": "PAUSE", "stop": "STOP", "rewind": "REWIND", "forward": "FASTFORWARD",
           "captions": "CC", "red": "RED", "green": "GREEN", "yellow": "YELLOW", "blue": "BLUE",
           **{str(n): str(n) for n in range(10)}}


class Lg(Driver):
    port = 3001
    pointer = True
    ws = inp = None
    n = 0
    playing = True

    def _connect(self, wait):
        tls = self.port != 3000 and not self.wifi.get("plain")
        ws = WebSocket(f"{'wss' if tls else 'ws'}://{self.host}:{self.port}/")
        payload = {"forcePairing": False, "pairingType": "PROMPT",
                   "manifest": {"manifestVersion": 1, "appVersion": "1.0", "permissions": PERMISSIONS}}
        if self.secrets.get("client-key"):
            payload["client-key"] = self.secrets.get("client-key")
        ws.send(json.dumps({"type": "register", "id": "register_0", "payload": payload}))
        end = time.time() + wait
        try:
            while True:
                m = json.loads(ws.recv(max(0.1, end - time.time())))
                if m.get("type") == "registered":
                    self.secrets.set("client-key", m["payload"]["client-key"])
                    break
                if m.get("type") == "error":
                    raise NeedsPairing("The TV refused this remote: " + str(m.get("error")))
        except TimeoutError:
            ws.close()
            raise NeedsPairing("Nobody accepted the request on the TV in time") from None
        except TvError:
            ws.close()
            raise
        self.ws = ws
        path = self.request("com.webos.service.networkinput/getPointerInputSocket")["socketPath"]
        self.inp = WebSocket(path)

    def pair(self, ask):
        ask("The TV will ask to allow this remote. Choose Yes on it. Press Enter here first.")
        self._connect(120)

    def open(self):
        self._connect(8)

    def close(self):
        for w in (self.inp, self.ws):
            if w:
                w.close()
        self.ws = self.inp = None

    def request(self, uri, payload=None, wait=6):
        self.n += 1
        rid = f"r{self.n}"
        self.ws.send(json.dumps({"id": rid, "type": "request", "uri": "ssap://" + uri, "payload": payload or {}}))
        end = time.time() + wait
        while True:
            m = json.loads(self.ws.recv(max(0.1, end - time.time())))
            if m.get("id") != rid:
                continue
            p = m.get("payload") or {}
            if m.get("type") == "error" or p.get("returnValue") is False:
                raise TvError(f"The TV said no to {uri}: {m.get('error') or p.get('errorText')}")
            return p

    def _input(self, **f):
        self.inp.send("".join(f"{k}:{v}\n" for k, v in f.items()) + "\n")

    def press(self, key, hold=0.0):
        # webOS buttons have no down and up, so a hold is a run of presses only for keys that repeat.
        if key == "power":
            self.request("system/turnOff")
            return
        if key == "play_pause":
            self.playing = not self.playing
            key = "play" if self.playing else "pause"
        self._input(type="button", name=BUTTONS[key])

    def move(self, dx, dy):
        self._input(type="move", dx=dx, dy=dy, down=0)

    def click(self):
        self._input(type="click")

    def text(self, s):
        self.request("com.webos.service.ime/insertText", {"text": s, "replace": 0})

    def apps(self):
        return [(a["id"], a.get("title", a["id"]))
                for a in self.request("com.webos.applicationManager/listLaunchPoints").get("launchPoints", [])]

    def launch(self, app):
        self.request("system.launcher/launch", {"id": app})
