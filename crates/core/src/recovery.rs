//! Recovery phrase: 12 random words from the EFF list (12 x 12.9 = 155 bits). It is already high-entropy,
//! so a slow KDF adds nothing: SHA-256 with a domain label turns it into a 256-bit key.

use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

use crate::crypto::Key;
use crate::strength::words;

pub const WORDS: usize = 12;
/// Phrases made by version 0.1 had 24 words and still open their vault.
const OLD_WORDS: usize = 24;

pub fn generate() -> Zeroizing<String> {
    Zeroizing::new(crate::strength::passphrase_exact(WORDS).replace('-', " "))
}

/// Case, extra spaces, dashes and line breaks are ignored. None if a word is not on the list
/// (a typo) or the count is wrong, so the user hears "check the words" instead of "wrong key".
pub fn key(phrase: &str) -> Option<Key> {
    let list = words();
    let lower = Zeroizing::new(phrase.to_lowercase());
    let parts: Vec<&str> = lower.split(|c: char| c.is_whitespace() || c == '-').filter(|p| !p.is_empty()).collect();
    if (parts.len() != WORDS && parts.len() != OLD_WORDS) || !parts.iter().all(|p| list.contains(p)) {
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
        assert_eq!(p.split(' ').count(), 12);
        assert!(super::key(&format!("{0} {0}", p.as_str())).is_some(), "24-word phrases still work");
        let k = super::key(&p).unwrap();
        assert_eq!(*super::key(&format!("  {}\n", p.to_uppercase().replace(' ', " - "))).unwrap(), *k);
        assert!(super::key(&p.replacen(' ', " notaword ", 1)).is_none());
        assert!(super::key("abacus abdomen").is_none());
    }
}
