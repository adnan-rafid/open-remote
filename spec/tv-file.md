# TV file, format 1

One JSON file describes one TV or box. The Android app, the iPhone app and the tools all read the
same file. The skill writes it for unusual TVs; the apps write it themselves for common ones.

```json
{
  "format": 1,
  "id": "living-room",
  "name": "Living room TV",
  "wifi": {"driver": "androidtv", "host": "192.168.1.50"},
  "bluetooth": {"name": "Living room TV"},
  "ir": {"protocol": "nec", "address": "0xBC00", "keys": {"power": "0x00"}},
  "power": "hold",
  "tested": {"wifi": "2026-01-31", "ir": null}
}
```

| Field | Needed | Meaning |
|---|---|---|
| `format` | yes | Always `1`. |
| `id` | yes | Lower-case letters, digits and dashes. Settings are saved under it, so never change it. |
| `name` | yes | What the app shows. |
| `wifi` | one of the three | How to reach it over the network. See Drivers. |
| `bluetooth` | one of the three | The TV accepts a Bluetooth keyboard or remote. `name` is optional. Android phones only. |
| `ir` | one of the three | Infrared codes. Only phones with an IR blaster can use it. No iPhone has one. |
| `power` | no | `tap`, `hold` (default: hold 0.7 s, avoids accidents) or `menu` (tap = sleep, hold = power menu). |
| `apps` | no | Shortcuts: `{"name": "YouTube", "open": "..."}`. What `open` means depends on the driver. |
| `tested` | no | Date each connection was last seen working on the real TV, or `null`. |

The order is always Wi-Fi, then Bluetooth, then IR. A connection that is missing from the file or
that the phone cannot do is skipped.

## Drivers

| `driver` | For | `host` port | Extra fields |
|---|---|---|---|
| `androidtv` | Android TV, Google TV, many boxes, using Google's own remote protocol | 6466, pairing 6467 | none |
| `adb` | Android boxes and TVs with network debugging on | 5555 | `key_input`, `pointer_input`, `scancodes` |
| `samsung` | Samsung Tizen, 2016 and later | 8002 | none |
| `lg` | LG webOS | 3001 | none |
| `sony` | Sony Bravia with IP control | 80 | none |

There is no Roku driver on purpose: Roku's developer rules do not allow network commands from
third-party apps. A Roku that has an infrared receiver can still be controlled with `ir`.

Pairing secrets (tokens, client keys, the Sony key) are **never** written to a TV file. The app keeps
them in its private storage, so a TV file is safe to share.

### Extra fields for `adb`

- `key_input`: the input device the TV's own remote uses, for example `/dev/input/event0`. Keys written
  there are instant; without it the app uses `input keyevent`, about a second per key.
- `scancodes`: key name to Linux scancode, from the TV's key layout file.
- `pointer_input`: part of the name of an input device that can move a pointer. Look it up by name:
  the event number changes between restarts.

## IR

`protocol` is `nec`, `samsung`, `sirc`, `rc5`, `rc6` or `raw`.

- `nec`, `samsung`: `address` is 16 bits. Bytes go out low byte first: `0xBC00` is sent as `00 BC`.
  `keys` holds the 8-bit command.
- `sirc`: each key is `"bits:device:command"`, for example `"12:1:21"`. Sent three times, 45 ms apart.
- `rc5`, `rc6`: `address` and an 8-bit command per key.
- `raw`: each key is a list of microseconds, on and off in turn, starting with on. Add `carrier`.

Key names are the ones in [keys.json](keys.json).
