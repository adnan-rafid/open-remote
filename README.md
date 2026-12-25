# Open Remote

Make your own TV remote app, for Android or iPhone. Your AI coding tool finds your TV, tests the keys with you,
and builds the app for your phone. No account, no ads, nothing leaves your home network.

| Touchpad | Air mouse | Arrows | Numbers |
|---|---|---|---|
| ![Touchpad with media and volume keys](docs/img/touchpad.png) | ![Air mouse: hold and tilt the phone](docs/img/air-mouse.png) | ![Arrows and OK over infrared](docs/img/arrows.png) | ![Number, channel and colour keys](docs/img/numbers.png) |

*Android above, iPhone below.*

| Start | Touchpad | Air mouse | Arrows |
|---|---|---|---|
| ![iPhone: Add your TV](docs/img/iphone-welcome.png) | ![iPhone touchpad](docs/img/iphone-touchpad.png) | ![iPhone air mouse](docs/img/iphone-air-mouse.png) | ![iPhone arrows and OK](docs/img/iphone-arrows.png) |

**New here? Read the [step-by-step guide](docs/guide.md).**

## What it does

- **Touchpad:** drag to move the TV's pointer, tap to click, drag the strip at the side to scroll.
- **Air mouse:** hold your thumb down and tilt the phone. On a TV without a pointer, flick the phone to move one step.
- **Arrows, numbers, media, volume and colour keys.** Only the keys your TV has are shown.
- **Typing:** type on the phone, or speak on Android, and it appears on the TV.
- **Apps:** open an app on the TV from the phone.
- **Three connections:** Wi-Fi first, then Bluetooth, then infrared. A dot shows which one is working and pulses at each press.
- **Several TVs** in one app. On Android also a floating remote on top of other apps.

## Make yours

You need a computer on the same Wi-Fi as the TV, and an AI coding tool that reads skills or `AGENTS.md`
(Claude Code, Codex, Gemini CLI, Cursor and others).

1. `git clone https://github.com/adnan-rafid/open-remote` and open the folder in your AI tool.
2. Say: **"Make a remote for my TV."**
3. Answer its questions. It ends with an app on your phone.

What each step looks like, and how to do it without AI: [the guide](docs/guide.md).

## What works with what

| Your TV or box | Connection | Tested on a real TV with this app |
|---|---|---|
| Android TV, Google TV | Wi-Fi, code shown on the TV | no |
| Android boxes and TVs with network debugging | Wi-Fi | no |
| Samsung, 2016 and later | Wi-Fi, Allow on the TV | no |
| LG webOS | Wi-Fi, accept on the TV | no |
| Sony Bravia with IP control | Wi-Fi, a key you choose | no |
| Most Android TVs and boxes | Bluetooth | no |
| TVs with an infrared receiver | Infrared, with the right codes | no |

**"No" means:** it works against a simulated TV in the tests, and nobody has reported a real one yet. The app grew
out of a private one that is used daily with an Android TV over Wi-Fi, Bluetooth and infrared. Tell us what happened
with yours in an issue; working TV files are welcome.

| Your phone | Wi-Fi | Bluetooth | Infrared | Floating remote |
|---|---|---|---|---|
| Android 8 or later | yes | Android 9 or later | if the phone has a sender | yes |
| iPhone, iOS 16 or later | yes | no | no | no |

Apple does not let apps act as a Bluetooth remote, and no iPhone has an infrared sender. A TV that has no Wi-Fi
control cannot be controlled from an iPhone.

**Not supported:** Roku over Wi-Fi, because Roku's rules do not allow it from other apps. A Roku with an infrared
receiver works from an Android phone that has a sender.

Something does not work? See [Problems](docs/guide.md#problems).

## iPhone, honestly

The iPhone app is new. It passes its tests in the iPhone simulator, but has not been used on a real iPhone or TV yet. Please report what you find.

Apps from outside the App Store must be signed with your own Apple ID. With a free one the app stops after 7 days
until you sign it again; a paid developer account lasts a year. You do not need a Mac: GitHub can build the app for you.
[How](.claude/skills/open-remote/reference/iphone.md)

## Safety

- Only use it with your own TV. It uses the remote control features TVs offer their owners, nothing else.
- Pairing keys stay in the app's private storage and only go to the TV that gave them.
- Network debugging lets an allowed device control everything on the TV. Prefer Google's own remote protocol where the TV has it.

## In this repository

`spec/` the TV file format, `tvs/` examples, `tools/` find and test a TV from a computer, `android/` and `ios/` the apps.

```
python tools/tv.py find
cd tools && python -m unittest discover -s tests -t .
```

## Licence

[GPL-3.0](LICENSE). You may use, change and share it; if you share a changed version, share its code under the same
licence. [Third-party notices](THIRD-PARTY-NOTICES.md)
