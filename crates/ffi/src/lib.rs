//! UniFFI bridge to Kotlin. Keys never cross it except the data key for Keystore wrapping (`data_key`).

use std::path::Path;
use std::sync::{Arc, Mutex, MutexGuard};

use ghostnotes_core::{files, AttachmentMeta, Error, Note, Vault};
use zeroize::Zeroizing;

mod md;
pub use md::{MdBlock, Span};

uniffi::setup_scaffolding!();

#[derive(Debug, thiserror::Error, uniffi::Error)]
#[uniffi(flat_error)]
pub enum GhostError {
    #[error("Wrong password, or the file is damaged")]
    WrongPassword,
    #[error("GhostNotes is locked")]
    Locked,
    #[error("This notebook is locked")]
    NotebookLocked,
    #[error("Too many wrong passwords. Try again in {0} s")]
    Throttled(u64),
    #[error("{0}")]
    Other(String),
}

impl From<Error> for GhostError {
    fn from(e: Error) -> Self {
        match e {
            Error::Decrypt => Self::WrongPassword,
            Error::Locked => Self::Locked,
            Error::NotebookLocked => Self::NotebookLocked,
            Error::Throttled(s) => Self::Throttled(s),
            e => Self::Other(e.to_string()),
        }
    }
}

type R<T> = Result<T, GhostError>;

#[derive(uniffi::Record)]
pub struct NotebookView {
    pub id: String,
    pub name: String,
    pub protected: bool,
    pub open: bool,
    pub notes: u32,
}

#[derive(uniffi::Record, Clone)]
pub struct NoteView {
    pub id: String,
    pub notebook: String,
    pub title: String,
    pub body: String,
    pub tags: Vec<String>,
    pub starred: bool,
    pub read_only: bool,
    pub trashed: bool,
    pub created: i64,
    pub updated: i64,
}

#[derive(uniffi::Enum, Clone, Copy)]
pub enum SortBy {
    Updated,
    Created,
    Title,
}

#[derive(uniffi::Record)]
pub struct NoteFilter {
    pub notebook: Option<String>,
    pub tag: Option<String>,
    pub starred: bool,
    pub trash: bool,
    pub query: String,
    pub sort: SortBy,
}

#[derive(uniffi::Record)]
pub struct AttachmentView {
    pub id: String,
    pub name: String,
    pub mime: String,
    pub size: u64,
}

#[derive(uniffi::Record)]
pub struct BackupReport {
    pub notebooks: u32,
    pub protected: u32,
    pub notes: u32,
    pub attachments: u32,
}

#[derive(uniffi::Record)]
pub struct StrengthView {
    pub bits: u32,
    /// 0 weak, 1 fair, 2 good, 3 strong.
    pub level: u8,
    pub acceptable: bool,
    pub common: bool,
}

fn note_view(n: &Note) -> NoteView {
    NoteView {
        id: n.id.clone(),
        notebook: n.notebook.clone(),
        title: n.title.clone(),
        body: n.body.clone(),
        tags: n.tags.clone(),
        starred: n.starred,
        read_only: n.read_only,
        trashed: n.trashed,
        created: n.created,
        updated: n.updated,
    }
}

fn att_view(a: AttachmentMeta) -> AttachmentView {
    AttachmentView { id: a.id, name: a.name, mime: a.mime, size: a.size }
}

fn report(c: ghostnotes_core::vault::Counts) -> BackupReport {
    BackupReport { notebooks: c.notebooks, protected: c.protected, notes: c.notes, attachments: c.attachments }
}

#[uniffi::export]
pub fn vault_exists(path: String) -> bool {
    Path::new(&path).exists()
}

#[uniffi::export]
pub fn password_strength(password: String) -> StrengthView {
    let s = ghostnotes_core::strength::estimate(&password);
    StrengthView { bits: s.bits, level: s.level, acceptable: s.acceptable(), common: s.common }
}

#[uniffi::export]
pub fn generate_passphrase(words: u32) -> String {
    ghostnotes_core::strength::passphrase(words as usize)
}

#[uniffi::export]
pub fn parse_markdown(text: String) -> Vec<MdBlock> {
    md::parse(&text)
}

/// Restore test without touching the vault: decrypts everything in the backup.
#[uniffi::export]
pub fn verify_backup(bytes: Vec<u8>, password: String) -> R<BackupReport> {
    Ok(report(files::verify_backup(&bytes, &password)?.0))
}

/// Replaces the vault file with a verified backup. Close the open vault first.
#[uniffi::export]
pub fn restore_backup(bytes: Vec<u8>, password: String, path: String) -> R<BackupReport> {
    Ok(report(files::restore_backup(&bytes, &password, Path::new(&path))?))
}

#[derive(uniffi::Record)]
pub struct QrCode {
    pub size: u32,
    /// Row by row, 1 = dark.
    pub modules: Vec<u8>,
}

#[derive(uniffi::Record)]
pub struct QrProgress {
    pub have: u32,
    pub total: u32,
    pub data: Option<Vec<u8>>,
}

/// A sealed file as a series of QR codes.
#[uniffi::export]
pub fn qr_codes(data: Vec<u8>) -> R<Vec<QrCode>> {
    ghostnotes_core::qr::split(&data)?
        .iter()
        .map(|text| {
            let code = qrcode::QrCode::with_error_correction_level(text, qrcode::EcLevel::M)
                .map_err(|e| GhostError::Other(e.to_string()))?;
            let modules = code.to_colors().into_iter().map(|c| u8::from(c == qrcode::Color::Dark)).collect();
            Ok(QrCode { size: code.width() as u32, modules })
        })
        .collect()
}

#[uniffi::export]
pub fn qr_join(codes: Vec<String>) -> R<QrProgress> {
    let (have, total, data) = ghostnotes_core::qr::join(&codes)?;
    Ok(QrProgress { have, total, data })
}

/// Decodes a QR code from an 8-bit greyscale frame (CameraX Y plane, `row_stride` bytes per row).
#[uniffi::export]
pub fn decode_qr(width: u32, height: u32, row_stride: u32, luma: Vec<u8>) -> Option<String> {
    let (w, h, s) = (width as usize, height as usize, row_stride as usize);
    if w == 0 || h == 0 || s < w || luma.len() < s * (h - 1) + w {
        return None;
    }
    let packed: Vec<u8> = if s == w { luma[..w * h].to_vec() } else { (0..h).flat_map(|y| luma[y * s..y * s + w].iter().copied()).collect() };
    rxing::helpers::detect_in_luma_slice(&packed, width, height, Some(rxing::BarcodeFormat::QR_CODE))
        .ok()
        .map(|r| r.getText().to_string())
}

#[cfg(test)]
mod qr_tests {
    #[test]
    fn scans_what_it_shows() {
        let data = vec![0xA5u8; 900];
        let texts: Vec<String> = super::qr_codes(data.clone())
            .unwrap()
            .iter()
            .map(|c| {
                let (n, scale, quiet) = (c.size as usize, 4, 4);
                let side = (n + 2 * quiet) * scale;
                let luma = (0..side * side)
                    .map(|i| {
                        let (x, y) = ((i % side) / scale, (i / side) / scale);
                        let inside = x >= quiet && y >= quiet && x < n + quiet && y < n + quiet;
                        if inside && c.modules[(y - quiet) * n + (x - quiet)] != 0 { 0 } else { 255 }
                    })
                    .collect();
                super::decode_qr(side as u32, side as u32, side as u32, luma).unwrap()
            })
            .collect();
        assert_eq!(super::qr_join(texts).unwrap().data, Some(data));
    }
}

#[derive(uniffi::Object)]
pub struct NotesVault {
    inner: Mutex<Vault>,
}

impl NotesVault {
    fn v(&self) -> MutexGuard<'_, Vault> {
        self.inner.lock().unwrap_or_else(|p| p.into_inner())
    }
}

#[uniffi::export]
impl NotesVault {
    #[uniffi::constructor]
    pub fn create(path: String, password: String) -> R<Arc<Self>> {
        Ok(Arc::new(Self { inner: Mutex::new(Vault::create(Path::new(&path), &password)?) }))
    }

    #[uniffi::constructor]
    pub fn open(path: String) -> R<Arc<Self>> {
        Ok(Arc::new(Self { inner: Mutex::new(Vault::open(Path::new(&path))?) }))
    }

    pub fn unlock(&self, password: String) -> R<()> {
        Ok(self.v().unlock(&password)?)
    }

    pub fn unlock_with_key(&self, key: Vec<u8>) -> R<()> {
        let key = Zeroizing::new(key);
        Ok(self.v().unlock_with_key(&key)?)
    }

    /// For biometric enrolment only: Kotlin must wrap it with a Keystore key right away and wipe it.
    pub fn data_key(&self) -> R<Vec<u8>> {
        Ok(self.v().data_key()?.to_vec())
    }

    pub fn unlock_wait(&self) -> R<u64> {
        Ok(self.v().unlock_wait()?)
    }

    pub fn lock(&self) {
        self.v().lock()
    }

    pub fn is_unlocked(&self) -> bool {
        self.v().is_unlocked()
    }

    pub fn check_password(&self, password: String) -> R<()> {
        Ok(self.v().check_password(&password)?)
    }

    pub fn set_duress(&self, password: Option<String>) -> R<()> {
        let password = password.map(Zeroizing::new);
        Ok(self.v().set_duress(password.as_ref().map(|p| p.as_str()))?)
    }
    pub fn has_duress(&self) -> R<bool> {
        Ok(self.v().has_duress()?)
    }
    pub fn enable_auto_backup(&self, password: String) -> R<()> {
        Ok(self.v().enable_auto_backup(&Zeroizing::new(password))?)
    }
    pub fn disable_auto_backup(&self) -> R<()> {
        Ok(self.v().disable_auto_backup()?)
    }
    pub fn has_auto_backup(&self) -> R<bool> {
        Ok(self.v().has_auto_backup()?)
    }
    pub fn auto_backup(&self) -> R<Vec<u8>> {
        Ok(self.v().auto_backup()?)
    }
    pub fn change_password(&self, old: String, new: String) -> R<Option<String>> {
        Ok(self.v().change_password(&old, &new)?.map(|p| p.to_string()))
    }

    pub fn create_recovery(&self) -> R<String> {
        Ok(self.v().create_recovery()?.to_string())
    }

    pub fn has_recovery(&self) -> R<bool> {
        Ok(self.v().has_recovery()?)
    }

    pub fn remove_recovery(&self) -> R<()> {
        Ok(self.v().remove_recovery()?)
    }

    pub fn unlock_with_recovery(&self, phrase: String, new_password: String) -> R<()> {
        Ok(self.v().unlock_with_recovery(&phrase, &new_password)?)
    }

    pub fn notebooks(&self) -> Vec<NotebookView> {
        self.v()
            .notebooks()
            .into_iter()
            .map(|b| NotebookView { id: b.id, name: b.name, protected: b.protected, open: b.open, notes: b.notes })
            .collect()
    }

    pub fn create_notebook(&self, name: String, password: Option<String>) -> R<String> {
        Ok(self.v().create_notebook(&name, password.as_deref())?)
    }

    pub fn rename_notebook(&self, id: String, name: String) -> R<()> {
        Ok(self.v().rename_notebook(&id, &name)?)
    }

    pub fn set_notebook_password(&self, id: String, password: Option<String>) -> R<()> {
        Ok(self.v().set_notebook_password(&id, password.as_deref())?)
    }

    pub fn open_notebook(&self, id: String, password: String) -> R<()> {
        Ok(self.v().open_notebook(&id, &password)?)
    }

    pub fn close_notebook(&self, id: String) -> R<()> {
        Ok(self.v().close_notebook(&id)?)
    }

    pub fn delete_notebook(&self, id: String) -> R<()> {
        Ok(self.v().delete_notebook(&id)?)
    }

    /// Private search: runs over the decrypted notes in memory only.
    pub fn notes(&self, filter: NoteFilter) -> Vec<NoteView> {
        let v = self.v();
        let q = filter.query.trim().to_lowercase();
        let mut out: Vec<NoteView> = v
            .notes()
            .filter(|n| n.trashed == filter.trash)
            .filter(|n| !filter.starred || n.starred)
            .filter(|n| filter.notebook.as_ref().is_none_or(|b| &n.notebook == b))
            .filter(|n| filter.tag.as_ref().is_none_or(|t| n.tags.iter().any(|x| x.eq_ignore_ascii_case(t))))
            .filter(|n| {
                q.is_empty()
                    || n.title.to_lowercase().contains(&q)
                    || n.body.to_lowercase().contains(&q)
                    || n.tags.iter().any(|t| t.to_lowercase().contains(&q))
            })
            .map(note_view)
            .collect();
        match filter.sort {
            SortBy::Updated => out.sort_by(|a, b| b.updated.cmp(&a.updated)),
            SortBy::Created => out.sort_by(|a, b| b.created.cmp(&a.created)),
            SortBy::Title => out.sort_by_cached_key(|n| n.title.to_lowercase()),
        }
        out
    }

    pub fn note(&self, id: String) -> R<NoteView> {
        Ok(note_view(self.v().note(&id)?))
    }

    pub fn create_note(&self, notebook: String) -> R<String> {
        Ok(self.v().create_note(&notebook)?)
    }

    /// Saves title, body, tags and flags; returns the note as stored.
    pub fn save_note(&self, note: NoteView) -> R<NoteView> {
        let mut v = self.v();
        let mut n = Note::default();
        n.id = note.id;
        n.title = note.title;
        n.body = note.body;
        n.tags = note.tags;
        n.starred = note.starred;
        n.read_only = note.read_only;
        n.trashed = note.trashed;
        let id = n.id.clone();
        v.save_note(n)?;
        Ok(note_view(v.note(&id)?))
    }

    pub fn move_note(&self, id: String, notebook: String) -> R<()> {
        Ok(self.v().move_note(&id, &notebook)?)
    }

    pub fn delete_note(&self, id: String) -> R<()> {
        Ok(self.v().delete_note(&id)?)
    }

    pub fn empty_trash(&self) -> R<u32> {
        Ok(self.v().empty_trash()?)
    }

    pub fn all_tags(&self) -> Vec<String> {
        self.v().all_tags()
    }

    pub fn add_attachment(&self, note: String, name: String, mime: String, data: Vec<u8>) -> R<AttachmentView> {
        let data = Zeroizing::new(data);
        Ok(att_view(self.v().add_attachment(&note, &name, &mime, &data)?))
    }

    pub fn attachments(&self, note: String) -> Vec<AttachmentView> {
        self.v().attachments(&note).into_iter().map(att_view).collect()
    }

    /// Decrypted bytes. Kotlin keeps them in memory only, never in a plain file.
    pub fn attachment_data(&self, id: String) -> R<Vec<u8>> {
        Ok(self.v().attachment_data(&id)?.to_vec())
    }

    pub fn delete_attachment(&self, id: String) -> R<()> {
        Ok(self.v().delete_attachment(&id)?)
    }

    pub fn export_backup(&self, password: String) -> R<Vec<u8>> {
        Ok(self.v().export_backup(&password)?)
    }

    pub fn export_notes(&self, ids: Vec<String>, password: String, with_files: bool) -> R<Vec<u8>> {
        Ok(self.v().export_notes(&ids, &password, with_files)?)
    }

    pub fn import_notes(&self, bytes: Vec<u8>, password: String, notebook: String) -> R<u32> {
        Ok(self.v().import_notes(&bytes, &password, &notebook)?)
    }
}
