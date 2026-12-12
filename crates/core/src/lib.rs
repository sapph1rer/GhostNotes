//! GhostNotes cryptographic core. Nothing here touches the network: there is no network code at all.

pub mod crypto;
pub mod files;
pub mod memlock;
pub mod qr;
pub mod recovery;
pub mod strength;
pub mod vault;

pub use vault::{AttachmentMeta, Note, NotebookInfo, Vault};

#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("Wrong password, or the file is damaged")]
    Decrypt,
    #[error("This file isn't supported, or it's damaged")]
    Format,
    #[error("GhostNotes is locked")]
    Locked,
    #[error("This notebook is locked")]
    NotebookLocked,
    #[error("A vault already exists")]
    Exists,
    #[error("Not found")]
    NotFound,
    #[error("Too many wrong passwords. Try again in {0} s")]
    Throttled(u64),
    #[error("{0}")]
    Invalid(String),
    #[error("Couldn't read or save the vault ({0})")]
    Db(#[from] rusqlite::Error),
    #[error("Couldn't read or save the file ({0})")]
    Io(#[from] std::io::Error),
}

pub type Result<T> = std::result::Result<T, Error>;

/// CBOR, the serialization used inside every encrypted blob.
pub(crate) fn to_cbor<T: serde::Serialize>(v: &T) -> zeroize::Zeroizing<Vec<u8>> {
    let mut out = zeroize::Zeroizing::new(Vec::new());
    ciborium::into_writer(v, &mut *out).expect("CBOR encoding into memory cannot fail");
    out
}

pub(crate) fn from_cbor<T: serde::de::DeserializeOwned>(b: &[u8]) -> Result<T> {
    ciborium::from_reader(b).map_err(|_| Error::Format)
}

pub(crate) fn now_ms() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_millis() as i64)
}

/// 128-bit random id, hex.
pub(crate) fn new_id() -> String {
    crypto::random::<16>().iter().map(|b| format!("{b:02x}")).collect()
}
