# GhostNotes

Offline encrypted notes for Android. No account, no cloud, no internet permission, no analytics.
A Rust core does all cryptography; the UI is Kotlin + Jetpack Compose.

```
crates/core   Rust: vault, keys, recovery phrase, backup, sharing (tested on the desktop)
crates/ffi    UniFFI bridge to Kotlin, plus the Markdown parser (pulldown-cmark)
android/      Kotlin + Jetpack Compose app
```

## Features

- Notebooks, each with its own key; any notebook can also be locked with its own password
- Markdown editor and preview: headings, bold/italic/strike, code blocks with syntax highlighting, tables, checklists you can tick in preview
- Tags, starred notes, trash, sort, private search (runs only over notes decrypted in memory)
- Encrypted attachments (images, PDF, any file up to 64 MB). Images and PDFs (Android 11+) open in-app from memory; saving a plain copy needs a confirmation
- Biometric unlock through BiometricPrompt + Android Keystore (StrongBox when present)
- 12-word recovery phrase, shown once (24-word phrases from earlier builds still work)
- Encrypted backup export, backup test (decrypts every note and file) and restore
- Encrypted sharing of one or many notes, as a password-protected `.gnote` file or a series of QR codes (text only) scanned with the camera
- Press and hold to select notes, then star, tag, move, share or trash them together
- Read-only notes, secure clipboard (flagged sensitive, cleared after 15–60 s), panic lock
- Light, dark or system theme; English, Thai, Russian and Spanish

## Security design

| | |
|---|---|
| Keys | Master password → Argon2id (64 MiB, ≥3 passes tuned to ~0.7 s, 4 lanes) → KEK → wraps the random data key (DEK) → DEK wraps each notebook key (NK). A locked notebook's NK is wrapped only by Argon2id(notebook password) |
| Encryption | AES-256-GCM, fresh random 96-bit nonce per write (OS CSPRNG). The associated data binds each blob to its row (kind, id, notebook/note), so rows can't be swapped or moved |
| Storage | SQLite with `secure_delete`; note title, body, tags, dates, notebook names and attachment names live only inside encrypted CBOR blobs. Visible: row counts, sizes, random ids |
| Throttling | 5 free wrong passwords, then 30 s doubling to 1 h |
| Recovery | 24 EFF words (310 bits) → SHA-256 → key that wraps a copy of the DEK. Notebook passwords can't be recovered |
| Biometrics | Only an extra Keystore-wrapped copy of the DEK; the key needs a fresh strong biometric/screen-lock check per use and is reset when biometrics change |
| Files | Backup and share files: magic + Argon2id params + salt, then AES-256-GCM with the whole header as associated data. Backups need the master password |
| Memory | Keys are pinned (`mlock`) and wiped on drop; decrypted notes are zeroized on lock |
| Android | No `INTERNET` permission (the camera is used only to scan QR shares), `FLAG_SECURE`, no recents thumbnail, tapjacking filter, incognito keyboard flag, excluded from cloud backup and device transfer, auto-lock and lock on screen off |

Known limits: the JVM, Compose and the keyboard keep their own copies of text you view or type, and GhostNotes can't wipe those. Keyboards that ignore the incognito flag may still learn words.

## Build

Needs the Android SDK and NDK, plus `rustup target add aarch64-linux-android x86_64-linux-android`.

```powershell
android\build-rust.ps1
```

Then open `android/` in Android Studio, or `android\gradlew.bat assembleDebug` with `JAVA_HOME` set to Android Studio's `jbr`.
Release signing reads `android/keystore.properties` (storeFile, storePassword, keyAlias, keyPassword) if present.

Tests:

```powershell
cargo test --workspace
```
