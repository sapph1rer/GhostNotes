//! Argon2id key derivation + AES-256-GCM sealing with a fresh random nonce per message.

use aes_gcm::aead::rand_core::RngCore;
use aes_gcm::aead::{Aead, KeyInit, OsRng, Payload};
use aes_gcm::{Aes256Gcm, Nonce};
use argon2::{Algorithm, Argon2, Params, Version};
use zeroize::Zeroizing;

use crate::{Error, Result};

pub type Key = Zeroizing<[u8; 32]>;
/// Wanted time for one master-password check.
const TARGET_MS: f64 = 700.0;
pub const NONCE_LEN: usize = 12;
const TAG_LEN: usize = 16;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct KdfParams {
    pub m_kib: u32,
    pub t: u32,
    pub p: u32,
}

impl KdfParams {
    /// 64 MiB, 3 passes, 4 lanes: about 0.3-1 s on phones and desktops.
    pub const DEFAULT: Self = Self { m_kib: 64 * 1024, t: 3, p: 4 };

    /// Picks the pass count so one derivation takes about [`TARGET_MS`] on this device, keeping
    /// memory at 64 MiB so phones are safe. A faster machine therefore gets a stronger vault.
    pub fn tuned_for(ms_per_pass: f64) -> Self {
        let t = (TARGET_MS / ms_per_pass.max(1.0)).round().clamp(3.0, 12.0) as u32;
        Self { t, ..Self::DEFAULT }
    }

    /// Times one pass on this device and tunes for it. Tests use the default to stay fast.
    pub fn calibrate() -> Self {
        if cfg!(test) {
            return Self::DEFAULT;
        }
        let start = std::time::Instant::now();
        let one = Self { t: 1, ..Self::DEFAULT };
        match derive_key("calibration", &[0u8; 16], one) {
            Ok(_) => Self::tuned_for(start.elapsed().as_secs_f64() * 1000.0),
            Err(_) => Self::DEFAULT,
        }
    }

    pub fn to_bytes(self) -> [u8; 12] {
        let mut b = [0u8; 12];
        b[..4].copy_from_slice(&self.m_kib.to_le_bytes());
        b[4..8].copy_from_slice(&self.t.to_le_bytes());
        b[8..].copy_from_slice(&self.p.to_le_bytes());
        b
    }

    pub fn from_bytes(b: &[u8]) -> Result<Self> {
        let u = |i: usize| b.get(i..i + 4).map(|s| u32::from_le_bytes(s.try_into().unwrap())).ok_or(Error::Format);
        let p = Self { m_kib: u(0)?, t: u(4)?, p: u(8)? };
        // Refuse absurd params from a tampered file (memory bomb / zero-cost KDF).
        if !(8 * 1024..=256 * 1024).contains(&p.m_kib) || !(1..=16).contains(&p.t) || !(1..=16).contains(&p.p) {
            return Err(Error::Format);
        }
        Ok(p)
    }
}

pub fn random<const N: usize>() -> [u8; N] {
    let mut b = [0u8; N];
    OsRng.fill_bytes(&mut b);
    b
}

pub fn random_key() -> Key {
    let mut k = Zeroizing::new([0u8; 32]);
    OsRng.fill_bytes(&mut *k);
    k
}

pub fn key_from_slice(bytes: &[u8]) -> Result<Key> {
    let mut k = Zeroizing::new([0u8; 32]);
    if bytes.len() != 32 {
        return Err(Error::Format);
    }
    k.copy_from_slice(bytes);
    Ok(k)
}

pub fn derive_key(password: &str, salt: &[u8], p: KdfParams) -> Result<Key> {
    let params = Params::new(p.m_kib, p.t, p.p, Some(32)).map_err(|_| Error::Format)?;
    let mut key = Zeroizing::new([0u8; 32]);
    Argon2::new(Algorithm::Argon2id, Version::V0x13, params)
        .hash_password_into(password.as_bytes(), salt, &mut *key)
        .map_err(|_| Error::Format)?;
    Ok(key)
}

/// Returns `nonce || ciphertext || tag`. `aad` binds the ciphertext to its context (row id, header...).
pub fn seal(key: &[u8; 32], plaintext: &[u8], aad: &[u8]) -> Vec<u8> {
    let nonce = random::<NONCE_LEN>();
    let ct = Aes256Gcm::new(key.into())
        .encrypt(Nonce::from_slice(&nonce), Payload { msg: plaintext, aad })
        .expect("AES-GCM encryption cannot fail for in-memory buffers");
    [nonce.as_slice(), &ct].concat()
}

pub fn open(key: &[u8; 32], sealed: &[u8], aad: &[u8]) -> Result<Zeroizing<Vec<u8>>> {
    if sealed.len() < NONCE_LEN + TAG_LEN {
        return Err(Error::Format);
    }
    let (nonce, ct) = sealed.split_at(NONCE_LEN);
    Aes256Gcm::new(key.into())
        .decrypt(Nonce::from_slice(nonce), Payload { msg: ct, aad })
        .map(Zeroizing::new)
        .map_err(|_| Error::Decrypt)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn seal_roundtrip_and_tamper() {
        let k = random_key();
        let s = seal(&k, b"hello", b"ctx");
        assert_eq!(&**open(&k, &s, b"ctx").unwrap(), b"hello");
        assert!(open(&k, &s, b"other").is_err(), "aad must be checked");
        assert_ne!(seal(&k, b"hello", b"ctx")[..NONCE_LEN], s[..NONCE_LEN], "nonce must be fresh");
        let mut bad = s.clone();
        *bad.last_mut().unwrap() ^= 1;
        assert!(open(&k, &bad, b"ctx").is_err());
    }

    #[test]
    fn tuning_stays_in_bounds() {
        assert_eq!(KdfParams::tuned_for(10_000.0).t, 3, "slow devices keep the floor");
        assert_eq!(KdfParams::tuned_for(100.0).t, 7);
        assert_eq!(KdfParams::tuned_for(1.0).t, 12, "very fast ones are capped");
    }

    #[test]
    fn kdf_params_reject_tampering() {
        assert_eq!(KdfParams::from_bytes(&KdfParams::DEFAULT.to_bytes()).unwrap(), KdfParams::DEFAULT);
        assert!(KdfParams::from_bytes(&KdfParams { m_kib: 1, t: 1, p: 1 }.to_bytes()).is_err());
        // A crafted share must not be able to exhaust a phone's memory or stall it.
        assert!(KdfParams::from_bytes(&KdfParams { m_kib: 4 * 1024 * 1024, t: 3, p: 4 }.to_bytes()).is_err());
        assert!(KdfParams::from_bytes(&KdfParams { t: 64, ..KdfParams::DEFAULT }.to_bytes()).is_err());
    }
}
