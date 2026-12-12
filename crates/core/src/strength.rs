//! Master-password checks: a strength estimate that knows common passwords, and a passphrase generator.
//!
//! The estimate is a heuristic, not a guarantee: it looks the password up in a list of the 10,000 most
//! used ones (with trailing digits/symbols stripped), then counts length and character variety.
//! Passphrases made of words from the bundled list are scored by the words, 12.9 bits each.

use std::collections::HashSet;
use std::sync::OnceLock;

use aes_gcm::aead::rand_core::RngCore;
use aes_gcm::aead::OsRng;

// Word list: EFF large wordlist (CC BY 3.0). Common passwords: SecLists 10k-most-common (MIT).
const WORDS: &str = include_str!("../assets/eff_large_wordlist.txt");
const COMMON: &str = include_str!("../assets/common_passwords.txt");

pub(crate) fn words() -> &'static Vec<&'static str> {
    static W: OnceLock<Vec<&str>> = OnceLock::new();
    W.get_or_init(|| WORDS.lines().filter_map(|l| l.split_whitespace().nth(1)).collect())
}

fn common() -> &'static HashSet<&'static str> {
    static C: OnceLock<HashSet<&str>> = OnceLock::new();
    C.get_or_init(|| COMMON.lines().map(str::trim).collect())
}

/// `n` random words from the EFF list joined with `-`, drawn uniformly (6 words ≈ 77 bits).
pub fn passphrase(n: usize) -> String {
    passphrase_exact(n.clamp(3, 12))
}

pub(crate) fn passphrase_exact(n: usize) -> String {
    let list = words();
    let len = list.len() as u32;
    let limit = u32::MAX - u32::MAX % len; // reject the biased tail
    let pick = || loop {
        let r = OsRng.next_u32();
        if r < limit {
            return list[(r % len) as usize];
        }
    };
    (0..n).map(|_| pick()).collect::<Vec<_>>().join("-")
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Strength {
    pub bits: u32,
    /// 0 weak, 1 fair, 2 good, 3 strong.
    pub level: u8,
    /// A password everybody tries first.
    pub common: bool,
}

impl Strength {
    /// What we allow as a new master password: not a well-known one and not trivially short on variety.
    pub fn acceptable(&self) -> bool {
        !self.common && self.bits >= 28
    }
}

pub fn estimate(pw: &str) -> Strength {
    let lower = pw.to_lowercase();
    let stripped = lower.trim_end_matches(|c: char| c.is_ascii_digit() || "!@#$%^&*._-".contains(c));
    let common_hit = common().contains(lower.as_str()) || (!stripped.is_empty() && common().contains(stripped));
    let bits = if pw.is_empty() {
        0.0
    } else if common_hit {
        8.0
    } else if let Some(n) = passphrase_words(&lower) {
        n as f64 * 12.9
    } else {
        let has = |f: fn(char) -> bool| pw.chars().any(f);
        let pool: f64 = if has(|c| c.is_ascii_lowercase()) { 26.0 } else { 0.0 }
            + if has(|c| c.is_ascii_uppercase()) { 26.0 } else { 0.0 }
            + if has(|c| c.is_ascii_digit()) { 10.0 } else { 0.0 }
            + if has(|c| c.is_ascii_punctuation() || c == ' ') { 33.0 } else { 0.0 }
            + if has(|c| !c.is_ascii()) { 100.0 } else { 0.0 };
        let distinct = pw.chars().collect::<HashSet<_>>().len() as f64;
        let len = pw.chars().count() as f64;
        // Repeats add little; people also pick predictably, so scale down.
        (distinct + (len - distinct) * 0.25) * pool.max(2.0).log2() * 0.85
    };
    let bits = bits as u32;
    Strength { bits, level: [40, 60, 75].iter().filter(|t| bits >= **t).count() as u8, common: common_hit }
}

/// `Some(count)` if every `-`/space separated part is a word from the list (and there are at least 3).
fn passphrase_words(lower: &str) -> Option<usize> {
    let parts: Vec<&str> = lower.split(['-', ' ']).filter(|p| !p.is_empty()).collect();
    (parts.len() >= 3 && parts.iter().all(|p| words().binary_search(p).is_ok() || words().contains(p))).then_some(parts.len())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rates_common_and_generated() {
        assert!(estimate("password").common && !estimate("password").acceptable());
        assert!(estimate("Password1!").common);
        assert!(!estimate("aaaaaaaaaa").acceptable());
        assert_eq!(estimate("").level, 0);
        let p = passphrase(6);
        assert_eq!(p.split('-').count(), 6);
        let s = estimate(&p);
        assert!(s.level == 3 && s.acceptable(), "{p}: {s:?}");
        assert!(estimate("kV9#mQ2$wL7!xR4p").level >= 2);
    }

    #[test]
    fn wordlist_is_complete() {
        assert_eq!(words().len(), 7776);
        assert_ne!(passphrase(6), passphrase(6));
    }
}
