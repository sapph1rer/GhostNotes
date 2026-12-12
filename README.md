<div align="center">

<img src="docs/logo.png" width="128" alt="GhostNotes logo">

# GhostNotes

**Your notes, encrypted, on your phone only.**

An offline, open-source note app for Android. No account, no cloud, no ads, no tracking.

[![Latest release](https://img.shields.io/github/v/release/sapph1rer/GhostNotes?label=download&color=4c6ef5)](https://github.com/sapph1rer/GhostNotes/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-green.svg)](LICENSE)
![Platform](https://img.shields.io/badge/platform-Android%208%2B-blue)
![Built with Rust and Kotlin](https://img.shields.io/badge/built%20with-Rust%20%2B%20Kotlin-orange)

[Download](#download) · [Features](#features) · [Security](#security) · [Build from source](#build-from-source)

</div>

<p align="center">
  <img src="docs/screenshots/start.jpg" width="19%" alt="Lock screen with biometric unlock">
  <img src="docs/screenshots/main.jpg" width="19%" alt="Note list with a starred, tagged note">
  <img src="docs/screenshots/editor.jpg" width="19%" alt="Markdown editor">
  <img src="docs/screenshots/settings.jpg" width="19%" alt="Security and privacy settings">
  <img src="docs/screenshots/about.jpg" width="19%" alt="About dialog">
</p>

## Why GhostNotes

Many note apps ask you to sign in and keep your writing on their servers. GhostNotes doesn't have servers.

- **Offline by design.** The app has no internet permission. Your notes are encrypted on your device and stay there.
- **Nothing readable on disk.** Titles, text, tags, dates, notebook names and attachments are all encrypted.
- **Yours to move.** Make an encrypted backup whenever you like and restore it on another phone.
- **Open source.** Read it, build it, change it.

## Download

Get `GhostNotes-v<version>.apk` from the [latest release](https://github.com/sapph1rer/GhostNotes/releases/latest), open it and allow installing from that source when asked. It needs Android 8.0 or newer on a 64-bit ARM device (x86_64 emulators also work).

To check your download, compare it with the SHA-256 in the release notes, or run `apksigner verify --print-certs` on it. The signing certificate's SHA-256 is:

```
c42d41cbbc6790810ed8c123957877dc5fa15fd9e2037663c4c7488d9d90058b
```

## Getting started

1. Create a **master password**. A passphrase of several random words is a good choice; the app can suggest one.
2. Write the 12-word **recovery phrase** on paper. It is shown once, when the vault is created.
3. Write your first note. Turn on biometric unlock in Settings if you want it.
4. Make a **backup** (Settings > Export > File) and keep it somewhere other than this device.

> [!IMPORTANT]
> Nobody can reset your password for you. If you lose both the master password and the recovery phrase, your notes are gone.

## Features

### Writing
- Markdown editor and preview: headings, emphasis, tables, highlighted code blocks, checklists you can tick
- Attachments up to 64 MB each, encrypted; images and PDFs (Android 11+) open inside the app
- Read-only notes
- Templates for Wi-Fi, logins, cards, recovery codes and checklists
- Import `.md` and `.txt` files from other apps

### Organising
- Notebooks, tags, stars, sorting and a trash bin
- Press and hold to select several notes and act on them together
- Search over notes decrypted in memory; no index is written to disk

### Locking
- Unlock with the master password, or with your screen lock (PIN, pattern, password; Android 11+), fingerprint or face. Face unlock works only where the phone rates it "strong"
- **Duress password:** typed at the lock screen, it erases everything and opens an empty vault
- A separate password for any notebook
- Auto-lock, lock when the screen turns off, and a one-tap lock button
- Copied note text is marked sensitive and cleared after 15 to 60 seconds

### Backup and sharing
- Automatic encrypted backup to a folder you choose, keeping the last 7 days
- Encrypted backup file, with a **backup test** that decrypts every note and file without restoring
- Restore replaces the vault only after the backup's password has been checked
- Send selected notes as a password-protected `.gnote` file
- Or as encrypted QR codes (text only), read with the camera or from a photo

### Appearance and languages
Light, dark or system theme. English, ไทย, Русский, Español.

## Security

```
master password ── Argon2id ──> key-encryption key ──> data key ──> notebook keys ──> notes and files
```

| | |
|---|---|
| Master password | Argon2id (64 MiB, 4 lanes; the number of passes is tuned to your device, at least 3) unlocks a random data key |
| Encryption | AES-256-GCM with a fresh nonce on every write, bound to its row, so records can't be swapped |
| Locked notebooks | The notebook key is wrapped only by that notebook's password, which cannot be recovered |
| Recovery and biometrics | Each holds its own encrypted copy of the data key; the biometric copy is protected by Android Keystore |
| Wrong passwords | 5 free attempts, then a wait that doubles from 30 seconds up to 1 hour. Moving the clock forward does not shorten it |
| Password change | Replaces the data key and notebook keys and issues a new recovery phrase |
| Memory | Keys are wiped on lock and kept out of swap where the system allows |
| Screen | Screenshots and screen recording are blocked unless you allow them |
| Android | No cloud backup or device transfer, no autofill, overlay protection, keyboard asked not to learn |
| Network | None. The camera permission is used only to scan QR codes |

### Know the limits
- **GhostNotes has not had an independent security audit.**
- Someone who copies the vault file can keep guessing the password, whatever the app's wait says. A long password is your real protection.
- The vault file reveals how many records it holds and roughly how large they are, not what they say.
- Changing the master password cannot reach copies made earlier: an old backup still opens with the old password.
- The duress password does not protect you if someone can unlock with your fingerprint, face or screen lock. It also does not touch backups stored elsewhere.
- Android and your keyboard keep copies of typed text that GhostNotes cannot wipe.
- A rooted or infected device can get past these protections.

Found a security problem? Please don't post the details in a public issue; open an issue asking for a private contact first.

## Build from source

```
crates/core      Rust: vault, crypto, recovery, backup, sharing
crates/ffi       UniFFI bridge to Kotlin, Markdown parser, QR codes
android/         Kotlin + Jetpack Compose app
```

You need the Android SDK and NDK, Rust, and `rustup target add aarch64-linux-android x86_64-linux-android`. Set `JAVA_HOME` to Android Studio's `jbr` folder. The Rust build script is for Windows PowerShell:

```powershell
android\build-rust.ps1
```

```powershell
cd android; .\gradlew.bat assembleDebug
```

Use `assembleRelease` for a release build. It is signed only if `android/keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) exists.

**Tests** (vault lifecycle, tamper detection, recovery, backups, sharing):

```powershell
cargo test --workspace
```

## Contributing

Issues and pull requests are welcome. Run `cargo test --workspace` before sending one. Android UI text lives in `android/app/src/main/java/app/ghostnotes/Strings.kt`, keyed by its English wording; better translations are very welcome. Never attach real notes or passwords to an issue.

## License

[MIT](LICENSE).

Third-party material: [EFF long wordlist](https://www.eff.org/dice) (CC BY 3.0), common-password list from [SecLists](https://github.com/danielmiessler/SecLists) (MIT). Other libraries keep their own licenses.
