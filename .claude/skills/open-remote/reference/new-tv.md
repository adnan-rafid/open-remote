# A TV type without a driver

1. Look for the maker's own documentation of network control first, then for well-known open projects that
   control this TV (Home Assistant integrations are a good list). Read the maker's rules: if they forbid
   control by other apps, stop and use infrared or Bluetooth.
2. Learn the protocol, not the code. Copy code only when its licence allows GPL-3.0 use, and then keep its
   notice in `THIRD-PARTY-NOTICES.md`.
3. Write the Python driver first, in `tools/tvlib`, as a subclass of `Driver`: that is the quickest way to
   try things on the real TV. Add a fake TV to `tools/tests/fakes.py` and a test.
4. Then the app the person needs: `android/src/app/openremote/*Wire.java` with `Wires.java`, `Device.java`
   and `Finder.java`, or `ios/OpenRemote/Wires` with `TV.swift` and `Finder.swift`. Run the same fake TV against it.
5. Add the driver to the table in `spec/tv-file.md` and to `tools/tvlib/tvfile.py`.

A secret that the TV hands out may only ever be sent to that same TV: remember its certificate while pairing
(`TvTls.check` on Android, `CertCheck` on iPhone).
