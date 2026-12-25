"""Run: python -m unittest discover -s tools/tests -t tools"""
import base64
import pathlib
import tempfile
import time
import unittest

from tests import fakes
from tvlib import adb, androidtv, ir, lg, samsung, sony, tvfile
from tvlib.base import NeedsPairing, Secrets, TvError

ROOT = pathlib.Path(__file__).parents[2]


def wait(f, t=3):
    end = time.time() + t
    while not f() and time.time() < end:
        time.sleep(0.01)
    return f()


class Net(unittest.TestCase):
    def setUp(self):
        t = tempfile.TemporaryDirectory()
        self.addCleanup(t.cleanup)
        self.dir = t.name

    def make(self, cls, port, **kw):
        d = cls({"host": "127.0.0.1", "port": port, **kw}, Secrets("t", self.dir))
        self.addCleanup(d.close)
        return d

    def test_samsung(self):
        tv = fakes.Samsung()
        d = self.make(samsung.Samsung, tv.port, plain=True)
        d.pair(lambda t: "")
        self.assertEqual(d.secrets.get("token"), "12345678")
        d.close()
        d.open()
        self.assertIn("token=12345678", tv.path)
        d.press("ok")
        d.press("volume_up", 0.05)
        d.move(3, -4)
        d.text("hé")
        self.assertEqual(d.apps(), [("1", "One")])
        self.assertEqual([g.get("Cmd") for g in tv.got[:4]], ["Click", "Press", "Release", "Move"])
        self.assertEqual(tv.got[0]["DataOfCmd"], "KEY_ENTER")
        self.assertEqual(base64.b64decode(tv.got[4]["Cmd"]).decode(), "hé")

    def test_samsung_refused(self):
        d = self.make(samsung.Samsung, fakes.Samsung(allow=False).port, plain=True)
        self.assertRaises(NeedsPairing, d.open)

    def test_lg(self):
        tv = fakes.Lg()
        d = self.make(lg.Lg, tv.port, plain=True)
        d.pair(lambda t: "")
        d.close()
        d.open()
        self.assertEqual(tv.known, "abc")
        d.press("home")
        d.move(5, 6)
        d.click()
        self.assertEqual(d.apps(), [("one", "One")])
        d.press("power")
        self.assertTrue(wait(lambda: len(tv.buttons) == 3))
        self.assertEqual(tv.buttons[0], "type:button\nname:HOME\n\n")
        self.assertEqual(tv.buttons[1], "type:move\ndx:5\ndy:6\ndown:0\n\n")
        self.assertEqual(tv.got[-1][0], "ssap://system/turnOff")

    def test_sony(self):
        tv = fakes.Sony()
        d = self.make(sony.Sony, tv.port)
        self.assertRaises(NeedsPairing, d.open)
        self.assertRaises(NeedsPairing, lambda: d.pair(lambda t: "9999"))
        d.pair(lambda t: " 1234 ")
        d.press("volume_up")
        self.assertEqual(tv.got, ["AAAAAQAAAAEAAAASAw=="])
        self.assertEqual(d.apps(), [("u", "One")])

    def test_androidtv(self):
        srv = tempfile.TemporaryDirectory()
        self.addCleanup(srv.cleanup)
        tv = fakes.AndroidTv(srv.name)
        d = self.make(androidtv.AndroidTv, 1)
        self.assertRaises(NeedsPairing, d.open)
        d._make_cert()
        tv.start(d._files()[0])
        d.port, d.wifi["pair_port"] = tv.port, tv.pair_port

        def wrong(_):
            wait(lambda: tv.code)
            return "%02X" % (int(tv.code[:2], 16) ^ 1) + tv.code[2:]
        self.assertRaises(TvError, lambda: d.pair(wrong))
        d.pair(lambda t: tv.code.lower())
        d.open()
        self.assertTrue(wait(lambda: d.muted is not None and d.ime == (5, 6)))
        self.assertIs(d.muted, True)
        self.assertEqual(tv.pongs, 1)
        d.press("home")
        d.press("ok", 0.05)
        d.text("hi")
        d.launch("https://example.com")
        self.assertTrue(wait(lambda: len(tv.got) == 5))
        keys = [androidtv.parse(m[10][0]) for m in tv.got[:3]]
        self.assertEqual(keys, [{1: [3], 2: [3]}, {1: [23], 2: [1]}, {1: [23], 2: [2]}])
        edit = androidtv.parse(tv.got[3][21][0])
        self.assertEqual((edit[1], edit[2]), ([5], [6]))
        self.assertIn(b"hi", edit[3][0])
        self.assertEqual(androidtv.parse(tv.got[4][90][0])[1], [b"https://example.com"])


class Pure(unittest.TestCase):
    def test_varint(self):
        self.assertEqual(androidtv.varint(300), b"\xac\x02")
        self.assertEqual(androidtv.parse(androidtv.msg((1, 300), (2, "a"))), {1: [300], 2: [b"a"]})

    def test_nec(self):
        p = ir.nec(0xBC00, 0x13)
        self.assertEqual((len(p), p[:2], p[-1]), (67, [9000, 4500], 560))
        got = [sum((p[3 + 2 * (8 * b + i)] > 1000) << i for i in range(8)) for b in range(4)]
        self.assertEqual(got, [0x00, 0xBC, 0x13, 0xEC])

    def test_sirc(self):
        self.assertEqual(ir.sirc(12, 1, 21, 1), [2400, 600, 1200, 600, 600, 600, 1200, 600, 600, 600, 1200, 600, 600, 600,
                                              600, 600, 1200, 600, 600, 600, 600, 600, 600, 600, 600])

        p = ir.sirc(12, 1, 21)
        self.assertEqual((len(p), sum(p[:26])), (77, 45000))

    def test_rc5(self):
        # address 0, command 12 (standby): 14 bits, 889 us half bits, first half bit is off and not sent
        p = ir.rc5(0, 12)
        self.assertEqual(sum(p) % 889, 0)
        self.assertEqual(p[:3], [889, 889, 1778])
        self.assertTrue(all(x in (889, 1778) for x in p))

    def test_rc6(self):
        p = ir.rc6(0, 12)
        self.assertEqual(p[:4], [2664, 888, 444, 888])
        self.assertTrue(all(x % 444 == 0 for x in p))

    def test_pointer_node(self):
        t = ('N: Name="Kbd"\nH: Handlers=kbd event0 \n\nN: Name="My Mouse"\nH: Handlers=kbd event2 \n\n'
             'N: Name="My Mouse"\nH: Handlers=mouse0 event3 \nB: REL=103\n')
        self.assertEqual(adb.find_pointer(t, "Mouse"), "/dev/input/event3")
        self.assertIsNone(adb.find_pointer(t, "Kbd"))

    def test_files(self):
        fs = list((ROOT / "tvs").glob("*.json"))
        self.assertTrue(fs)
        for f in fs:
            with self.subTest(f.name):
                tv = tvfile.load(f)
                for k in (tv.get("ir") or {}).get("keys", {}):
                    hz, p = ir.frame(tv["ir"], k)
                    self.assertTrue(30000 < hz < 60000 and len(p) % 2 and min(p) > 0)

    def test_bad_files(self):
        ok = {"format": 1, "id": "a", "name": "A", "wifi": {"driver": "lg", "host": "192.0.2.5"}}
        self.assertEqual(tvfile.problems(ok), [])
        for change in ({"format": 2}, {"id": "A B"}, {"wifi": None}, {"wifi": {"driver": "roku", "host": "a"}},
                       {"wifi": {"driver": "lg", "host": "a:3001"}}, {"power": "x"},
                       {"wifi": {"driver": "lg", "host": "a", "client-key": "x"}},
                       {"ir": {"protocol": "nec", "address": "0x1", "keys": {"nope": "0x1"}}},
                       {"ir": {"protocol": "sirc", "keys": {"ok": "13:1:1"}}}):
            with self.subTest(change):
                self.assertTrue(tvfile.problems({**ok, **change}))


if __name__ == "__main__":
    unittest.main()
