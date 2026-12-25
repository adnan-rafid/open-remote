"""The Android app's drivers against the same fake TVs. Skipped without a JDK and org.json.

Set ORG_JSON_JAR to a copy of org.json's jar (any Android project's Gradle cache has one).
"""
import base64
import glob
import json
import os
import pathlib
import re
import shutil
import subprocess
import ssl
import tempfile
import unittest

from tests import fakes
from tvlib import androidtv, ir, tvfile

ROOT = pathlib.Path(__file__).parents[2]
SRC = ROOT / "android" / "src" / "app" / "openremote"
WIRES = ["Wire", "TvTls", "Ws", "SamsungWire", "LgWire", "SonyWire", "Proto", "AndroidTvWire", "IrCodes"]


def json_jar():
    hits = sorted(glob.glob(os.path.expanduser("~/.gradle/caches/modules-2/files-2.1/org.json/json/*/*/json-*.jar")))
    return os.environ.get("ORG_JSON_JAR") or next((h for h in reversed(hits) if "sources" not in h), None)


class Java(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        jar = json_jar()
        if not jar or not shutil.which("javac"):
            raise unittest.SkipTest("needs a JDK and org.json")
        cls.tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.tmp.cleanup)
        r = subprocess.run(["javac", "-encoding", "UTF-8", "--release", "11", "-cp", jar, "-d", cls.tmp.name,
                            *(str(SRC / f"{w}.java") for w in WIRES),
                            *map(str, (ROOT / "android/test/app/openremote").glob("*.java"))], capture_output=True, text=True)
        if r.returncode:
            raise AssertionError(r.stderr)
        cls.cp = cls.tmp.name + os.pathsep + jar

    def start(self, *args):
        self.p = subprocess.Popen(["java", "-cp", self.cp, "app.openremote.WireMain", *map(str, args)], text=True,
                                  encoding="utf-8", stdin=subprocess.PIPE, stdout=subprocess.PIPE)

        def stop():
            self.p.stdin.close()
            self.p.wait(10)
            self.p.stdout.close()
        self.addCleanup(stop)

    def do(self, line):
        self.p.stdin.write(line + "\n")
        self.p.stdin.flush()
        return self.p.stdout.readline().strip()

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
            d = pathlib.Path(self.tmp.name) / n
            t = fakes.AndroidTv(d)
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

    def test_ir_frames(self):
        """Every IR frame the app builds is the one the Python reference builds."""
        files = sorted((ROOT / "tvs").glob("*.json"))
        extra = pathlib.Path(self.tmp.name) / "more"
        extra.mkdir()
        for kind in ("samsung", "rc5", "rc6"):
            f = extra / f"{kind}.json"
            f.write_text(json.dumps({"ir": {"protocol": kind, "address": "0x07", "keys": {
                k: f"0x{n * 13 % 128:02X}" for n, k in enumerate(tvfile.KEYS)}}}))
            files.append(f)
        want = []
        for f in files:
            t = json.loads(f.read_text("utf-8")).get("ir")
            for k in sorted((t or {}).get("keys", {})):
                hz, p = ir.frame(t, k)
                want.append(f"{k} {hz} [{','.join(map(str, p))}]")
        r = subprocess.run(["java", "-cp", self.cp, "app.openremote.IrMain", *map(str, files)], capture_output=True, text=True)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(r.stdout.split("\n")[:-1], want)

    def test_key_table(self):
        """Keys.java and spec/keys.json name the same keys with the same Android codes."""
        src = (SRC / "Keys.java").read_text("utf-8")
        got = {n: int(c) for n, c in re.findall(r'k\("(\w+)", \w+, (\d+)\)', src)}
        got.update({str(n): 7 + n for n in range(10)})
        self.assertEqual(got, {k: v["android"] for k, v in tvfile.KEYS.items()})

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

    def test_androidtv(self):
        d = pathlib.Path(self.tmp.name)
        ks, pem = d / "me.p12", d / "me.pem"
        run = lambda *a: subprocess.run(["keytool", *a, "-keystore", str(ks), "-storepass", "testonly", "-alias", "me"],
                                        check=True, capture_output=True)
        run("-genkeypair", "-keyalg", "RSA", "-keysize", "2048", "-storetype", "PKCS12", "-dname", "CN=test")
        run("-exportcert", "-rfc", "-file", str(pem))
        tv = fakes.AndroidTv(d / "tv")
        tv.start(pem)
        self.start("androidtv", tv.port, tv.pair_port, ks)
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
