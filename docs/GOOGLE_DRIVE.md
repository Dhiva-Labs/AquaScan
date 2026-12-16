# Upload to your own Google Drive

The Android app comes in two builds from the same code:

| Build | Network | Where it ships |
| --- | --- | --- |
| `offline` | None. The merged manifest has no `INTERNET` permission (CI checks it). | F-Droid, and the default build |
| `cloud` | `INTERNET`, used only for Google sign-in and Drive upload after you connect | Google Play, test APKs |

Cloud code lives in `androidApp/src/cloud`; the offline build gets a stub
(`androidApp/src/offline`) and cannot reach the network at all.

## How it works

It copies [CloudDrop](https://github.com/Dhiva-Labs/CloudDrop)'s approach:

- **Sign-in:** the system browser, a loopback redirect to `127.0.0.1` and PKCE.
  No Google Play Services and no Google libraries, so it works on de-Googled phones.
- **Least privilege:** the only scope is `drive.file`. AquaScan sees only the files it
  uploaded, never the rest of your Drive.
- **Where:** `My Drive › AquaScan`, created on first upload.
- **Upload-only:** nothing in Drive is ever deleted or overwritten. Deleting a document in
  AquaScan leaves its Drive copy alone; disconnecting keeps your files there.
- **Resumable:** 8 MiB chunks in a Drive resumable session. The session is saved, so an
  upload continues after a network drop or an app restart.
- **Retry with backoff:** 5 s, 10 s, 20 s … up to 15 minutes, for up to 10 tries; then the
  document shows "Upload failed" and *Upload to Drive* tries again.
- **Proof:** an upload counts as done only when Drive's `md5Checksum` matches the file.
- **Tokens:** the refresh token is encrypted with an AES-256-GCM key held in the Android
  Keystore. *Disconnect* revokes it at Google and deletes it.
- **Auto-upload:** on by default once you connect (switch in the Drive dialog). Nothing is
  uploaded before you connect.

Files go straight from the phone to Google. Dhiva Labs runs no server for this.

## The OAuth client

Like CloudDrop, AquaScan uses a Google OAuth client of type **Desktop app** (the type that
allows the loopback redirect; Android-type clients are tied to one signing key, which would
break F-Droid and self-built APKs). Its ID and secret are compiled into the cloud build:

- **Local builds** (how release and test APKs are made, like CloudDrop's packages): run
  `./scripts/set-oauth-client.sh ~/Downloads/client_secret_….json` once. It writes
  `oauth-client.env` at the repository root, which is gitignored, so the public repository never
  holds the client.
- The environment variables `AQUASCAN_GOOGLE_CLIENT_ID` / `AQUASCAN_GOOGLE_CLIENT_SECRET`, or the
  Gradle properties `aquascan.google_client_id` / `aquascan.google_client_secret`, override it.
- CI builds have no client unless the repository secrets of the same names are set.

The client lives in the Google Cloud project "AquaScan" (Desktop client "AquaScan app",
scope `drive.file` only, published).

As Google's docs say for installed apps, this "secret" is not confidential. Builds without
a client (forks, source builds) ask the user for their own in the Drive dialog
(*Use my own Google Cloud client*).

### Creating the client (once)

1. Google Cloud Console → a project for AquaScan → **APIs & Services → Library** → enable
   **Google Drive API**.
2. **OAuth consent screen**: app name "AquaScan", support email, the privacy policy URL, and
   the scope `https://www.googleapis.com/auth/drive.file` (a non-sensitive scope, so no
   security assessment). Publish it to *In production*; while it is in *Testing*, only listed
   test users can sign in and their tokens expire after 7 days.
3. **Credentials → Create credentials → OAuth client ID → Desktop app**.
4. Download its JSON and run `./scripts/set-oauth-client.sh` on it.

## Build it

```sh
./gradlew :androidApp:assembleCloudDebug     # with Drive upload
./gradlew :androidApp:assembleOfflineDebug   # no network at all
```
