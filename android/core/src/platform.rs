//! The little Android is needed for: keeping the sign-in sealed by the
//! phone's keystore, opening links, and the clock's offset.

use std::path::Path;
use std::sync::atomic::Ordering;

use crate::host;

/// The saved cookie, if there is one this phone can open.
/// This phone or tablet as the account's other devices see it: the name
/// it was given (else its model), and which it is.
pub fn device() -> (String, crate::devices::Kind) {
    let said = host::call("device", "").unwrap_or_default();
    let (name, kind) = said.split_once('\n').unwrap_or((said.as_str(), "phone"));
    let kind = if kind.trim() == "tablet" { crate::devices::Kind::Tablet } else { crate::devices::Kind::Phone };
    let name = name.trim();
    (if name.is_empty() { "Android".to_owned() } else { name.to_owned() }, kind)
}

pub fn load_cookie(path: &Path) -> Option<String> {
    let sealed = std::fs::read_to_string(path).ok()?;
    host::call("unseal", &sealed).ok().filter(|s| !s.is_empty())
}

pub fn save_cookie(path: &Path, cookie: &str) -> bool {
    match host::call("seal", cookie) {
        Ok(sealed) if !sealed.is_empty() => {
            crate::settings::write_atomic(path, sealed.as_bytes());
            true
        }
        _ => false,
    }
}

pub fn forget_cookie(path: &Path) {
    let _ = std::fs::remove_file(path);
}

/// Opens a web address in the browser. Only http and https: a link from
/// YouTube's data never gets to start anything else.
pub fn open_url(url: &str) {
    let lower = url.trim().to_ascii_lowercase();
    if lower.starts_with("https://") || lower.starts_with("http://") {
        host::tell("open_url", url.trim());
    } else {
        log::warn!("not opening a non-web link");
    }
}

pub fn utc_offset_minutes() -> i32 {
    host::UTC_OFFSET.load(Ordering::Relaxed)
}

/// Free space on the drive `path` is on, in bytes.
pub fn free_space(path: &Path) -> Option<u64> {
    host::call("free_space", &path.display().to_string()).ok()?.parse().ok()
}

/// Sealed by the phone's keystore, for a secret kept on disk.
pub fn protect(data: &[u8]) -> Option<Vec<u8>> {
    let text = std::str::from_utf8(data).ok()?;
    host::call("seal", text).ok().filter(|s| !s.is_empty()).map(String::into_bytes)
}

pub fn unprotect(data: &[u8]) -> Option<Vec<u8>> {
    let text = std::str::from_utf8(data).ok()?;
    host::call("unseal", text).ok().filter(|s| !s.is_empty()).map(String::into_bytes)
}
