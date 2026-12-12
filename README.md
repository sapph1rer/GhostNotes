<div align="center">

<img src="docs/logo.png" width="140" alt="GhostNotes logo">

# GhostNotes

**Private notes that stay on your phone.**

Encrypted, fully offline note-taking for Android.<br>
No account. No cloud. No ads. No tracking. No internet permission.

[![Release](https://img.shields.io/github/v/release/sapph1rer/GhostNotes?label=download&color=2ea44f)](https://github.com/sapph1rer/GhostNotes/releases/latest)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3ddc84?logo=android&logoColor=white)
![Rust](https://img.shields.io/badge/core-Rust-b7410e?logo=rust&logoColor=white)
![Kotlin](https://img.shields.io/badge/UI-Jetpack%20Compose-7f52ff?logo=kotlin&logoColor=white)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

[**Download**](#-download) · [Features](#-features) · [Security](#-security-design) · [Build](#-build-from-source) · [ภาษาไทย](#-ภาษาไทย)

</div>

---

## 📱 Screenshots

| Lock screen | Notes | Editor |
|:---:|:---:|:---:|
| <img src="docs/screenshots/start.jpg" width="240" alt="Lock screen"> | <img src="docs/screenshots/main.jpg" width="240" alt="Note list"> | <img src="docs/screenshots/editor.jpg" width="240" alt="Note editor"> |

| Settings | About |
|:---:|:---:|
| <img src="docs/screenshots/settings.jpg" width="240" alt="Security and privacy settings"> | <img src="docs/screenshots/about.jpg" width="240" alt="About GhostNotes"> |

## 🤔 Why GhostNotes?

Most note apps keep your text on someone else's server. GhostNotes does the opposite:

- **It cannot go online.** The app does not ask for the internet permission, so Android itself blocks any connection.
- **Everything is encrypted.** Titles, text, tags, dates, notebook names and attachments are all encrypted with a key that only your password opens.
- **No one can reset your password**, including the developer. Your recovery phrase is the only other way in.
- **You can check all of this.** The app is open source.

## ✨ Features

### 📝 Writing and organising
- Markdown editor with preview: headings, bold, italic, strikethrough, tables, code blocks with syntax highlighting
- Checklists you can tick in the preview
- Notebooks, tags, stars, sorting and a trash bin
- Press and hold to select several notes, then star, tag, move, share or trash them together
- Read-only notes to prevent accidental edits
- Search that runs only on your device, over notes decrypted in memory

### 🔐 Protection
- Master password, plus optional fingerprint, face or screen-lock unlock
- A separate password for any notebook you want to protect further
- Auto-lock (now, 1, 5 or 15 minutes), lock when the screen turns off, and a one-tap panic lock
- Text copied from a note is marked sensitive and cleared after 15–60 seconds
- Screenshots and screen recording are blocked unless you allow them
- Encrypted attachments (images, PDF or any file up to 64 MB); images and PDFs (Android 11+) open inside the app

### 🔁 Backup, restore and sharing
- **Export** the whole vault as one encrypted file, or selected notes as QR codes
- **Import** from a file or by scanning QR codes, with the camera or from a photo
- **Test a backup** to confirm every note and file in it can be decrypted
- Share notes as a password-protected `.gnote` file
- 12-word recovery phrase in case you forget your master password

### 🎨 Comfort
- Light, dark or system theme
- English, ไทย, Русский, Español

## 📥 Download

1. Open [**Releases**](https://github.com/sapph1rer/GhostNotes/releases/latest) and download the `.apk` file.
2. Open it on your phone and allow installation from your browser or file manager when Android asks.
3. Create your master password, then **write down your recovery phrase** and keep it offline.

Requires Android 8.0 or newer, on a 64-bit ARM phone (or an x86_64 emulator).

**Check that the APK is genuine** (optional): the SHA-256 of the signing certificate is

```
c42d41cbbc6790810ed8c123957877dc5fa15fd9e2037663c4c7488d9d90058b
```

and you can read it from your download with `apksigner verify --print-certs GhostNotes-v0.1.0.apk`.

## 🛡 Security design

```
Master password ──Argon2id──▶ KEK ──wraps──▶ Data key ──wraps──▶ Notebook keys ──▶ notes & files
```

| Area | How it works |
|---|---|
| Key derivation | Argon2id, 64 MiB, at least 3 passes (tuned to about 0.7 s on your device), 4 lanes |
| Encryption | AES-256-GCM with a fresh random nonce on every write. Each record is bound to its row, so records cannot be swapped or moved |
| Locked notebooks | The notebook key is wrapped only by that notebook's password |
| Storage | SQLite with `secure_delete`. Only row counts, sizes and random ids are visible |
| Wrong passwords | 5 free attempts, then a wait that doubles from 30 seconds up to 1 hour |
| Recovery | 12 words from the EFF list (about 155 bits). Notebook passwords cannot be recovered |
| Biometrics | A second copy of the data key, locked in Android Keystore (StrongBox when the phone has it) |
| Backup files | Argon2id + AES-256-GCM, with the file header authenticated |
| Memory | Keys are pinned in RAM and wiped after use; decrypted notes are wiped on lock |
| Android hardening | No internet permission, overlay and tapjacking protection, autofill excluded, keyboard asked not to learn, excluded from cloud backup, no recent-apps preview (Android 13+) |

The camera permission is used only to scan QR codes.

### Known limits

GhostNotes has **not had an independent security audit**. Please also know:

- Android, the screen toolkit and your keyboard keep their own copies of text you view or type, which the app cannot wipe.
- A keyboard that ignores the incognito request may still learn your words.
- Changing the phone's clock forward can shorten the wrong-password wait.
- Changing the master password does not replace the data key. Someone who already has an old copy of the vault and the old password can still open that copy.
- A rooted or compromised phone can defeat any app's protection.

Found a security problem? Please do not post the details in a public issue. Open an issue that only asks for a private way to contact the maintainer.

## 🔧 Build from source

You need Android Studio (SDK and NDK) and Rust:

```powershell
rustup target add aarch64-linux-android x86_64-linux-android
```

Build the Rust core (the script is for Windows PowerShell):

```powershell
.\android\build-rust.ps1
```

Point Java at Android Studio's runtime:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
```

Build the app:

```powershell
.\android\gradlew.bat -p android assembleDebug
```

Run the tests:

```powershell
cargo test --workspace
```

To sign a release build, add `android/keystore.properties` with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Never commit it.

### Project layout

```
crates/core   Rust: encryption, vault, recovery phrase, backup, sharing
crates/ffi    UniFFI bridge to Kotlin, Markdown parser, QR codes
android/      Kotlin + Jetpack Compose app
```

## 🤝 Contributing

Issues and pull requests are welcome. Please run `cargo test --workspace` before opening a pull request, and never include real passwords or notes in bug reports or screenshots.

## 🇹🇭 ภาษาไทย

**GhostNotes** คือแอปจดบันทึกบน Android ที่เข้ารหัสทุกอย่างและทำงานออฟไลน์ทั้งหมด ไม่ต้องสมัครบัญชี ไม่มีคลาวด์ ไม่มีโฆษณา และไม่ขอสิทธิ์อินเทอร์เน็ต

**เริ่มใช้งาน**
1. ดาวน์โหลดไฟล์ `.apk` จากหน้า [Releases](https://github.com/sapph1rer/GhostNotes/releases/latest) แล้วติดตั้ง
2. ตั้งรหัสผ่านหลัก (master password)
3. จดวลีกู้คืน 12 คำลงกระดาษและเก็บไว้ให้ดี ถ้าลืมรหัสผ่านและทำวลีหาย จะไม่มีใครกู้ข้อมูลให้ได้

**ทำอะไรได้บ้าง:** เขียนโน้ตแบบ Markdown, จัดสมุด/แท็ก/ดาว, ล็อกสมุดด้วยรหัสแยก, ปลดล็อกด้วยลายนิ้วมือ, แนบไฟล์แบบเข้ารหัส, สำรองและกู้คืนข้อมูล, ส่งโน้ตผ่าน QR code และเลือกใช้ภาษาไทยในแอปได้

**ข้อควรรู้:** แอปยังไม่ผ่านการตรวจสอบความปลอดภัยจากหน่วยงานภายนอก

## 📄 License

[MIT](LICENSE) © 2026 sapphire!

The password-strength check and recovery phrases use the [EFF long wordlist](https://www.eff.org/dice) (CC BY 3.0 US). Third-party libraries keep their own licenses.
