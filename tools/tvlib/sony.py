"""Sony Bravia TVs that have IP control. The person picks a key (PSK) in the TV's menu."""
import base64
import json
import struct
import time
import urllib.error
import urllib.request

from .base import Driver, NeedsPairing, TvError

# category, device, command: the same numbers as Sony's infrared remote
CODES = {"power": (1, 1, 21), "home": (1, 1, 96), "back": (2, 151, 35), "menu": (2, 151, 54), "info": (1, 1, 58),
         "exit": (1, 1, 99), "up": (1, 1, 116), "down": (1, 1, 117), "left": (1, 1, 52), "right": (1, 1, 51),
         "ok": (1, 1, 101), "volume_up": (1, 1, 18), "volume_down": (1, 1, 19), "mute": (1, 1, 20),
         "channel_up": (1, 1, 16), "channel_down": (1, 1, 17), "input": (1, 1, 37), "stop": (2, 151, 24),
         "rewind": (2, 151, 27), "forward": (2, 151, 28), "previous": (2, 151, 60), "next": (2, 151, 61),
         "play": (2, 151, 26), "pause": (2, 151, 25), "red": (2, 151, 37), "green": (2, 151, 38),
         "yellow": (2, 151, 39), "blue": (2, 151, 36), "settings": (2, 196, 75),
         "0": (1, 1, 9), **{str(n): (1, 1, n - 1) for n in range(1, 10)}}
SOAP = ('<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" '
        's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:X_SendIRCC '
        'xmlns:u="urn:schemas-sony-com:service:IRCC:1"><IRCCCode>%s</IRCCCode></u:X_SendIRCC></s:Body></s:Envelope>')


def ircc(code):
    return base64.b64encode(struct.pack(">IIIB", *code, 3)).decode()


class Sony(Driver):
    port = 80
    playing = True

    def _post(self, path, body, headers):
        psk = self.secrets.get("psk")
        if not psk:
            raise NeedsPairing("The Sony key (PSK) is not set yet")
        r = urllib.request.Request(f"http://{self.host}:{self.port}/sony/{path}", body.encode(),
                                   {"X-Auth-PSK": psk, **headers})
        try:
            with urllib.request.urlopen(r, timeout=5) as a:
                return a.read().decode("utf-8", "replace")
        except urllib.error.HTTPError as e:
            if e.code in (401, 403):
                raise NeedsPairing("The TV did not accept the key. Compare it with IP control in the TV's menu.") from None
            if e.code == 404:
                raise TvError("This Sony has no IP control. Use IR or Bluetooth.") from None
            raise TvError(f"The TV answered with error {e.code}") from None

    def call(self, service, method, *params, version="1.0"):
        a = json.loads(self._post(service, json.dumps({"method": method, "id": 1, "params": list(params),
                                                       "version": version}), {"Content-Type": "application/json"}))
        if "error" in a:
            raise TvError(f"{method}: {a['error']}")
        return a.get("result", [])

    def pair(self, ask):
        self.secrets.set("psk", ask("On the TV: Settings > Network > Home network > IP control. Set Authentication to "
                                    "Normal and Pre-Shared Key, and choose a key. Type the same key here: ").strip())
        self.open()

    def open(self):
        self.call("audio", "getVolumeInformation")
        self.call("appControl", "getApplicationList")   # this one needs the key, so a wrong key shows now

    def press(self, key, hold=0.0):
        if key == "play_pause":
            self.playing = not self.playing
            key = "play" if self.playing else "pause"
        code, end = ircc(CODES[key]), time.time() + hold
        while True:
            self._post("ircc", SOAP % code, {"Content-Type": "text/xml; charset=UTF-8",
                                             "SOAPACTION": '"urn:schemas-sony-com:service:IRCC:1#X_SendIRCC"'})
            if time.time() >= end:
                return

    def text(self, s):
        self.call("appControl", "setTextForm", s)

    def apps(self):
        r = self.call("appControl", "getApplicationList")
        return [(a["uri"], a["title"]) for a in (r[0] if r else [])]

    def launch(self, app):
        self.call("appControl", "setActiveApp", {"uri": app})
