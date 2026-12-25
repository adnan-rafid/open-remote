#!/usr/bin/env bash
# Builds OpenRemote.ipa, unsigned: Sideloadly, AltStore or SideStore sign it with your Apple ID.
# Needs a Mac with Xcode 16 or later, or the "iphone" workflow on GitHub. "build.sh simulator" builds for the simulator.
set -euo pipefail
cd "$(dirname "$0")"
rm -f OpenRemote/tvs/*.json
if ls ../my-tvs/*.json >/dev/null 2>&1; then
  python3 ../tools/tv.py check ../my-tvs/*.json
  cp ../my-tvs/*.json OpenRemote/tvs/
fi
rm -rf build
if [ "${1:-}" = simulator ]; then
  xcodebuild -project OpenRemote.xcodeproj -scheme OpenRemote -configuration Debug -sdk iphonesimulator \
    -destination 'generic/platform=iOS Simulator' -derivedDataPath build -quiet build
  echo "Built build/Build/Products/Debug-iphonesimulator/OpenRemote.app"
  exit
fi
xcodebuild -project OpenRemote.xcodeproj -scheme OpenRemote -configuration Release -sdk iphoneos \
  -destination 'generic/platform=iOS' -derivedDataPath build -quiet CODE_SIGNING_ALLOWED=NO build
mkdir -p build/Payload
cp -R build/Build/Products/Release-iphoneos/OpenRemote.app build/Payload/
(cd build && zip -qry ../OpenRemote.ipa Payload)
echo "Built $(pwd)/OpenRemote.ipa"
