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
const BUNDLE: &[u8; 8] = b"GNSHAR02";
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

    /// Stores a key derived from the master password (never the password), so backups can be written
    /// without asking again. They open exactly like a manual backup.
    pub fn enable_auto_backup(&self, password: &str) -> Result<()> {
        self.check_password(password)?;
        let salt = random::<16>();
        let kdf = KdfParams::calibrate();
        let key = derive_key(password, &salt, kdf)?;
        let slot = Zeroizing::new([kdf.to_bytes().as_slice(), &salt, &*key].concat());
        self.set_auto_backup_slot(Some(&slot))
    }

    pub fn disable_auto_backup(&self) -> Result<()> {
        self.set_auto_backup_slot(None)
    }

    pub fn auto_backup(&mut self) -> Result<Vec<u8>> {
        let slot = self.auto_backup_slot()?;
        if slot.len() != HEADER - 8 + 32 {
            return Err(Error::Format);
        }
        let (params, key) = slot.split_at(HEADER - 8);
        let mut out = [BACKUP.as_slice(), params].concat();
        let ct = seal(&*crypto::key_from_slice(key)?, &Zeroizing::new(self.snapshot()?), &out);
        out.extend(ct);
        Ok(out)
    }

    fn shared(&self, id: &str, with_files: bool) -> Result<Shared> {
        let n = self.note(id)?;
        let files = if with_files { self.attachments(id) } else { Vec::new() }
            .into_iter()
            .map(|a| Ok(SharedFile { data: self.attachment_data(&a.id)?.to_vec(), name: a.name, mime: a.mime }))
            .collect::<Result<_>>()?;
        Ok(Shared { title: n.title.clone(), body: n.body.clone(), tags: n.tags.clone(), files })
    }

    /// Notes sealed under a password, to give to someone else or move to another phone.
    pub fn export_notes(&self, ids: &[String], password: &str, with_files: bool) -> Result<Vec<u8>> {
        if password.chars().count() < 8 {
            return Err(Error::Invalid("Use at least 8 characters".into()));
        }
        let notes: Vec<Shared> = ids.iter().map(|id| self.shared(id, with_files)).collect::<Result<_>>()?;
        match notes.as_slice() {
            [] => Err(Error::NotFound),
            [one] => seal_file(SHARE, password, &to_cbor(one)),
            _ => seal_file(BUNDLE, password, &to_cbor(&notes)),
        }
    }

    /// Adds every note in a shared file to `notebook` as new notes. Returns how many.
    pub fn import_notes(&mut self, bytes: &[u8], password: &str, notebook: &str) -> Result<u32> {
        let notes: Vec<Shared> = if bytes.starts_with(BUNDLE) {
            from_cbor(&open_file(BUNDLE, password, bytes)?)?
        } else {
            vec![from_cbor(&open_file(SHARE, password, bytes)?)?]
        };
        for s in &notes {
            let id = self.create_note(notebook)?;
            let mut n = self.note(&id)?.clone();
            n.title = s.title.clone();
            n.body = s.body.clone();
            n.tags = s.tags.clone();
            self.save_note(n)?;
            for f in &s.files {
                self.add_attachment(&id, &f.name, &f.mime, &f.data)?;
            }
        }
        Ok(notes.len() as u32)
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
    let mut file = std::fs::File::create(&tmp)?;
    std::io::Write::write_all(&mut file, &snap)?;
    // On disk before it replaces the old vault, so a power cut can't leave an empty one.
    file.sync_all()?;
    drop(file);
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

        let shared = v.export_notes(std::slice::from_ref(&id), "share-pass", true).unwrap();
        assert!(v.export_notes(std::slice::from_ref(&id), "short", true).is_err());
        assert!(matches!(v.import_notes(&shared, "wrong-pass", &nb), Err(Error::Decrypt)));
        assert_eq!(v.import_notes(&shared, "share-pass", &nb).unwrap(), 1);
        let copy = v.notes().find(|n| n.id != id).unwrap().id.clone();
        assert_eq!(v.note(&copy).unwrap().body, "1234-5678");
        assert_eq!(v.attachments(&copy).len(), 1);

        let both = v.export_notes(&[id.clone(), copy.clone()], "share-pass", false).unwrap();
        assert_eq!(v.import_notes(&both, "share-pass", &nb).unwrap(), 2);
        assert_eq!(v.notes().count(), 4);
        assert_eq!(v.notes().map(|n| v.attachments(&n.id).len()).sum::<usize>(), 2, "no files without with_files");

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
