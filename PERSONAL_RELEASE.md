# Personal release channel

- Android application ID: `e7.gearscan.personal` (never change for updates).
- App name: E7 Gear Personal.
- Increase `appVersion` in gradle.properties for every new release.
- The GitHub Actions workflow produces an **unsigned release APK**, checks its application ID,
  version and CPU libraries, and runs regression tests. No signing secret is present here.
- Sign the release outside GitHub with the same privately backed-up key (alias `e7gear`).
- Verify the signed APK with Android SDK apksigner, including the certificate SHA-256:
  `518fba10a4412a5892438530fcd3f8460cc61647e0952dc57e39df144978c12b`.
- Never sign a new personal release with a replacement key, a CI debug key, or the upstream key.
- The previous debug forks have different application IDs and certificates. Export a full backup
  before moving from them. Once the personal release is installed, an update with a greater
  versionCode and the same certificate installs over it and preserves Android app data.
- Real account exports and signing material must never be committed to this repository.
