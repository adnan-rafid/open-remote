---
name: open-remote
description: Makes a phone remote app (Android or iPhone) for the person's own TV or box and helps install it. Finds the TV on the network, tests its keys, writes a TV file, then builds the app from the Open Remote templates. Use when someone wants a remote app for their TV, wants to add a TV to one, or says a key, the pointer, Bluetooth or infrared does not work in Open Remote.
---

# Make a remote for this person's TV

You end with an app on their phone that controls their TV. The templates are finished apps; most people
need no code changes, only the right connection. Change code only for something the person asks for.

If this skill was installed without the project, clone the repository it came from and work in that copy.
All paths below are from the project's root. Python 3.9 or later is needed.

## Rules

1. Ask one question at a time, in plain words. Say what they will see on the TV before you send anything.
2. Never guess that a key works. A connection counts as tested only after the person saw the TV react;
   then write the date in `tested`. Otherwise leave it `null` and say so.
3. Never send `power`, `input` or `settings` without asking first. Do not change the volume while others watch.
4. Tokens and keys stay in `~/.open-remote` on the computer and in the app's private storage. Never put
   them, or the signing key, in a TV file, in chat or in git.
5. Only use what the TV offers its owner: its own remote protocol, debugging they switch on themselves,
   Bluetooth, infrared. No exploits and no getting around a lock. Only the person's own TV.
6. Roku: infrared only. Its rules do not allow network control from other apps.

## Steps

### 1. Ask
- Which TV or box: brand, model, and what it runs if they know.
- Which phone: iPhone or Android (does it have an infrared sender on the top edge?).
- Is this computer on the same Wi-Fi as the TV?

| | Wi-Fi | Bluetooth | Infrared |
|---|---|---|---|
| Android | yes | yes, Android 9 or later | if the phone has a sender |
| iPhone | yes | no, Apple does not allow it | no iPhone has one |

An iPhone and a TV without Wi-Fi control cannot work together. Say that before doing anything else.

### 2. Find the TV
`python tools/tv.py find` with the TV on. It only looks. Then choose the driver, the first that fits:

1. `androidtv`: Android TV and Google TV of any brand. Pairs with a code; needs no settings.
2. `samsung` (2016 and later), `lg` (webOS), `sony` (when the TV's menu has IP control).
3. `adb`: Android boxes and TVs without Google's remote service. The person switches on network debugging
   in developer options. Say what that means: devices they allow can control everything on the TV.
4. Nothing found: check that both are on the same Wi-Fi (guest networks separate devices). Then Bluetooth
   (Android TVs and boxes), then infrared.
5. A TV with another network protocol: read [reference/new-tv.md](reference/new-tv.md).

### 3. Write the TV file
Create `my-tvs/<id>.json`, starting from the closest file in `tvs/`. The format is in `spec/tv-file.md`.
`my-tvs` is not kept in git, because it holds the home address of the TV.
Check it: `python tools/tv.py check my-tvs/<id>.json`.

Infrared codes, scancodes and the pointer device: [reference/codes.md](reference/codes.md).

### 4. Pair and test
```
python tools/tv.py pair my-tvs/<id>.json
python tools/tv.py test my-tvs/<id>.json
```
These ask questions in the terminal. If you cannot answer prompts there, have the person run them, or use
`tv.py press FILE KEY` one key at a time and ask what the TV did. Fix wrong keys in the file and repeat.
Bluetooth and infrared can only be tried from the phone, after step 5.

If the TV is a plain `androidtv`, `samsung`, `lg` or `sony`, the app can also find and pair it by itself.
A TV file is then only needed for app shortcuts, infrared codes or a different power behaviour.

### 5. Build and install
- Android: [reference/android.md](reference/android.md)
- iPhone: [reference/iphone.md](reference/iphone.md)

The phone pairs with the TV once by itself; the computer's pairing does not carry over.

### 6. Try it on the phone
Go through this with the person, one at a time: arrows and OK, Back, Home, volume, holding a volume key,
the pointer (Pad and Air) if there is one, typing in a search field, power last. On Android also: turn the
phone's Wi-Fi off and see the dot move to BT or IR.

Finish with a short list: what works, what was not tested, what this TV cannot do.

## Changing the app
- Name and package: `android/AndroidManifest.xml` and `android/res`; `ios/OpenRemote.xcodeproj`. Changing the
  package id makes it a different app: do it before the first install, not after.
- Android screens: `MainActivity.remoteBody`. iPhone screens: `ios/OpenRemote/Screens`.
- After any change to a driver: `cd tools && python -m unittest discover -s tests -t .`

## Sharing a TV file
If a TV worked that `tvs/` does not have, offer to prepare it for the project: replace the address with
`192.0.2.10`, use the model as the name, keep the `tested` dates. Let the person send it.
