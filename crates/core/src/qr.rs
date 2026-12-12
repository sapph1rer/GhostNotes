//! Sealed files carried as a series of QR codes, shown on one screen and scanned by another.
//!
//! Each code is `GNQR1|set|index|total|base64`. The set id (hash of the whole file) rejects codes from
//! another share; the file itself is authenticated by AES-GCM when opened.

use base64::{engine::general_purpose::STANDARD, Engine};
use sha2::{Digest, Sha256};

use crate::{Error, Result};

const PREFIX: &str = "GNQR1";
/// Bytes per code: keeps each code coarse enough to scan from a phone screen.
const CHUNK: usize = 420;
const MAX_CODES: usize = 100;

pub fn split(data: &[u8]) -> Result<Vec<String>> {
    let total = data.len().div_ceil(CHUNK);
    if total > MAX_CODES {
        return Err(Error::Invalid("Too much to send as QR codes. Save a file instead.".into()));
    }
    let set: String = Sha256::digest(data)[..6].iter().map(|b| format!("{b:02x}")).collect();
    Ok(data.chunks(CHUNK).enumerate().map(|(i, c)| format!("{PREFIX}|{set}|{}|{total}|{}", i + 1, STANDARD.encode(c))).collect())
}

/// How many codes of the set are in `codes`, how many it has, and the file once all are there.
pub fn join(codes: &[String]) -> Result<(u32, u32, Option<Vec<u8>>)> {
    let mut set = None;
    let mut parts: Vec<Option<Vec<u8>>> = Vec::new();
    for code in codes {
        let f: Vec<&str> = code.split('|').collect();
        let [PREFIX, id, i, total, data] = f[..] else { return Err(Error::Format) };
        let (i, total): (usize, usize) = (i.parse().map_err(|_| Error::Format)?, total.parse().map_err(|_| Error::Format)?);
        if i == 0 || i > total || total > MAX_CODES || *set.get_or_insert((id, total)) != (id, total) {
            return Err(Error::Format);
        }
        parts.resize(total, None);
        parts[i - 1] = Some(STANDARD.decode(data).map_err(|_| Error::Format)?);
    }
    let have = parts.iter().flatten().count();
    let whole = (have > 0 && have == parts.len()).then(|| parts.iter().flatten().flatten().copied().collect());
    Ok((have as u32, parts.len() as u32, whole))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn splits_and_joins() {
        let data: Vec<u8> = (0..1000u32).map(|i| i as u8).collect();
        let mut codes = split(&data).unwrap();
        assert_eq!(codes.len(), 3);
        assert_eq!(join(&codes[..2]).unwrap(), (2, 3, None));
        codes.reverse();
        codes.push(codes[0].clone());
        assert_eq!(join(&codes).unwrap(), (3, 3, Some(data)));
        codes.push(split(b"another share").unwrap().remove(0));
        assert!(join(&codes).is_err(), "codes from another share are refused");
        assert!(join(&["GNQR1|x|0|1|".into()]).is_err());
        assert!(join(&["https://example.com".into()]).is_err());
        assert!(split(&vec![0; CHUNK * MAX_CODES + 1]).is_err());
    }
}
