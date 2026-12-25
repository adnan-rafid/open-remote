"""The iPhone app's drivers against the same fake TVs, inside a booted simulator that has the debug app installed.

Skipped everywhere but on a Mac. .github/workflows/iphone.yml shows the preparation.
"""
import base64
import pathlib
import re
import shutil
import socket
import ssl
import struct
import subprocess
import tempfile
import unittest

from tests import fakes
from tvlib import androidtv, tvfile

WIRES = pathlib.Path(__file__).parents[2] / "ios" / "OpenRemote" / "Wires"


class KeyTable(unittest.TestCase):
    def test_key_table(self):
        """Keys.swift and spec/keys.json name the same keys with the same Android codes."""
        got = {k: int(v) for k, v in re.findall(r'"(\w+)": (\d+)', (WIRES / "Keys.swift").read_text("utf-8"))}
        self.assertEqual(got, {k: v["android"] for k, v in tvfile.KEYS.items()})


@unittest.skipUnless(shutil.which("xcrun"), "needs a Mac")
class Ios(unittest.TestCase):
    def setUp(self):
        t = tempfile.TemporaryDirectory()
        self.addCleanup(t.cleanup)
        self.dir = pathlib.Path(t.name)

    def start(self, wire, port, pair_port=0):
        l = socket.create_server(("127.0.0.1", 0))
        l.settimeout(60)
        self.addCleanup(l.close)
        subprocess.run(["xcrun", "simctl", "launch", "--terminate-running-process", "booted", "app.openremote", "-wire", wire,
                        "-tvport", str(port), "-pairport", str(pair_port), "-harness", str(l.getsockname()[1])],
                       check=True, capture_output=True, timeout=60)
        c, _ = l.accept()
        c.settimeout(30)
        self.f = c.makefile("rw", encoding="utf-8", newline="\n")
        self.addCleanup(c.close)
        self.addCleanup(self.f.close)

    def do(self, line):
        self.f.write(line + "\n")
        self.f.flush()
        try:
            return self.f.readline().strip()
        except TimeoutError:
            r = subprocess.run(["sample", "OpenRemote", "2", "-mayDie"], capture_output=True, text=True, timeout=60)
            self.fail(f"no answer to '{line}'. What the app is doing:\n{r.stdout[:12000]}{r.stderr[-500:]}")

    def ok(self, *lines):
        for l in lines:
            self.assertEqual(self.do(l), "ok", l)

    def test_samsung(self):
        tv = fakes.Samsung()
        self.start("samsung", tv.port)
        self.ok("pair", "open", "key ok 0", "key volume_up 30", "mouse 3 -4 0", "mouse 0 0 1", "type ab", "delete")
        self.assertIn("token=12345678", tv.path)
        self.assertEqual(self.do("apps"), "ok 1=One;")
        fakes.wait(lambda: len(tv.got) >= 7)
        self.assertEqual([g.get("Cmd") for g in tv.got[:5]], ["Click", "Press", "Release", "Move", "LeftClick"])
        self.assertEqual([base64.b64decode(g["Cmd"]) for g in tv.got[5:7]], [b"ab", b"a"])

    def test_samsung_refused(self):
        self.start("samsung", fakes.Samsung(allow=False).port)
        self.assertTrue(self.do("open").startswith("pair "))

    def test_samsung_other_certificate(self):
        """A saved token must not reach a device that answers with another certificate."""
        tv = fakes.Samsung()
        ctx = []
        for n in ("a", "b"):
            t = fakes.AndroidTv(self.dir / n)
            c = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            c.load_cert_chain(t.cert, t.key)
            ctx.append(c)
        use = [0]
        port = fakes.serve(tv.run, lambda c: ctx[use[0]].wrap_socket(c, server_side=True))
        self.start("samsung-tls", port)
        self.ok("pair", "open", "close")
        use[0], tv.path = 1, None
        self.assertTrue(self.do("open").startswith("pair This is not the TV"))
        self.assertIsNone(tv.path)

    def test_lg(self):
        tv = fakes.Lg()
        self.start("lg", tv.port)
        self.ok("pair", "open", "key home 0", "mouse 5 6 1", "type hi", "key power 0")
        self.assertEqual(self.do("apps"), "ok one=One;")
        self.assertEqual(tv.known, "abc")
        fakes.wait(lambda: len(tv.buttons) >= 3 and any(g[0].endswith("turnOff") for g in tv.got))
        self.assertEqual(tv.buttons, ["type:button\nname:HOME\n\n", "type:move\ndx:5\ndy:6\ndown:0\n\n", "type:click\n\n"])
        self.assertIn(("ssap://system/turnOff", {}), tv.got)

    def test_sony(self):
        tv = fakes.Sony()
        self.start("sony", tv.port)
        self.assertTrue(self.do("open").startswith("pair "))
        self.assertEqual(self.do("pair"), "ask")
        self.assertTrue(self.do("9999").startswith("pair "))
        self.assertEqual(self.do("pair"), "ask")
        self.assertEqual(self.do("1234"), "ok")
        self.ok("key volume_up 0")
        self.assertEqual(tv.got, ["AAAAAQAAAAEAAAASAw=="])

    def test_adb(self):
        tv = fakes.Adb()
        self.start("adb", tv.port)
        self.ok("open", "key ok 0", "key home 0", "mouse 3 -4 1", "type it's", "launch a.b/.C")
        self.assertTrue(self.do("launch a;reboot").startswith("err "))
        self.assertEqual(tv.problems, [])
        self.assertTrue(tv.offered)
        events = lambda d: [struct.unpack("<HHi", d[i + 16:i + 24]) for i in range(0, len(d), 24)]
        fakes.wait(lambda: len(tv.streams.get("exec:sh", [])) >= 3 and len(tv.streams) >= 3)
        self.assertEqual(events(tv.streams["exec:cat > /dev/input/event0"][0]), [(1, 28, 1), (0, 0, 0), (1, 28, 0), (0, 0, 0)])
        self.assertEqual(events(tv.streams["exec:cat > /dev/input/event3"][0]),
                         [(2, 0, 3), (2, 1, -4), (0, 0, 0), (1, 0x110, 1), (0, 0, 0), (1, 0x110, 0), (0, 0, 0)])
        self.assertEqual([x.split(b" >/dev")[0] for x in tv.streams["exec:sh"]],
                         [b"input keyevent 3", b"input text 'it'\\''s'", b"am start -n 'a.b/.C'"])

    def test_androidtv(self):
        tv = fakes.AndroidTv(self.dir / "tv")
        self.start("androidtv", 1, 1)
        r = self.do("cert")
        self.assertTrue(r.startswith("ok "), r)
        pem = self.dir / "me.pem"
        pem.write_text(ssl.DER_cert_to_PEM_cert(base64.b64decode(r[3:])))
        tv.start(pem)
        self.start("androidtv", tv.port, tv.pair_port)
        self.assertTrue(self.do("open").startswith("pair "))
        self.assertEqual(self.do("pair"), "ask")
        self.assertTrue(self.do("%02X" % (int(tv.code[:2], 16) ^ 1) + tv.code[2:]).startswith("pair That code"))
        self.assertEqual(self.do("pair"), "ask")
        self.assertEqual(self.do(tv.code), "ok")
        self.ok("open", "key home 0", "key ok 30", "type a", "type b", "launch https://example.com")
        self.assertEqual(self.do("muted"), "ok true")
        self.assertEqual(tv.pongs, 1)
        fakes.wait(lambda: len(tv.got) >= 6)
        keys = [androidtv.parse(m[10][0]) for m in tv.got[:3]]
        self.assertEqual(keys, [{1: [3], 2: [3]}, {1: [23], 2: [1]}, {1: [23], 2: [2]}])
        self.assertIn(b"ab", androidtv.parse(tv.got[4][21][0])[3][0])
        self.assertEqual(androidtv.parse(tv.got[5][90][0])[1], [b"https://example.com"])


if __name__ == "__main__":
    unittest.main()
