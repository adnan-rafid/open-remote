# iPhone: build and install

Building needs macOS with Xcode 16 or later. Without a Mac, GitHub builds it.

**On a Mac:** `bash ios/build.sh` writes `ios/OpenRemote.ipa`. Or open `ios/OpenRemote.xcodeproj`, choose your
Apple ID under Signing, change the bundle id to one of your own and press Run with the phone connected.

**Without a Mac:** make your own copy of the repository on GitHub, open its Actions tab, choose **iphone**,
Run workflow, and download `OpenRemote.ipa` from the finished run. The TV can be added in the app afterwards. To
build a TV file in, the copy must be **private**, because the file holds the TV's home address: then
`git add -f my-tvs`.

**Install without the App Store:** the IPA is not signed. The person signs it with their own Apple ID using
Sideloadly, AltStore or SideStore. They type their Apple ID into that program themselves; never ask for it.

- Free Apple ID: the app stops after 7 days until it is signed again, and at most 3 such apps can be installed.
- Paid developer account: lasts a year.
- iOS 16 and later: turn on Developer Mode in Settings, Privacy & Security. Then trust the certificate in
  Settings, General, VPN & Device Management.

On the first scan the phone asks to allow Local Network. It must be allowed, or no TV is found.
