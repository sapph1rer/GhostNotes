//! Password-sealed files: vault backups and shared notes.
//!
//! Layout: magic (8) | Argon2id params (12) | salt (16) | AES-256-GCM(nonce | ciphertext | tag).
//! The whole header is the associated data, so any changed byte, truncation or swapped params fails to open.

use std::path::Path;

use serde::{Deserialize, Serialize};
use zeroize::Zeroizing;

use crate::crypto::{self, derive_key, random, seal, KdfParams};
use crate::vault::Counts;
use crate::{from_cbor, to_cbor, Error, Result, Vault};

const BACKUP: &[u8; 8] = b"GNBACK01";
const SHARE: &[u8; 8] = b"GNSHAR01";
const HEADER: usize = 8 + 12 + 16;

fn seal_file(magic: &[u8; 8], password: &str, plaintext: &[u8]) -> Result<Vec<u8>> {
    let salt = random::<16>();
    let kdf = KdfParams::calibrate();
    let mut out = [magic.as_slice(), &kdf.to_bytes(), &salt].concat();
    let key = derive_key(password, &salt, kdf)?;
    let ct = seal(&key, plaintext, &out);
    out.extend(ct);
    Ok(out)
}

fn open_file(magic: &[u8; 8], password: &str, b: &[u8]) -> Result<Zeroizing<Vec<u8>>> {
    if b.len() < HEADER || &b[..8] != magic {
        return Err(Error::Format);
    }
    let key = derive_key(password, &b[20..HEADER], KdfParams::from_bytes(&b[8..20])?)?;
    crypto::open(&key, &b[HEADER..], &b[..HEADER])
}

#[derive(Serialize, Deserialize)]
struct SharedFile {
    name: String,
    mime: String,
    #[serde(with = "serde_bytes")]
    data: Vec<u8>,
}

#[derive(Serialize, Deserialize)]
struct Shared {
    title: String,
    body: String,
    tags: Vec<String>,
    files: Vec<SharedFile>,
}

impl Drop for Shared {
    fn drop(&mut self) {
        use zeroize::Zeroize;
        self.title.zeroize();
        self.body.zeroize();
        self.files.iter_mut().for_each(|f| f.data.zeroize());
    }
}

impl Vault {
    /// The encrypted vault, sealed once more under the master password (asked again on purpose).
    pub fn export_backup(&mut self, password: &str) -> Result<Vec<u8>> {
        self.password_key(password)?;
        seal_file(BACKUP, password, &Zeroizing::new(self.snapshot()?))
    }

    /// One note with its attachments, sealed under a password to give to someone else.
    pub fn export_note(&self, id: &str, password: &str) -> Result<Vec<u8>> {
        if password.chars().count() < 8 {
            return Err(Error::Invalid("Use at least 8 characters".into()));
        }
        let n = self.note(id)?;
        let files = self
            .attachments(id)
            .into_iter()
            .map(|a| Ok(SharedFile { data: self.attachment_data(&a.id)?.to_vec(), name: a.name, mime: a.mime }))
            .collect::<Result<_>>()?;
        let s = Shared { title: n.title.clone(), body: n.body.clone(), tags: n.tags.clone(), files };
        seal_file(SHARE, password, &to_cbor(&s))
    }

    /// Adds a shared note to `notebook` as a new note. Returns its id.
    pub fn import_note(&mut self, bytes: &[u8], password: &str, notebook: &str) -> Result<String> {
        let s: Shared = from_cbor(&open_file(SHARE, password, bytes)?)?;
        let id = self.create_note(notebook)?;
        let mut n = self.note(&id)?.clone();
        n.title = s.title.clone();
        n.body = s.body.clone();
        n.tags = s.tags.clone();
        self.save_note(n)?;
        for f in &s.files {
            self.add_attachment(&id, &f.name, &f.mime, &f.data)?;
        }
        Ok(id)
    }
}

/// Restore test: opens the backup, unlocks it with `password` and decrypts every note and attachment.
pub fn verify_backup(bytes: &[u8], password: &str) -> Result<(Counts, Zeroizing<Vec<u8>>)> {
    let snap = open_file(BACKUP, password, bytes)?;
    let mut v = Vault::from_bytes(&snap)?;
    v.unlock(password)?;
    Ok((v.verify()?, snap))
}

/// Verifies the backup, then replaces the vault file at `path` with it. Close the open vault first.
pub fn restore_backup(bytes: &[u8], password: &str, path: &Path) -> Result<Counts> {
    let (counts, snap) = verify_backup(bytes, password)?;
    let tmp = path.with_extension("restore");
    std::fs::write(&tmp, &*snap)?;
    std::fs::rename(&tmp, path)?;
    Ok(counts)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn backup_restore_and_share() {
        let dir = std::env::temp_dir().join(format!("ghostnotes-bak-{}", crate::new_id()));
        let path = dir.join("vault.db");
        let mut v = Vault::create(&path, "master").unwrap();
        let nb = v.notebooks()[0].id.clone();
        let id = v.create_note(&nb).unwrap();
        let mut n = v.note(&id).unwrap().clone();
        n.title = "Recovery codes".into();
        n.body = "1234-5678".into();
        v.save_note(n).unwrap();
        v.add_attachment(&id, "scan.png", "image/png", &[7; 1000]).unwrap();

        assert!(matches!(v.export_backup("wrong"), Err(Error::Decrypt)), "backup asks for the master password");
        let bak = v.export_backup("master").unwrap();
        assert!(matches!(verify_backup(&bak, "nope"), Err(Error::Decrypt)));
        let mut bad = bak.clone();
        bad[bak.len() / 2] ^= 1;
        assert!(verify_backup(&bad, "master").is_err(), "tampering is caught");
        bad = bak.clone();
        bad[10] ^= 1;
        assert!(verify_backup(&bad, "master").is_err(), "header is authenticated");
        assert_eq!(verify_backup(&bak, "master").unwrap().0, Counts { notebooks: 1, protected: 0, notes: 1, attachments: 1 });

        let shared = v.export_note(&id, "share-pass").unwrap();
        assert!(v.export_note(&id, "short").is_err());
        assert!(matches!(v.import_note(&shared, "wrong-pass", &nb), Err(Error::Decrypt)));
        let copy = v.import_note(&shared, "share-pass", &nb).unwrap();
        assert_eq!(v.note(&copy).unwrap().body, "1234-5678");
        assert_eq!(v.attachments(&copy).len(), 1);

        v.delete_note(&id).unwrap();
        drop(v);
        assert_eq!(restore_backup(&bak, "master", &path).unwrap().notes, 1);
        let mut v = Vault::open(&path).unwrap();
        v.unlock("master").unwrap();
        assert_eq!(v.note(&id).unwrap().title, "Recovery codes");
        drop(v);
        let _ = std::fs::remove_dir_all(dir);
    }
}
