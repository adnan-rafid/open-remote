# Guide

1. [What you need](#what-you-need)
2. [Make the app](#make-the-app)
3. [Install it](#install-it)
4. [Add your TV](#add-your-tv)
5. [Use it](#use-it)
6. [Problems](#problems)

## What you need

- A TV or box, switched on.
- A phone on the **same Wi-Fi** as the TV. Guest Wi-Fi usually does not work, because it separates devices.
- A computer, once, to make the app.

First check that your phone and TV can work together:

| Your TV | Android phone | iPhone |
|---|---|---|
| Android TV, Google TV, Samsung (2016 and later), LG webOS, Sony with IP control | Wi-Fi | Wi-Fi |
| Android box with network debugging | Wi-Fi | Wi-Fi |
| Android TV or box without any of these | Bluetooth | no |
| Any other TV with an infrared remote, Roku | infrared, if the phone has a sender | no |

## Make the app

### With an AI coding tool

1. Download the project: `git clone https://github.com/adnan-rafid/open-remote`
2. Open the folder in your tool (Claude Code, Codex, Gemini CLI, Cursor or another that reads skills or `AGENTS.md`).
3. Say **"Make a remote for my TV."**

It asks which TV and phone you have, looks for the TV, tries keys while you watch the TV, and builds the app.
It should ask before it presses Power.

### By hand

**Android.** You need JDK 17, Python 3 and the Android SDK (build-tools 35.0.0, platform 35). On Windows use Git Bash.

```
bash android/build.sh
```

The app is `android/open-remote.apk`. The first build also makes `release.keystore` and `keystore.password`.
Back up both and never share them: without them you cannot update the app later.

**iPhone with a Mac.** You need Xcode 16. `bash ios/build.sh` makes `ios/OpenRemote.ipa`.

**iPhone without a Mac.** Copy this repository to your own GitHub account (Fork). Open **Actions** in your copy, allow
workflows if it asks, choose **iphone**, then **Run workflow**. When it is done, open the run and download
`OpenRemote.ipa.zip`. Unzip it: inside is `OpenRemote.ipa`.

## Install it

**Android:** send the APK to the phone and open it. Android asks you to allow installs from that app.

**iPhone:** the app is not in the App Store, so you sign it with your own Apple ID.

1. Install [Sideloadly](https://sideloadly.io), [AltStore](https://altstore.io) or [SideStore](https://sidestore.io) on your computer or phone.
2. Open `OpenRemote.ipa` in it, with the iPhone connected.
3. On the iPhone turn on **Settings, Privacy & Security, Developer Mode**.
4. Then trust your Apple ID in **Settings, General, VPN & Device Management**.

With a free Apple ID the app stops after 7 days until you sign it again. A paid developer account lasts a year.

## Add your TV

| 1. Tap **Find my TV** | 2. Tap your TV in the list |
|---|---|
| ![First start: Add your TV](img/welcome.png) | ![Looking for TVs on this Wi-Fi](img/add-tv.png) |

On an iPhone allow **Local Network** when it asks, or no TV can be found.

3. Do what your TV asks for:

| TV | What happens |
|---|---|
| Android TV, Google TV | The TV shows a 6-character code. Type it in the app. |
| Samsung | The TV asks to allow Open Remote. Choose **Allow**. |
| LG | The TV asks to accept the connection. Choose **Yes**. |
| Sony | First, on the TV: **Settings, Network, Home network, IP control**. Set Authentication to **Normal and Pre-Shared Key** and choose a key. Type the same key in the app. Menu names differ by model. |
| Android box | First, on the box: switch on **Network debugging** in Developer options. When the TV asks, tick **Always allow**, then OK. |

**TV not in the list?** Tap **Type its address**. The TV shows its address in its network settings.
**Bluetooth only** (Android phones): choose it in the same list, then pair phone and TV in Bluetooth settings.
Got a TV file from the skill or from someone with the same TV? Tap **Open a TV file**.

## Use it

### Which connection is working

The app uses Wi-Fi first, then Bluetooth, then infrared. Each has a dot:

| Dot | Meaning |
|---|---|
| green | in use; it pulses at each press |
| amber | connecting |
| red | not working now |
| grey | not needed now, or not set up |

On Android, tap a connection to use only that one, and tap it again to go back to automatic. Hold **BT** to choose
which Bluetooth device is the TV. For infrared, point the top edge of the phone at the TV.

### Move and click

| Pad | Air | Arrows |
|---|---|---|
| ![Touchpad](img/touchpad.png) | ![Air mouse](img/air-mouse.png) | ![Arrows](img/arrows.png) |
| Drag to move the pointer. Tap to click. Two-finger tap: right click. Hold, then move: drag. The strip at the side scrolls. | Hold your thumb on the area and tilt the phone. Lift to stop. Quick tap: click. **Flick** mode moves the selection one step for each flick; stay tilted to keep going. | Tap to move. Hold an arrow to repeat. Hold OK for a long press. |

The pictures are from Android. The iPhone app looks almost the same; its **Flick** setting is in the speed menu.

Too fast or too slow? Tap the speed (**1.0x**). Pad and pointer only appear on TVs that accept a pointer.

### Type, numbers, power

| Keyboard button | 123 |
|---|---|
| ![Typing on the TV](img/typing.png) | ![Numbers and more keys](img/numbers.png) |
| Select a text field on the TV first. Letters appear as you type. | Numbers, channels, input, captions and colours. Tap **123** again to go back. |

- **Power:** the line at the top says whether to tap or hold it. Holding avoids switching the TV off by accident.
- **Volume and arrows:** hold to repeat.
- **Another TV:** tap the TV's name at the top. Add and remove TVs there too.
- **Float** (Android): a small remote on top of other apps. Android asks once to allow *Display over other apps*.

## Problems

| What you see | What to do |
|---|---|
| Nothing found | TV on? Phone on the same Wi-Fi, not the guest one? On iPhone: Settings, Open Remote, Local Network. Then try **Type its address**. |
| TV not reachable | Many TVs leave the network when off. Switch the TV on with its own remote, then try again. If the TV's address changed: on Android hold the address line at the top and type the new one, on iPhone add the TV again. A fixed address in the router prevents this. |
| Not paired | Tap that line and pair again. The TV forgot the phone. |
| Samsung refuses the phone | On the TV: Device Connection Manager, Device List, allow Open Remote. |
| Sony does not accept the key | Compare the key in the TV's IP control menu. No such menu? Then this TV has no Wi-Fi control: use infrared or Bluetooth from an Android phone. |
| Infrared does nothing | Not every Android phone has a sender. Point the top edge at the TV from about two metres. The codes may be for another model: ask the skill to check them. |
| Bluetooth will not connect | Close other remote apps on the phone. Remove the phone from the TV's Bluetooth list and pair again. |
| iPhone app no longer opens | The 7 days are over. Sign it again with the same tool. |

Still stuck? Open an [issue](https://github.com/adnan-rafid/open-remote/issues) with the TV's model, your phone and
what the app says. Leave out passwords, keys and addresses.
