# Upload to your own Google Drive

The Android app comes in two builds from the same code:

| Build | Network | Where it ships |
| --- | --- | --- |
| `offline` | None. The app has no `INTERNET` permission (CI checks it in the finished APK). | F-Droid, and the default build |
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
- **Retry with backoff:** 5 s, 10 s, 20 s … up to 15 minutes. Without a network it goes on for as
  long as it takes; after 10 other failures the document shows why, and *Upload to Drive* tries
  again. Android 15 and later keep apps in the background off the network, so uploads that stopped
  for that reason go on when AquaScan is opened again.
- **Proof:** an upload counts as done only when Drive's `md5Checksum` matches the document. The
  record of it is dropped when the document is saved again or deleted, or another Google account is
  connected, so "Uploaded to Drive" never speaks of a different file.
- **Tokens:** the refresh token is encrypted with an AES-256-GCM key held in the Android
  Keystore. *Disconnect* deletes it from the phone first, then revokes it at Google, and says so
  when Google could not be reached. Google then ends the access of AquaScan on all your devices. A
  sign-in that you cancel after approving it in the browser is only forgotten, so as not to do that;
  AquaScan stays on the list at <https://myaccount.google.com/permissions> until you remove it.
- **Upload records** are encrypted like the documents, and nothing about uploads is logged. If the
  phone loses the key, new records start and the old ones are taken up again should they ever open.
- **Auto-upload:** on by default (the switch is there before you connect). It covers only PDFs saved
  after connecting. Older documents are uploaded one by one with *Upload to Drive* or together
  with *Upload all documents now*. One that you asked for before connecting goes to the account you
  connect. When Google ends the access, new scans wait for the same account to come back; they are
  not sent to a different one. Before you connect, the dialog says how many documents wait, and
  *Don't upload them* (*it* for a single one) keeps them on the phone. Uploads also use mobile data.
- **Stopping:** *Cancel upload* in a document's menu, switching auto-upload off, deleting a document
  and *Disconnect* count at once, also while a request to Google hangs. When Google has all of a
  document already, it stays in Drive.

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

### Known limits of this client

- **Anyone can use it.** The ID and secret can be read from any copy of the app, so another program
  can show Google's consent page under AquaScan's name. If a user approves it there, that program can
  open the files AquaScan uploaded (`drive.file` is granted per client). PKCE does not prevent this;
  no installed app can. Approve the consent page only when you just tapped *Connect* in AquaScan.
- **Google's policies prefer another type.** They ask for a client of the type that best matches the
  platform, and Google calls the loopback redirect deprecated for mobile client types. The supported
  way on Android needs Google Play Services, which would exclude F-Droid and de-Googled phones. If
  Google ever refuses the Desktop client on phones, a Play-only build would need that library, and
  everyone else can use a client of their own.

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

First fetch the text recognition models, see the [README](../README.md#build-and-test).

```sh
./gradlew :androidApp:assembleCloudDebug     # with Drive upload
./gradlew :androidApp:assembleOfflineDebug   # no network at all
```
