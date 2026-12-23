# AquaScan privacy policy

*Last updated 22 December 2026*

AquaScan is a free, open-source document scanner by Dhiva Labs. It turns photos of pages into
PDFs on your device. This policy explains what it does with your data, including Google user
data when you connect Google Drive. The general Dhiva Labs policy is at
<https://dhivalabs.com/privacy.html>.

## On your device

Scanning, page detection, image cleanup, text recognition (OCR) and PDF creation all run on
your device. AquaScan has no account, no ads, no analytics and no telemetry. Your photos and
documents stay in AquaScan's private app storage until you share them, save them elsewhere or
upload them.

Saved PDFs are encrypted with AES-256-GCM, and so is everything AquaScan keeps of a scan in
progress: its photos, its edits, and text you have open on the Text screen. The key is
protected by your phone's secure storage (the Android Keystore) and never leaves the phone, so
a copy of AquaScan's files cannot be read anywhere else. Document names, dates and sizes are
not encrypted. If a phone's secure storage does not work, AquaScan saves the scan unencrypted
rather than losing it, tells you so, and tries again whenever you save a scan or start AquaScan. A
PDF you share, open in another app, save elsewhere or upload is an ordinary, readable PDF there.

While you take a photo, and while a document is shown, shared or opened, a readable copy exists in
AquaScan's private storage for a moment. It is deleted right away, or at the next start if the phone
stops in between.

Because the key stays on the phone, uninstalling AquaScan, clearing its data or resetting the
phone deletes your documents for good, and AquaScan keeps itself out of phone backups. In rare
cases a phone loses the keys in its secure storage, for example after a failed system update; then
nobody can open the documents either. Save or share a copy of anything you want to keep.

A scan in progress is kept until you save or discard it, also when AquaScan is closed. Then its
photos are deleted, including those of pages you removed.

The **offline** build (F-Droid, and the default build) has no internet permission at all, so
nothing can leave your device.

## Google Drive (cloud build only, optional)

### The one permission it asks for

When you choose *Connect* in AquaScan's Drive settings, AquaScan requests a single Google
permission, `https://www.googleapis.com/auth/drive.file`. It lets AquaScan see, create and
update only the files and folders AquaScan itself creates in your Drive. AquaScan cannot see
any other file in your Drive.

### What it accesses

- The PDFs you upload, and, while *Upload new PDFs automatically* is on, those you save after
  connecting. You can switch this off before you connect. Documents that were on the phone before
  are uploaded only when you ask for it. If the connection ends without *Disconnect*, for instance
  because you remove AquaScan in your Google account, what you save after that waits, and is uploaded
  when you connect the same account again. The Drive settings say how many documents wait, and let
  you keep them on the phone.
- The copies it creates in a folder named AquaScan in your Drive, with their names, sizes and
  checksums, which it uses to confirm an upload is complete.
- The number Google uses for your Drive account, to notice when you connect a different one. It
  does not ask for your name or email address.

### Where your data goes

Directly between your device and Google's servers. Dhiva Labs runs no server for AquaScan and
never receives your documents, file names, sign-in tokens or any other Google user data.

### What is stored on your device

- Your Google sign-in token and, if you use your own Google Cloud client, its secret, encrypted
  with a key held in your device's Android Keystore.
- An encrypted record of your uploads: document names, sizes, checksums, their ids in Drive and the
  addresses of unfinished uploads.
- The number of your Drive account and the id of the AquaScan folder.

All of it stays on your device and is sent to nobody but Google.

### No sharing or other use

AquaScan does not sell, share or transfer Google user data to anyone, does not use it for
advertising, and does not use it to develop, improve or train AI or machine-learning models.

### Removing access

Choose *Disconnect* in AquaScan's Drive settings, or revoke access at any time at
<https://myaccount.google.com/permissions>. *Disconnect* deletes the sign-in from the phone at once
and asks Google to end it, which ends it on all your devices; if Google cannot be reached, AquaScan
tells you. Disconnecting, deleting a document in AquaScan or uninstalling AquaScan never deletes
anything from your Drive.

### Limited Use

AquaScan's use and transfer to any other app of information received from Google APIs will
adhere to the
[Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy),
including the Limited Use requirements.

## Contact

Questions: <reachout@dhivalabs.com> · Dhiva Labs, Chennai, India
