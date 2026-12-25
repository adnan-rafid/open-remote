#!/usr/bin/env python3
"""Find, check, pair and try a TV from this computer.

  python tools/tv.py find                      TVs on the home network (sends nothing to them)
  python tools/tv.py check FILE [FILE...]      is a TV file correct?
  python tools/tv.py pair FILE                 first-time setup
  python tools/tv.py press FILE KEY [--hold S] one key press
  python tools/tv.py test FILE                 walks through safe keys and asks what happened
  python tools/tv.py apps FILE                 apps on the TV
"""
import argparse
import sys
import time

from tvlib import driver, find, tvfile
from tvlib.base import Secrets, TvError

# Left out on purpose: power, input and settings. The person presses those when ready.
SAFE = ["volume_up", "volume_down", "mute", "mute", "down", "up", "right", "left", "home", "back"]


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("what", choices=["find", "check", "pair", "press", "test", "apps"])
    ap.add_argument("args", nargs="*")
    ap.add_argument("--hold", type=float, default=0)
    a = ap.parse_args()

    if a.what == "find":
        rows = find.scan()
        for ip, ds in rows:
            for d in ds:
                print(f"{ip:16} {d['driver'] or '-':10} {d['name']}"
                      + (f" ({d['model']})" if d.get("model") else "") + (f": {d['note']}" if d.get("note") else ""))
        if not rows:
            print("No TV found. Is it switched on, and on the same Wi-Fi as this computer?")
        return 0
    if not a.args:
        ap.error("give a TV file")
    if a.what == "check":
        bad = 0
        for f in a.args:
            try:
                tv = tvfile.load(f)
                print(f"OK    {f}: {', '.join(k for k in ('wifi', 'bluetooth', 'ir') if tv.get(k) is not None)}")
            except (ValueError, OSError) as e:
                bad = 1
                print("WRONG", e)
        return bad

    tv = tvfile.load(a.args[0])
    d = driver(tv, Secrets(tv["id"]))
    if d is None:
        print("This TV file has no Wi-Fi part. Bluetooth and IR can only be tried from the phone.")
        return 1
    if a.what == "pair":
        d.pair(input)
        d.close()
        print("Paired")
        return 0
    d.open()
    try:
        if a.what == "press":
            d.press(a.args[1], a.hold)
            time.sleep(0.3)
        elif a.what == "apps":
            for i, n in d.apps():
                print(f"{n}\t{i}")
        else:
            bad = []
            for k in SAFE:
                try:
                    d.press(k)
                except KeyError:
                    print(f"{k}: this TV type has no such key")
                    continue
                if input(f"{k}: did the TV react correctly? [Y/n] ").strip().lower().startswith("n"):
                    bad.append(k)
            print("Not working: " + ", ".join(bad) if bad else "All keys work")
    finally:
        d.close()
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyError as e:
        sys.exit(f"This TV type has no key {e}")
    except (TvError, ValueError) as e:
        sys.exit(str(e))
    except OSError as e:
        sys.exit(f"Could not reach the TV: {e}")
