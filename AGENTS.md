This project makes phone remote apps for people's own TVs. If the person wants a remote for their TV, follow
[.claude/skills/open-remote/SKILL.md](.claude/skills/open-remote/SKILL.md).

- `spec/`: the TV file format and key names shared by everything
- `tvs/`: example TV files (addresses are documentation addresses, not real ones)
- `tools/`: find, check, pair and test a TV from a computer; tests with fake TVs
- `android/`: the Android app (plain Android SDK, no Gradle)
- `ios/`: the iPhone app (SwiftUI, no packages)

Tests: `cd tools && python -m unittest discover -s tests -t .`

Never commit `my-tvs/`, `release.keystore`, `keystore.password` or anything from `~/.open-remote`.
