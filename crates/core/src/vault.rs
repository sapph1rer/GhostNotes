//! Encrypted notes vault in one SQLite file.
//!
//! Keys: master password -Argon2id-> KEK, which wraps a random data key (DEK). The DEK seals each notebook
//! record, and each record holds that notebook's own random key (NK): wrapped by the DEK, or, for a locked
//! notebook, only by a key from the notebook's own password (Argon2id). Notes and attachments are sealed
//! with their notebook's key. Every blob is AES-256-GCM with a fresh random nonce, and its associated data
//! binds it to its row (kind, id, parent), so rows cannot be swapped or moved between notebooks.
//!
//! Titles, bodies, tags, dates, notebook names and attachment names live only inside encrypted blobs. What
//! the file still shows: how many rows there are, their sizes, and which (random) ids belong together.

use std::collections::{BTreeMap, HashMap};
use std::path::Path;

use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

use crate::crypto::{self, derive_key, key_from_slice, random, random_key, seal, KdfParams, Key};
use crate::{from_cbor, new_id, now_ms, to_cbor, Error, Result};

const CHECK: &[u8] = b"ghostnotes-vault-v1";
pub(crate) const SQLITE_MAGIC: &[u8] = b"SQLite format 3\0";
pub const MAX_ATTACHMENT: usize = 64 << 20;

const SCHEMA: &str = "
    CREATE TABLE meta(k TEXT PRIMARY KEY, v BLOB NOT NULL);
    CREATE TABLE notebooks(id TEXT PRIMARY KEY, data BLOB NOT NULL);
    CREATE TABLE notes(id TEXT PRIMARY KEY, notebook TEXT NOT NULL, data BLOB NOT NULL);
    CREATE TABLE attachments(id TEXT PRIMARY KEY, note TEXT NOT NULL, meta BLOB NOT NULL, data BLOB NOT NULL);";

/// A key pinned in RAM (kept out of swap) and wiped on drop.
struct SecretKey(Box<Key>);

impl SecretKey {
    fn new(k: Key) -> Self {
        let b = Box::new(k);
        crate::memlock::lock(b.as_ptr(), 32);
        Self(b)
    }
}

impl Drop for SecretKey {
    fn drop(&mut self) {
        crate::memlock::unlock(self.0.as_ptr(), 32);
    }
}

impl std::ops::Deref for SecretKey {
    type Target = [u8; 32];
    fn deref(&self) -> &[u8; 32] {
        &self.0
    }
}

#[derive(Clone, Serialize, Deserialize)]
struct PwSlot {
    salt: Vec<u8>,
    kdf: Vec<u8>,
    wrapped: Vec<u8>,
}

#[derive(Clone, Serialize, Deserialize)]
struct BookRec {
    name: String,
    created: i64,
    /// The notebook key sealed by the DEK: opens with the vault.
    key_dek: Option<Vec<u8>>,
    /// The notebook key sealed by the notebook's own password: a locked notebook.
    pw: Option<PwSlot>,
}

struct Book {
    rec: BookRec,
    key: Option<SecretKey>,
}

/// A decrypted note. Wiped from memory when dropped.
// Per-field serde defaults: a struct-level default would move out of a Drop type.
#[derive(Clone, Default, Serialize, Deserialize, Zeroize, ZeroizeOnDrop)]
pub struct Note {
    #[serde(skip)]
    pub id: String,
    #[serde(skip)]
    pub notebook: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub body: String,
    #[serde(default)]
    pub tags: Vec<String>,
    #[serde(default)]
    pub starred: bool,
    #[serde(default)]
    pub read_only: bool,
    #[serde(default)]
    pub trashed: bool,
    /// Unix milliseconds.
    #[serde(default)]
    pub created: i64,
    #[serde(default)]
    pub updated: i64,
}

#[derive(Serialize, Deserialize)]
struct AttInfo {
    name: String,
    mime: String,
    size: u64,
}

#[derive(Clone)]
pub struct AttachmentMeta {
    pub id: String,
    pub note: String,
    pub name: String,
    pub mime: String,
    pub size: u64,
}

pub struct NotebookInfo {
    pub id: String,
    pub name: String,
    /// Has its own password.
    pub protected: bool,
    /// Its notes are decrypted right now.
    pub open: bool,
    /// Notes not in the trash (0 while closed).
    pub notes: u32,
}

#[derive(Debug, PartialEq, Eq)]
pub struct Counts {
    pub notebooks: u32,
    pub protected: u32,
    pub notes: u32,
    pub attachments: u32,
}

struct Unlocked {
    key: SecretKey,
    books: BTreeMap<String, Book>,
    notes: HashMap<String, Note>,
    atts: HashMap<String, AttachmentMeta>,
}

impl Unlocked {
    fn new(key: Key) -> Self {
        Self { key: SecretKey::new(key), books: BTreeMap::new(), notes: HashMap::new(), atts: HashMap::new() }
    }
}

pub struct Vault {
    conn: Connection,
    unlocked: Option<Unlocked>,
}

fn aad(parts: &[&str]) -> Vec<u8> {
    parts.join(":").into_bytes()
}

fn note_aad(id: &str, notebook: &str) -> Vec<u8> {
    aad(&["note", id, notebook])
}

fn clean_name(name: &str) -> Result<String> {
    let n = name.trim();
    if n.is_empty() {
        return Err(Error::Invalid("Enter a name".into()));
    }
    Ok(n.chars().take(100).collect())
}

/// Trimmed, no empties, no case-insensitive duplicates, sorted.
pub fn normalize_tags(tags: impl IntoIterator<Item = String>) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for t in tags {
        let t = t.trim();
        if !t.is_empty() && !out.iter().any(|o| o.eq_ignore_ascii_case(t)) {
            out.push(t.chars().take(40).collect());
        }
    }
    out.sort_by_cached_key(|t| t.to_lowercase());
    out
}

impl Vault {
    pub fn create(path: &Path, password: &str) -> Result<Self> {
        if path.exists() {
            return Err(Error::Exists);
        }
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir)?;
        }
        let r = Self::init(open_db(path)?, password);
        // A half-made vault would ask forever for a password nothing can check.
        if r.is_err() {
            let _ = std::fs::remove_file(path);
        }
        r
    }

    fn init(conn: Connection, password: &str) -> Result<Self> {
        conn.execute_batch(SCHEMA)?;
        let key = random_key();
        conn.execute("INSERT INTO meta VALUES('check', ?1)", [seal(&key, CHECK, b"check")])?;
        let mut v = Vault { conn, unlocked: Some(Unlocked::new(key)) };
        v.set_password(password)?;
        v.create_notebook("Notes", None)?;
        Ok(v)
    }

    /// Opens an existing vault in the locked state.
    pub fn open(path: &Path) -> Result<Self> {
        if !path.exists() {
            return Err(Error::NotFound);
        }
        Ok(Vault { conn: open_db(path)?, unlocked: None })
    }

    /// A vault image held in memory (a backup being checked). Starts locked.
    pub fn from_bytes(image: &[u8]) -> Result<Self> {
        if !image.starts_with(SQLITE_MAGIC) {
            return Err(Error::Format);
        }
        let mut conn = Connection::open_in_memory()?;
        conn.deserialize_read_exact(rusqlite::MAIN_DB, image, image.len(), false)?;
        Ok(Vault { conn, unlocked: None })
    }

    /// The whole vault file: every row in it stays encrypted. Unlocked only.
    pub fn snapshot(&mut self) -> Result<Vec<u8>> {
        self.un()?;
        Ok(self.conn.serialize(rusqlite::MAIN_DB)?.to_vec())
    }

    fn un(&self) -> Result<&Unlocked> {
        self.unlocked.as_ref().ok_or(Error::Locked)
    }

    fn un_mut(&mut self) -> Result<&mut Unlocked> {
        self.unlocked.as_mut().ok_or(Error::Locked)
    }

    fn meta(&self, k: &str) -> Result<Vec<u8>> {
        self.conn.query_row("SELECT v FROM meta WHERE k = ?1", [k], |r| r.get(0)).optional()?.ok_or(Error::Format)
    }

    fn has_meta(&self, k: &str) -> Result<bool> {
        Ok(self.conn.query_row("SELECT 1 FROM meta WHERE k = ?1", [k], |_| Ok(())).optional()?.is_some())
    }

    /// Key material for automatic backups, readable only while unlocked.
    pub(crate) fn auto_backup_slot(&self) -> Result<Zeroizing<Vec<u8>>> {
        crypto::open(&self.un()?.key, &self.meta("autobackup")?, b"autobackup")
    }

    pub(crate) fn set_auto_backup_slot(&self, slot: Option<&[u8]>) -> Result<()> {
        match slot {
            Some(s) => {
                let sealed = seal(&self.un()?.key, s, b"autobackup");
                self.conn.execute("INSERT OR REPLACE INTO meta VALUES('autobackup', ?1)", [sealed])?;
            }
            None => {
                self.un()?;
                self.conn.execute("DELETE FROM meta WHERE k = 'autobackup'", [])?;
            }
        }
        Ok(())
    }

    pub fn has_auto_backup(&self) -> Result<bool> {
        self.has_meta("autobackup")
    }

    /// The DEK, if `password` is the master password.
    pub(crate) fn password_key(&self, password: &str) -> Result<Key> {
        let kek = derive_key(password, &self.meta("salt")?, KdfParams::from_bytes(&self.meta("kdf")?)?)?;
        key_from_slice(&crypto::open(&kek, &self.meta("wrapped_key")?, b"dek")?)
    }

    fn set_password(&self, password: &str) -> Result<()> {
        if password.is_empty() {
            return Err(Error::Invalid("Enter a password".into()));
        }
        let salt = random::<16>();
        let params = KdfParams::calibrate();
        let kek = derive_key(password, &salt, params)?;
        let wrapped = seal(&kek, &*self.un()?.key, b"dek");
        // One statement so salt, params and wrapped key can never get out of sync.
        self.conn.execute(
            "INSERT OR REPLACE INTO meta VALUES('salt', ?1), ('kdf', ?2), ('wrapped_key', ?3)",
            params![salt.as_slice(), params.to_bytes().as_slice(), wrapped],
        )?;
        Ok(())
    }

    /// Wrong master passwords so far, and when the last one was: unix seconds and seconds since boot.
    fn failures(&self) -> Result<(u32, u64, Option<u64>)> {
        let v: Option<Vec<u8>> = self.conn.query_row("SELECT v FROM meta WHERE k = 'fails'", [], |r| r.get(0)).optional()?;
        let v = v.unwrap_or_default();
        let u = |i: usize| v.get(i..i + 8).map(|b| u64::from_le_bytes(b.try_into().unwrap()));
        let n = v.get(..4).map(|b| u32::from_le_bytes(b.try_into().unwrap())).unwrap_or(0);
        // Records written before 0.2 have no boot time.
        Ok((n, u(4).unwrap_or(0), u(12)))
    }

    pub fn failed_attempts(&self) -> Result<u32> {
        Ok(self.failures()?.0)
    }

    /// Seconds before the master password may be tried again: none for the first 5 misses,
    /// then 30 s doubling up to an hour.
    pub fn unlock_wait(&self) -> Result<u64> {
        let (n, wall, boot) = self.failures()?;
        Ok(wait_left(n, wall, boot, (now_ms() / 1000) as u64, crate::memlock::boot_secs()))
    }

    pub fn unlock(&mut self, password: &str) -> Result<()> {
        let wait = self.unlock_wait()?;
        if wait > 0 {
            return Err(Error::Throttled(wait));
        }
        match self.password_key(password) {
            Ok(key) => self.unlock_with_key(&*key),
            Err(Error::Decrypt) if self.is_duress(password)? => self.duress_reset(password),
            Err(Error::Decrypt) => {
                let mut rec = (self.failures()?.0 + 1).to_le_bytes().to_vec();
                rec.extend(((now_ms() / 1000) as u64).to_le_bytes());
                rec.extend(crate::memlock::boot_secs().to_le_bytes());
                self.conn.execute("INSERT OR REPLACE INTO meta VALUES('fails', ?1)", [rec])?;
                Err(Error::Decrypt)
            }
            Err(e) => Err(e),
        }
    }

    // ---- duress password ----

    /// A second password that, typed at the lock screen, erases everything and opens an empty vault.
    /// Stored as a sealed marker under its own Argon2id key. None turns it off.
    pub fn set_duress(&self, password: Option<&str>) -> Result<()> {
        self.un()?;
        let Some(pw) = password else {
            self.conn.execute("DELETE FROM meta WHERE k = 'duress'", [])?;
            return Ok(());
        };
        if pw.is_empty() {
            return Err(Error::Invalid("Enter a password".into()));
        }
        if self.password_key(pw).is_ok() {
            return Err(Error::Invalid("The duress password must be different from the master password".into()));
        }
        let salt = random::<16>();
        let key = derive_key(pw, &salt, KdfParams::DEFAULT)?;
        let rec = [salt.as_slice(), &seal(&key, b"duress", b"duress")].concat();
        self.conn.execute("INSERT OR REPLACE INTO meta VALUES('duress', ?1)", [rec])?;
        Ok(())
    }

    pub fn has_duress(&self) -> Result<bool> {
        self.has_meta("duress")
    }

    fn is_duress(&self, password: &str) -> Result<bool> {
        let Ok(rec) = self.meta("duress") else { return Ok(false) };
        if rec.len() <= 16 {
            return Ok(false);
        }
        let key = derive_key(password, &rec[..16], KdfParams::DEFAULT)?;
        Ok(crypto::open(&key, &rec[16..], b"duress").is_ok())
    }

    /// Deletes every row (secure_delete zeroes them, VACUUM drops the pages), then starts a new vault
    /// whose master password is the duress password.
    fn duress_reset(&mut self, password: &str) -> Result<()> {
        self.unlocked = None;
        self.conn.execute_batch(
            "BEGIN; DELETE FROM attachments; DELETE FROM notes; DELETE FROM notebooks; DELETE FROM meta; COMMIT; VACUUM;",
        )?;
        let key = random_key();
        self.conn.execute("INSERT INTO meta VALUES('check', ?1)", [seal(&key, CHECK, b"check")])?;
        self.unlocked = Some(Unlocked::new(key));
        self.set_password(password)?;
        self.create_notebook("Notes", None)?;
        Ok(())
    }

    /// Unlock with the DEK (biometric quick unlock keeps a Keystore-wrapped copy).
    /// Decrypts every notebook that has no password of its own.
    pub fn unlock_with_key(&mut self, key: &[u8]) -> Result<()> {
        let key = key_from_slice(key)?;
        crypto::open(&key, &self.meta("check")?, b"check")?;
        let mut u = Unlocked::new(key);
        let rows: Vec<(String, Vec<u8>)> = {
            let mut stmt = self.conn.prepare("SELECT id, data FROM notebooks")?;
            let rows = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?;
            rows.collect::<rusqlite::Result<_>>()?
        };
        for (id, data) in rows {
            let rec: BookRec = from_cbor(&crypto::open(&u.key, &data, &aad(&["nb", &id]))?)?;
            let nk = match &rec.key_dek {
                Some(w) => Some(SecretKey::new(key_from_slice(&crypto::open(&u.key, w, &aad(&["nk", &id]))?)?)),
                None => None,
            };
            u.books.insert(id.clone(), Book { rec, key: None });
            if let Some(nk) = nk {
                load_book(&self.conn, &mut u, &id, nk)?;
            }
        }
        self.unlocked = Some(u);
        // Holding the data key proves the owner, so old misses stop counting (biometric unlock too).
        self.conn.execute("DELETE FROM meta WHERE k = 'fails'", [])?;
        Ok(())
    }

    /// Drops every key and every decrypted note (wiped on drop).
    pub fn lock(&mut self) {
        self.unlocked = None;
    }

    pub fn is_unlocked(&self) -> bool {
        self.unlocked.is_some()
    }

    pub fn data_key(&self) -> Result<Key> {
        Ok(Zeroizing::new(*self.un()?.key))
    }

    /// Asks for the master password again before something that outlives this session.
    pub fn check_password(&self, password: &str) -> Result<()> {
        self.un()?;
        self.password_key(password).map(drop)
    }

    /// Sets a new master password and replaces the data key and every notebook key it protects, so an old
    /// copy of the vault plus the old password opens nothing written from now on. Notebooks with their own
    /// password keep their key: the master password never protected it. Returns a new recovery phrase if
    /// there was one (the old one is cancelled). Biometric copies of the old key stop working.
    pub fn change_password(&mut self, old: &str, new: &str) -> Result<Option<Zeroizing<String>>> {
        self.un()?;
        self.password_key(old)?;
        if new.is_empty() {
            return Err(Error::Invalid("Enter a password".into()));
        }
        if self.is_duress(new)? {
            return Err(Error::Invalid("The duress password must be different from the master password".into()));
        }
        let phrase = if self.has_recovery()? { Some(crate::recovery::generate()) } else { None };
        let auto = self.has_auto_backup()?;
        let salt = random::<16>();
        let params = KdfParams::calibrate();
        let kek = derive_key(new, &salt, params)?;
        let dek = SecretKey::new(random_key());

        let u = self.unlocked.as_ref().ok_or(Error::Locked)?;
        let tx = self.conn.unchecked_transaction()?;
        let mut books = Vec::new();
        for (id, book) in &u.books {
            let mut rec = book.rec.clone();
            let mut new_key = None;
            if let Some(wrapped) = &rec.key_dek {
                let from = SecretKey::new(key_from_slice(&crypto::open(&u.key, wrapped, &aad(&["nk", id]))?)?);
                let to = SecretKey::new(random_key());
                rekey_book(&tx, id, &from, &to)?;
                rec.key_dek = Some(seal(&dek, &*to, &aad(&["nk", id])));
                new_key = Some(to);
            }
            let data = seal(&dek, &to_cbor(&rec), &aad(&["nb", id]));
            tx.execute("UPDATE notebooks SET data = ?2 WHERE id = ?1", params![id, data])?;
            books.push((id.clone(), rec, new_key));
        }
        tx.execute(
            "INSERT OR REPLACE INTO meta VALUES('check', ?1), ('salt', ?2), ('kdf', ?3), ('wrapped_key', ?4)",
            params![seal(&dek, CHECK, b"check"), salt.as_slice(), params.to_bytes().as_slice(), seal(&kek, &*dek, b"dek")],
        )?;
        if let Some(p) = &phrase {
            let rk = crate::recovery::key(p).expect("a generated phrase always parses");
            tx.execute("INSERT OR REPLACE INTO meta VALUES('recovery', ?1)", [seal(&rk, &*dek, b"recovery")])?;
        }
        tx.execute("DELETE FROM meta WHERE k = 'autobackup'", [])?;
        tx.commit()?;

        let u = self.un_mut()?;
        u.key = dek;
        for (id, rec, new_key) in books {
            if let Some(book) = u.books.get_mut(&id) {
                book.rec = rec;
                if new_key.is_some() {
                    book.key = new_key;
                }
            }
        }
        if auto {
            self.enable_auto_backup(new)?;
        }
        Ok(phrase)
    }

    /// A new recovery phrase that opens the vault if the master password is forgotten. Shown once;
    /// only a copy of the DEK sealed under it is stored. Replaces any older phrase.
    /// Notebooks with their own password still need that password.
    pub fn create_recovery(&self) -> Result<Zeroizing<String>> {
        let phrase = crate::recovery::generate();
        let rk = crate::recovery::key(&phrase).expect("a generated phrase always parses");
        self.conn.execute("INSERT OR REPLACE INTO meta VALUES('recovery', ?1)", [seal(&rk, &*self.un()?.key, b"recovery")])?;
        Ok(phrase)
    }

    pub fn has_recovery(&self) -> Result<bool> {
        self.has_meta("recovery")
    }

    pub fn remove_recovery(&self) -> Result<()> {
        self.un()?;
        self.conn.execute("DELETE FROM meta WHERE k = 'recovery'", [])?;
        Ok(())
    }

    /// Opens the vault with the recovery phrase and sets `new` as the master password. The phrase stays valid.
    pub fn unlock_with_recovery(&mut self, phrase: &str, new: &str) -> Result<()> {
        let rk = crate::recovery::key(phrase).ok_or_else(|| Error::Invalid("Check the recovery words: one is misspelled or missing".into()))?;
        let dek = crypto::open(&rk, &self.meta("recovery")?, b"recovery")?;
        self.unlock_with_key(&dek)?;
        self.set_password(new)
    }

    // ---- notebooks ----

    pub fn notebooks(&self) -> Vec<NotebookInfo> {
        let Some(u) = &self.unlocked else { return Vec::new() };
        let mut v: Vec<NotebookInfo> = u
            .books
            .iter()
            .map(|(id, b)| NotebookInfo {
                id: id.clone(),
                name: b.rec.name.clone(),
                protected: b.rec.pw.is_some(),
                open: b.key.is_some(),
                notes: u.notes.values().filter(|n| &n.notebook == id && !n.trashed).count() as u32,
            })
            .collect();
        v.sort_by_cached_key(|b| b.name.to_lowercase());
        v
    }

    fn book_key(&self, notebook: &str) -> Result<&SecretKey> {
        self.un()?.books.get(notebook).ok_or(Error::NotFound)?.key.as_ref().ok_or(Error::NotebookLocked)
    }

    fn save_book(&self, id: &str, rec: &BookRec) -> Result<()> {
        let data = seal(&self.un()?.key, &to_cbor(rec), &aad(&["nb", id]));
        self.conn.execute("INSERT OR REPLACE INTO notebooks VALUES(?1, ?2)", params![id, data])?;
        Ok(())
    }

    /// The record for notebook `id` whose key `nk` opens with the vault (`password` None) or only with `password`.
    fn book_rec(&self, id: &str, name: String, created: i64, nk: &[u8; 32], password: Option<&str>) -> Result<BookRec> {
        let (key_dek, pw) = match password {
            None => (Some(seal(&self.un()?.key, nk, &aad(&["nk", id]))), None),
            Some("") => return Err(Error::Invalid("Enter a password".into())),
            Some(p) => {
                let salt = random::<16>();
                let kdf = KdfParams::calibrate();
                let k = derive_key(p, &salt, kdf)?;
                let wrapped = seal(&k, nk, &aad(&["nkpw", id]));
                (None, Some(PwSlot { salt: salt.to_vec(), kdf: kdf.to_bytes().to_vec(), wrapped }))
            }
        };
        Ok(BookRec { name, created, key_dek, pw })
    }

    pub fn create_notebook(&mut self, name: &str, password: Option<&str>) -> Result<String> {
        let name = clean_name(name)?;
        let id = new_id();
        let nk = SecretKey::new(random_key());
        let rec = self.book_rec(&id, name, now_ms(), &nk, password)?;
        self.save_book(&id, &rec)?;
        self.un_mut()?.books.insert(id.clone(), Book { rec, key: Some(nk) });
        Ok(id)
    }

    pub fn rename_notebook(&mut self, id: &str, name: &str) -> Result<()> {
        let mut rec = self.un()?.books.get(id).ok_or(Error::NotFound)?.rec.clone();
        rec.name = clean_name(name)?;
        self.save_book(id, &rec)?;
        self.un_mut()?.books.get_mut(id).ok_or(Error::NotFound)?.rec = rec;
        Ok(())
    }

    /// Gives an open notebook its own password (Some), changes it, or removes it (None).
    pub fn set_notebook_password(&mut self, id: &str, password: Option<&str>) -> Result<()> {
        let b = self.un()?.books.get(id).ok_or(Error::NotFound)?;
        let nk = b.key.as_ref().ok_or(Error::NotebookLocked)?;
        let rec = self.book_rec(id, b.rec.name.clone(), b.rec.created, nk, password)?;
        self.save_book(id, &rec)?;
        self.un_mut()?.books.get_mut(id).ok_or(Error::NotFound)?.rec = rec;
        Ok(())
    }

    pub fn open_notebook(&mut self, id: &str, password: &str) -> Result<()> {
        let b = self.un()?.books.get(id).ok_or(Error::NotFound)?;
        if b.key.is_some() {
            return Ok(());
        }
        let slot = b.rec.pw.as_ref().ok_or(Error::Format)?;
        let k = derive_key(password, &slot.salt, KdfParams::from_bytes(&slot.kdf)?)?;
        let nk = SecretKey::new(key_from_slice(&crypto::open(&k, &slot.wrapped, &aad(&["nkpw", id]))?)?);
        let Vault { conn, unlocked } = self;
        load_book(conn, unlocked.as_mut().ok_or(Error::Locked)?, id, nk)
    }

    /// Forgets a password-protected notebook's key and its decrypted notes. No-op for other notebooks.
    pub fn close_notebook(&mut self, id: &str) -> Result<()> {
        let u = self.un_mut()?;
        let b = u.books.get_mut(id).ok_or(Error::NotFound)?;
        if b.rec.pw.is_none() {
            return Ok(());
        }
        b.key = None;
        u.notes.retain(|_, n| n.notebook != id);
        u.atts.retain(|_, a| u.notes.contains_key(&a.note));
        Ok(())
    }

    /// Deletes a notebook with all its notes and attachments, even a closed one.
    pub fn delete_notebook(&mut self, id: &str) -> Result<()> {
        let u = self.un()?;
        if !u.books.contains_key(id) {
            return Err(Error::NotFound);
        }
        if u.books.len() <= 1 {
            return Err(Error::Invalid("Keep at least one notebook".into()));
        }
        let tx = self.conn.unchecked_transaction()?;
        tx.execute("DELETE FROM attachments WHERE note IN (SELECT id FROM notes WHERE notebook = ?1)", [id])?;
        tx.execute("DELETE FROM notes WHERE notebook = ?1", [id])?;
        tx.execute("DELETE FROM notebooks WHERE id = ?1", [id])?;
        tx.commit()?;
        let u = self.un_mut()?;
        u.books.remove(id);
        u.notes.retain(|_, n| n.notebook != id);
        u.atts.retain(|_, a| u.notes.contains_key(&a.note));
        Ok(())
    }

    // ---- notes ----

    /// Every note in an open notebook, trash included.
    pub fn notes(&self) -> impl Iterator<Item = &Note> {
        self.unlocked.iter().flat_map(|u| u.notes.values())
    }

    pub fn note(&self, id: &str) -> Result<&Note> {
        self.un()?.notes.get(id).ok_or(Error::NotFound)
    }

    fn write_note(&self, n: &Note) -> Result<()> {
        let data = seal(self.book_key(&n.notebook)?, &to_cbor(n), &note_aad(&n.id, &n.notebook));
        self.conn.execute("INSERT OR REPLACE INTO notes VALUES(?1, ?2, ?3)", params![n.id, n.notebook, data])?;
        Ok(())
    }

    pub fn create_note(&mut self, notebook: &str) -> Result<String> {
        let mut n = Note::default();
        n.id = new_id();
        n.notebook = notebook.to_string();
        n.created = now_ms();
        n.updated = n.created;
        self.write_note(&n)?;
        let id = n.id.clone();
        self.un_mut()?.notes.insert(id.clone(), n);
        Ok(id)
    }

    /// Saves title, body, tags and flags. The notebook and created date are kept; `updated` moves only when
    /// the content changes. A read-only note refuses content changes until read-only is turned off.
    pub fn save_note(&mut self, mut n: Note) -> Result<()> {
        let old = self.note(&n.id)?;
        n.notebook = old.notebook.clone();
        n.created = old.created;
        n.tags = normalize_tags(std::mem::take(&mut n.tags));
        let changed = old.title != n.title || old.body != n.body || old.tags != n.tags;
        if changed && old.read_only && n.read_only {
            return Err(Error::Invalid("This note is read-only".into()));
        }
        n.updated = if changed { now_ms() } else { old.updated };
        self.write_note(&n)?;
        self.un_mut()?.notes.insert(n.id.clone(), n);
        Ok(())
    }

    /// Moves a note and its attachments to another open notebook, re-encrypting them with its key.
    pub fn move_note(&mut self, id: &str, notebook: &str) -> Result<()> {
        let mut n = self.note(id)?.clone();
        if n.notebook == notebook {
            return Ok(());
        }
        let to = self.book_key(notebook)?;
        let from = self.book_key(&n.notebook)?;
        let rows: Vec<(String, Vec<u8>, Vec<u8>)> = {
            let mut stmt = self.conn.prepare("SELECT id, meta, data FROM attachments WHERE note = ?1")?;
            let rows = stmt.query_map([id], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))?;
            rows.collect::<rusqlite::Result<_>>()?
        };
        let tx = self.conn.unchecked_transaction()?;
        for (aid, meta, data) in rows {
            let (am, ad) = (aad(&["am", &aid, id]), aad(&["ad", &aid, id]));
            let meta = seal(to, &crypto::open(from, &meta, &am)?, &am);
            let data = seal(to, &crypto::open(from, &data, &ad)?, &ad);
            tx.execute("UPDATE attachments SET meta = ?2, data = ?3 WHERE id = ?1", params![aid, meta, data])?;
        }
        n.notebook = notebook.to_string();
        let data = seal(to, &to_cbor(&n), &note_aad(id, notebook));
        tx.execute("UPDATE notes SET notebook = ?2, data = ?3 WHERE id = ?1", params![id, notebook, data])?;
        tx.commit()?;
        self.un_mut()?.notes.insert(id.to_string(), n);
        Ok(())
    }

    /// Deletes a note and its attachments for good (secure_delete zeroes the freed pages).
    pub fn delete_note(&mut self, id: &str) -> Result<()> {
        self.note(id)?;
        let tx = self.conn.unchecked_transaction()?;
        tx.execute("DELETE FROM attachments WHERE note = ?1", [id])?;
        tx.execute("DELETE FROM notes WHERE id = ?1", [id])?;
        tx.commit()?;
        let u = self.un_mut()?;
        u.notes.remove(id);
        u.atts.retain(|_, a| a.note != id);
        Ok(())
    }

    /// Deletes every trashed note in the open notebooks.
    pub fn empty_trash(&mut self) -> Result<u32> {
        let ids: Vec<String> = self.notes().filter(|n| n.trashed).map(|n| n.id.clone()).collect();
        for id in &ids {
            self.delete_note(id)?;
        }
        Ok(ids.len() as u32)
    }

    /// Tags on notes outside the trash, sorted.
    pub fn all_tags(&self) -> Vec<String> {
        normalize_tags(self.notes().filter(|n| !n.trashed).flat_map(|n| n.tags.iter().cloned()))
    }

    // ---- attachments ----

    pub fn add_attachment(&mut self, note: &str, name: &str, mime: &str, data: &[u8]) -> Result<AttachmentMeta> {
        if data.len() > MAX_ATTACHMENT {
            return Err(Error::Invalid("Files over 64 MB can't be attached".into()));
        }
        let n = self.note(note)?;
        if n.read_only {
            return Err(Error::Invalid("This note is read-only".into()));
        }
        let key = self.book_key(&n.notebook)?;
        let id = new_id();
        let info = AttInfo { name: name.trim().chars().take(200).collect(), mime: mime.to_string(), size: data.len() as u64 };
        let meta = seal(key, &to_cbor(&info), &aad(&["am", &id, note]));
        let sealed = seal(key, data, &aad(&["ad", &id, note]));
        self.conn.execute("INSERT INTO attachments VALUES(?1, ?2, ?3, ?4)", params![id, note, meta, sealed])?;
        let m = AttachmentMeta { id: id.clone(), note: note.to_string(), name: info.name, mime: info.mime, size: info.size };
        self.un_mut()?.atts.insert(id, m.clone());
        Ok(m)
    }

    pub fn attachments(&self, note: &str) -> Vec<AttachmentMeta> {
        let mut v: Vec<_> = self.unlocked.iter().flat_map(|u| u.atts.values()).filter(|a| a.note == note).cloned().collect();
        v.sort_by_cached_key(|a| a.name.to_lowercase());
        v
    }

    pub fn attachment_data(&self, id: &str) -> Result<Zeroizing<Vec<u8>>> {
        let a = self.un()?.atts.get(id).ok_or(Error::NotFound)?;
        let key = self.book_key(&self.note(&a.note)?.notebook)?;
        let data: Vec<u8> = self.conn.query_row("SELECT data FROM attachments WHERE id = ?1", [id], |r| r.get(0))?;
        crypto::open(key, &data, &aad(&["ad", id, &a.note]))
    }

    pub fn delete_attachment(&mut self, id: &str) -> Result<()> {
        let a = self.un()?.atts.get(id).ok_or(Error::NotFound)?;
        if self.note(&a.note)?.read_only {
            return Err(Error::Invalid("This note is read-only".into()));
        }
        self.conn.execute("DELETE FROM attachments WHERE id = ?1", [id])?;
        self.un_mut()?.atts.remove(id);
        Ok(())
    }

    /// Decrypts every attachment (notes were decrypted on unlock) and counts what is there.
    /// Notebooks with their own password are counted, not opened.
    pub(crate) fn verify(&self) -> Result<Counts> {
        let u = self.un()?;
        for id in u.atts.keys() {
            self.attachment_data(id)?;
        }
        Ok(Counts {
            notebooks: u.books.len() as u32,
            protected: u.books.values().filter(|b| b.rec.pw.is_some()).count() as u32,
            notes: u.notes.len() as u32,
            attachments: u.atts.len() as u32,
        })
    }
}

fn load_book(conn: &Connection, u: &mut Unlocked, id: &str, nk: SecretKey) -> Result<()> {
    let mut notes = Vec::new();
    let mut stmt = conn.prepare("SELECT id, data FROM notes WHERE notebook = ?1")?;
    for row in stmt.query_map([id], |r| Ok((r.get::<_, String>(0)?, r.get::<_, Vec<u8>>(1)?)))? {
        let (nid, data) = row?;
        let mut n: Note = from_cbor(&crypto::open(&nk, &data, &note_aad(&nid, id))?)?;
        n.id = nid;
        n.notebook = id.to_string();
        notes.push(n);
    }
    let mut atts = Vec::new();
    let mut stmt = conn.prepare("SELECT a.id, a.note, a.meta FROM attachments a JOIN notes n ON n.id = a.note WHERE n.notebook = ?1")?;
    for row in stmt.query_map([id], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?, r.get::<_, Vec<u8>>(2)?)))? {
        let (aid, note, meta) = row?;
        let i: AttInfo = from_cbor(&crypto::open(&nk, &meta, &aad(&["am", &aid, &note]))?)?;
        atts.push(AttachmentMeta { id: aid, note, name: i.name, mime: i.mime, size: i.size });
    }
    u.books.get_mut(id).ok_or(Error::NotFound)?.key = Some(nk);
    u.notes.extend(notes.into_iter().map(|n| (n.id.clone(), n)));
    u.atts.extend(atts.into_iter().map(|a| (a.id.clone(), a)));
    Ok(())
}

/// Seconds still to wait. Both clocks must agree that the time has passed, so moving the wall clock
/// forward does not help. After a reboot, time since boot is all the monotonic clock can vouch for.
fn wait_left(misses: u32, wall: u64, boot: Option<u64>, now_wall: u64, now_boot: u64) -> u64 {
    if misses < 5 {
        return 0;
    }
    let delay = (30u64 << (misses - 5).min(7)).min(3600);
    let mut passed = now_wall.saturating_sub(wall);
    if let Some(boot) = boot {
        passed = passed.min(now_boot.checked_sub(boot).unwrap_or(now_boot));
    }
    delay.saturating_sub(passed)
}

/// Re-encrypts a notebook's notes and attachments under a new key, one row at a time.
fn rekey_book(conn: &Connection, id: &str, from: &[u8; 32], to: &[u8; 32]) -> Result<()> {
    let column = |sql: &str, arg: &str| -> Result<Vec<String>> {
        let mut stmt = conn.prepare(sql)?;
        let rows = stmt.query_map([arg], |r| r.get(0))?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    };
    let reseal = |blob: &[u8], ad: &[u8]| -> Result<Vec<u8>> { Ok(seal(to, &crypto::open(from, blob, ad)?, ad)) };
    for note in column("SELECT id FROM notes WHERE notebook = ?1", id)? {
        let data: Vec<u8> = conn.query_row("SELECT data FROM notes WHERE id = ?1", [&note], |r| r.get(0))?;
        conn.execute("UPDATE notes SET data = ?2 WHERE id = ?1", params![note, reseal(&data, &note_aad(&note, id))?])?;
        for att in column("SELECT id FROM attachments WHERE note = ?1", &note)? {
            let (meta, data): (Vec<u8>, Vec<u8>) =
                conn.query_row("SELECT meta, data FROM attachments WHERE id = ?1", [&att], |r| Ok((r.get(0)?, r.get(1)?)))?;
            let meta = reseal(&meta, &aad(&["am", &att, &note]))?;
            let data = reseal(&data, &aad(&["ad", &att, &note]))?;
            conn.execute("UPDATE attachments SET meta = ?2, data = ?3 WHERE id = ?1", params![att, meta, data])?;
        }
    }
    Ok(())
}

/// secure_delete zeroes freed pages, so a deleted note's old (encrypted) row does not linger in the file.
fn open_db(path: &Path) -> Result<Connection> {
    let conn = Connection::open(path)?;
    conn.pragma_update(None, "secure_delete", true)?;
    conn.pragma_update(None, "temp_store", "MEMORY")?;
    Ok(conn)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmp(name: &str) -> std::path::PathBuf {
        let dir = std::env::temp_dir().join(format!("ghostnotes-{name}-{}", new_id()));
        dir.join("vault.db")
    }

    #[test]
    fn notebooks_notes_and_hidden_metadata() {
        let path = tmp("life");
        let mut v = Vault::create(&path, "correct horse").unwrap();
        assert!(Vault::create(&path, "x").is_err(), "must never overwrite a vault");
        let main = v.notebooks()[0].id.clone();
        let id = v.create_note(&main).unwrap();
        let mut n = v.note(&id).unwrap().clone();
        n.title = "SecretTitle".into();
        n.body = "wifi password: hunter2-SecretBody".into();
        n.tags = vec![" Private ".into(), "private".into(), "Wifi".into()];
        v.save_note(n).unwrap();
        assert_eq!(v.note(&id).unwrap().tags, ["Private", "Wifi"]);
        let att = v.add_attachment(&id, "SecretFile.txt", "text/plain", b"SecretAttachment").unwrap();

        let diary = v.create_notebook("SecretDiary", Some("diary-pw")).unwrap();
        let d = v.create_note(&diary).unwrap();
        let mut dn = v.note(&d).unwrap().clone();
        dn.body = "DearDiary".into();
        v.save_note(dn).unwrap();

        // Read-only blocks edits until it is turned off.
        let mut ro = v.note(&id).unwrap().clone();
        ro.read_only = true;
        v.save_note(ro.clone()).unwrap();
        ro.body.push('!');
        assert!(v.save_note(ro.clone()).is_err());
        assert!(v.add_attachment(&id, "x", "x", b"x").is_err());
        ro.read_only = false;
        v.save_note(ro).unwrap();

        // Move the note and its attachment into the protected notebook and back.
        v.move_note(&id, &diary).unwrap();
        assert_eq!(&**v.attachment_data(&att.id).unwrap(), b"SecretAttachment");
        v.move_note(&id, &main).unwrap();
        let quick = v.data_key().unwrap();
        drop(v);

        let raw = std::fs::read(&path).unwrap();
        for s in ["SecretTitle", "SecretBody", "Private", "SecretFile", "SecretAttachment", "SecretDiary", "DearDiary", "Notes"] {
            assert!(!raw.windows(s.len()).any(|w| w == s.as_bytes()), "{s} is in the file");
        }

        let mut v = Vault::open(&path).unwrap();
        assert!(matches!(v.unlock("wrong"), Err(Error::Decrypt)));
        v.unlock("correct horse").unwrap();
        assert_eq!(v.failed_attempts().unwrap(), 0);
        assert_eq!(v.note(&id).unwrap().body, "wifi password: hunter2-SecretBody!");
        assert_eq!(v.attachments(&id)[0].name, "SecretFile.txt");
        assert!(v.note(&d).is_err(), "protected notebook stays closed");
        assert!(matches!(v.open_notebook(&diary, "nope"), Err(Error::Decrypt)));
        v.open_notebook(&diary, "diary-pw").unwrap();
        assert_eq!(v.note(&d).unwrap().body, "DearDiary");
        v.close_notebook(&diary).unwrap();
        assert!(v.note(&d).is_err());

        // Trash, tags, delete.
        let mut t = v.note(&id).unwrap().clone();
        t.trashed = true;
        v.save_note(t).unwrap();
        assert!(v.all_tags().is_empty());
        assert_eq!(v.empty_trash().unwrap(), 1);
        assert!(v.attachments(&id).is_empty());
        assert!(v.delete_notebook(&diary).is_ok());
        assert!(v.delete_notebook(&main).is_err(), "keeps one notebook");

        v.change_password("correct horse", "new pw").unwrap();
        v.lock();
        assert!(v.notes().next().is_none() && v.notebooks().is_empty());
        assert!(v.unlock_with_key(&*quick).is_err(), "a password change retires the old data key");
        assert!(v.unlock("correct horse").is_err());
        v.unlock("new pw").unwrap();
        let _ = std::fs::remove_dir_all(path.parent().unwrap());
    }

    #[test]
    fn recovery_and_throttle() {
        let path = tmp("rec");
        let mut v = Vault::create(&path, "master").unwrap();
        let phrase = v.create_recovery().unwrap();
        assert!(v.has_recovery().unwrap());
        v.lock();
        for _ in 0..5 {
            assert!(matches!(v.unlock("x"), Err(Error::Decrypt)));
        }
        assert!(matches!(v.unlock("master"), Err(Error::Throttled(_))), "even the right password waits");
        assert!(matches!(v.unlock_with_recovery("abacus abdomen", "new"), Err(Error::Invalid(_))));
        v.unlock_with_recovery(&phrase.to_uppercase(), "new-master").unwrap();
        assert_eq!(v.failed_attempts().unwrap(), 0);
        v.lock();
        v.unlock("new-master").unwrap();
        assert!(v.check_password("new-master").is_ok() && v.check_password("master").is_err());
        let dek = v.data_key().unwrap();
        v.lock();
        assert!(v.unlock("x").is_err());
        v.unlock_with_key(&*dek).unwrap();
        assert_eq!(v.failed_attempts().unwrap(), 0, "biometric unlock clears the count");
        let _ = std::fs::remove_dir_all(path.parent().unwrap());
    }

    #[test]
    fn password_change_replaces_every_key() {
        let path = tmp("rekey");
        let mut v = Vault::create(&path, "first pw").unwrap();
        let main = v.notebooks()[0].id.clone();
        let locked = v.create_notebook("Diary", Some("diary-pw")).unwrap();
        let id = v.create_note(&main).unwrap();
        let d = v.create_note(&locked).unwrap();
        let att = v.add_attachment(&id, "f.txt", "text/plain", b"file").unwrap();
        let old_phrase = v.create_recovery().unwrap();
        v.enable_auto_backup("first pw").unwrap();
        let old_dek = v.data_key().unwrap();
        let old_nk = Zeroizing::new(**v.book_key(&main).unwrap());

        let phrase = v.change_password("first pw", "second pw").unwrap().expect("a new phrase");
        assert_ne!(*phrase, *old_phrase);
        assert_eq!(&**v.attachment_data(&att.id).unwrap(), b"file");
        v.lock();
        assert!(v.unlock_with_key(&*old_dek).is_err(), "old data key is dead");
        assert!(v.unlock_with_recovery(&old_phrase, "x").is_err());
        v.unlock("second pw").unwrap();
        assert_ne!(**v.book_key(&main).unwrap(), *old_nk, "notebook key replaced");
        assert!(v.note(&id).is_ok());
        v.open_notebook(&locked, "diary-pw").unwrap();
        assert!(v.note(&d).is_ok());
        let auto = v.auto_backup().unwrap();
        assert!(crate::files::verify_backup(&auto, "second pw").is_ok(), "auto backup follows the password");
        v.lock();
        v.unlock_with_recovery(&phrase, "third pw").unwrap();
        let _ = std::fs::remove_dir_all(path.parent().unwrap());
    }

    #[test]
    fn duress_password_erases_and_opens_empty() {
        let path = tmp("duress");
        let mut v = Vault::create(&path, "real pw").unwrap();
        let main = v.notebooks()[0].id.clone();
        v.create_note(&main).unwrap();
        v.create_recovery().unwrap();
        v.enable_auto_backup("real pw").unwrap();
        assert!(v.set_duress(Some("real pw")).is_err(), "must differ");
        v.set_duress(Some("duress pw")).unwrap();
        assert!(v.change_password("real pw", "duress pw").is_err());
        v.lock();
        v.unlock("duress pw").unwrap();
        assert!(v.notes().next().is_none() && v.notebooks().len() == 1);
        assert!(!v.has_duress().unwrap() && !v.has_recovery().unwrap() && !v.has_auto_backup().unwrap());
        v.lock();
        assert!(v.unlock("real pw").is_err(), "the old vault is gone");
        v.unlock("duress pw").unwrap();
        let _ = std::fs::remove_dir_all(path.parent().unwrap());
    }

    #[test]
    fn moving_the_clock_does_not_skip_the_wait() {
        assert_eq!(wait_left(4, 100, Some(50), 100, 50), 0);
        assert_eq!(wait_left(5, 100, Some(50), 110, 60), 20);
        assert_eq!(wait_left(5, 100, Some(50), 9_999, 60), 20, "wall clock moved forward");
        assert_eq!(wait_left(5, 100, Some(5_000), 9_999, 10), 20, "after a reboot");
        assert_eq!(wait_left(5, 100, None, 130, 0), 0, "old record");
    }
}
