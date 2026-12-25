# Finding codes

## Android devices with network debugging

Connect with `adb connect ADDRESS:5555`; the person allows it on the TV.

**Keys.** Every key works without scancodes, but takes about a second. For instant keys find the input device
of the TV's own remote:

1. `adb shell getevent -lp` lists the devices. The remote's one has KEY_VOLUMEUP, KEY_HOMEPAGE and so on.
   Its path is `key_input`.
2. `adb shell getevent -l /dev/input/eventN`, then the person presses each key on the real remote.
   Run `getevent` without `-l` to see numbers: the code column is hexadecimal, `scancodes` takes decimal.
3. `adb shell ls -l /dev/input/eventN` must allow the `shell` user (group `input`) to write. If it does not,
   leave `key_input` and `scancodes` out.

**Pointer.** `adb shell cat /proc/bus/input/devices`. A usable device has a `B: REL=` line whose last digit
is 3, 7, b or f (it has X and Y). Part of its `Name` is `pointer_input`. Without one, the pointer
works through Bluetooth only.

**App shortcuts.** `python tools/tv.py apps FILE` prints what goes in `open`.

## Infrared

Try in this order:

1. A file in `tvs/` of the same brand. Brands reuse codes for many years.
2. Published code lists for the exact remote model: LIRC remotes database, IRDB, the Flipper-IRDB. Check the
   licence before copying a list into the project; single codes for one's own TV are fine.
3. Many Android TVs hold their own list: `adb shell ls /vendor/usr/keylayout /system/usr/keylayout`, and some
   makers keep an infrared table near it. The number there is the command byte.
4. Learn it from the real remote with an infrared receiver (a Flipper Zero, or an ESP32 or Arduino with a
   receiver part). Use `raw` when the protocol is not known.

`nec` address: a list that shows address `0x00` and extended byte `0xBC` is `"0xBC00"` here, because the low
byte goes out first. If no key does anything, swap the two bytes first.

Test with volume before anything else. Point the top edge of the phone at the TV from about two metres.

## Sony

`sirc` keys are `bits:device:command`. Common TV keys are 12 bits, device 1; `tvs/sony-bravia-ir.json` has them.
