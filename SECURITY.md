# Security

## Report a problem

Please write to <reachout@dhivalabs.com> rather than opening a public issue, so that a fix can reach
people before the details do. Say which version you used and how to see the problem. Please do not
attach real documents.

Fixes go into the newest version only.

## How AquaScan protects documents

- **At rest:** documents, the photos of a scan in progress and upload records are encrypted with
  AES-256-GCM in chunks. Every file has its own key, derived from a library key that only the
  phone's Android Keystore can unwrap. A file that was changed inside or cut short is refused. File
  names, dates and sizes are neither encrypted nor checked: who can write to AquaScan's private
  storage could exchange whole files or replace one with an ordinary PDF. Readable copies
  exist only for a moment: a PDF that is being made, shown, shared or opened lies in a file without
  a name that vanishes when it is closed, and the camera library writes each photo to the app's
  private cache before AquaScan encrypts it. The code is in
  [`shared/.../vault`](shared/src/jniMain/kotlin/com/dhivalabs/aquascan/core/vault).
- **On the network:** the offline build has no internet permission. The cloud build talks only to
  Google, over HTTPS, and only after you connect. See [docs/GOOGLE_DRIVE.md](docs/GOOGLE_DRIVE.md).
- **On the screen:** Android's app switcher, screenshots and screen recordings do not show documents.
- **Between apps:** another app can read a document only when you share it or open it there.
- **In the build:** `scripts/check-apk.py` refuses an APK with an unexpected permission, component,
  file or library, and `scripts/check-secrets.sh` finds keys, photos and documents in the repository
  and, as a pre-commit hook, before they get there. Text
  recognition models, Gradle, the CI actions and the Python tools are pinned by hash; Android and
  Kotlin libraries are pinned by version and come from Google's and Maven Central's servers.

What it does not protect against: someone who has your unlocked phone, a phone with a compromised
operating system, and copies you share or save outside AquaScan. On Android 8 to 10 without security
updates, a malicious app can still show a screen of its own in place of AquaScan's; AquaScan's files
stay closed to it.
