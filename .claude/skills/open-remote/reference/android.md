# Android: build and install

Needs JDK 17 or later, Python 3, and the Android SDK with `build-tools;35.0.0` and `platforms;android-35`
(Android Studio's SDK Manager, or `sdkmanager`). Set `ANDROID_HOME` if the SDK is in an unusual place.
On Windows run the script in Git Bash.

```
bash android/build.sh
```

It checks the files in `my-tvs`, builds them into the app and writes `android/open-remote.apk`. The first build
makes `release.keystore` and `keystore.password` in `android`. **Tell the person to back up both and never publish
them.** Without them an update cannot be installed over the old app.

Install, one of these:
- `adb install -r android/open-remote.apk` with the phone connected and USB debugging on.
- Send the APK to the phone and open it. Android asks to allow installs from that app.

TV files built into the app are only read on its first start. Later, add a file in the app: tap the TV's name,
Add a TV, Open a TV file.

Bluetooth: first pair the phone with the TV in the phone's own Bluetooth settings, then hold **BT** in the app and
choose the TV. Only one app on a phone can be the Bluetooth remote at a time.
