//! Recovery phrase: 24 random words from the EFF list (24 x 12.9 = 310 bits). It is already high-entropy,
//! so a slow KDF adds nothing: SHA-256 with a domain label turns it into a 256-bit key.

use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

use crate::crypto::Key;
use crate::strength::words;

pub const WORDS: usize = 24;

pub fn generate() -> Zeroizing<String> {
    Zeroizing::new(crate::strength::passphrase_exact(WORDS).replace('-', " "))
}

/// Case, extra spaces, dashes and line breaks are ignored. None if a word is not on the list
/// (a typo) or the count is wrong, so the user hears "check the words" instead of "wrong key".
pub fn key(phrase: &str) -> Option<Key> {
    let list = words();
    let lower = Zeroizing::new(phrase.to_lowercase());
    let parts: Vec<&str> = lower.split(|c: char| c.is_whitespace() || c == '-').filter(|p| !p.is_empty()).collect();
    if parts.len() != WORDS || !parts.iter().all(|p| list.contains(p)) {
        return None;
    }
    let normal = Zeroizing::new(parts.join(" "));
    let mut k = Zeroizing::new([0u8; 32]);
    k.copy_from_slice(&Sha256::new().chain_update(b"ghostnotes-recovery-v1\0").chain_update(normal.as_bytes()).finalize());
    Some(k)
}

#[cfg(test)]
mod tests {
    #[test]
    fn phrase_roundtrip_is_forgiving() {
        let p = super::generate();
        assert_eq!(p.split(' ').count(), 24);
        let k = super::key(&p).unwrap();
        assert_eq!(*super::key(&format!("  {}\n", p.to_uppercase().replace(' ', " - "))).unwrap(), *k);
        assert!(super::key(&p.replacen(' ', " notaword ", 1)).is_none());
        assert!(super::key("abacus abdomen").is_none());
    }
}
