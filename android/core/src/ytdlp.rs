//! yt-dlp as the app keeps it: its own copy, run by the Python that comes
//! with the app (with QuickJS for YouTube's JavaScript), installed and kept
//! up to date in a click.

use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::OnceLock;
use std::time::Duration;

use anyhow::{Context, Result, anyhow, bail};
use sha2::{Digest, Sha256};

/// Where the app's own copy goes, set once at start.
static MANAGED: OnceLock<PathBuf> = OnceLock::new();

pub fn set_managed_dir(dir: &Path) {
    let _ = MANAGED.set(dir.join("yt-dlp"));
}

/// The app's own copy's place, whether or not it is there yet.
pub fn managed() -> Option<&'static Path> {
    MANAGED.get().map(PathBuf::as_path)
}

/// yt-dlp, once it and the Python to run it are there.
pub fn find() -> Option<PathBuf> {
    managed().filter(|p| p.is_file() && python().is_some()).map(Path::to_path_buf)
}

/// Where the app's Python is unpacked: beside yt-dlp.
fn home() -> Option<PathBuf> {
    managed()?.parent().map(|dir| dir.join("python"))
}

/// Android lets only programs that came in the app's package run.
fn python() -> Option<PathBuf> {
    let program = crate::host::programs()?.join("libpython.so");
    (program.is_file() && home()?.join("usr/lib/python3.12").is_dir()).then_some(program)
}

/// The JavaScript runtime that comes with the app.
pub fn js_runtime() -> Option<PathBuf> {
    crate::host::programs().map(|dir| dir.join("libqjs.so")).filter(|p| p.is_file())
}

/// yt-dlp at `path`, ready for its arguments.
pub fn command(path: &Path) -> tokio::process::Command {
    let usr = home().unwrap_or_default().join("usr");
    let scratch = crate::host::dirs().1.join("scratch");
    let _ = std::fs::create_dir_all(&scratch);
    let mut command = tokio::process::Command::new(python().unwrap_or_else(|| "python3".into()));
    command
        .arg(path)
        .arg("--ignore-config")
        .env("LD_LIBRARY_PATH", usr.join("lib"))
        .env("PYTHONHOME", &usr)
        .env("PYTHONDONTWRITEBYTECODE", "1")
        .env("SSL_CERT_FILE", usr.join("etc/tls/cert.pem"))
        .env("HOME", &scratch)
        .env("TMPDIR", &scratch)
        .env("XDG_CACHE_HOME", &scratch)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .kill_on_drop(true);
    if let Some(js) = js_runtime() {
        command.arg("--js-runtimes").arg(format!("quickjs:{}", js.display()));
    }
    command
}

/// The version installed, such as "2026.10.26".
pub async fn version(path: &Path) -> Result<String> {
    let output = tokio::time::timeout(Duration::from_secs(30), command(path).arg("--version").output())
        .await
        .context("yt-dlp took too long")??;
    let text = String::from_utf8_lossy(&output.stdout).trim().to_owned();
    if text.is_empty() {
        bail!("yt-dlp did not say its version");
    }
    Ok(text)
}

const RELEASES: &str = "https://github.com/yt-dlp/yt-dlp/releases";

/// The newest release's version: its latest page leads to its tag.
pub async fn latest(http: &reqwest::Client) -> Result<String> {
    let response = http
        .head(format!("{RELEASES}/latest"))
        .header("User-Agent", concat!("native-ytm/", env!("CARGO_PKG_VERSION")))
        .timeout(Duration::from_secs(15))
        .send()
        .await?;
    let tag = response.url().path().rsplit('/').next().unwrap_or_default().to_owned();
    if tag.is_empty() || tag == "latest" {
        bail!("GitHub did not say which version is newest");
    }
    Ok(tag)
}

/// Whether `latest` is newer than `have` (both dotted dates).
pub fn newer(latest: &str, have: &str) -> bool {
    let parts = |v: &str| -> Vec<u64> { v.trim().split(['.', '-']).filter_map(|p| p.parse().ok()).collect() };
    parts(latest) > parts(have)
}

/// Downloads the newest yt-dlp into the app's own folder, checked
/// against the release's SHA-256 list.
pub async fn install(http: &reqwest::Client) -> Result<PathBuf> {
    let target = managed().ok_or_else(|| anyhow!("no folder for yt-dlp"))?.to_path_buf();
    let tag = latest(http).await?;
    let base = format!("{RELEASES}/download/{tag}");
    let agent = concat!("native-ytm/", env!("CARGO_PKG_VERSION"));
    let sums = http
        .get(format!("{base}/SHA2-256SUMS"))
        .header("User-Agent", agent)
        .timeout(Duration::from_secs(30))
        .send()
        .await?
        .error_for_status()?
        .text()
        .await?;
    let wanted = sums
        .lines()
        .find_map(|line| {
            let (hash, name) = line.trim().split_once(char::is_whitespace)?;
            (name.trim().trim_start_matches('*') == "yt-dlp").then(|| hash.to_ascii_lowercase())
        })
        .ok_or_else(|| anyhow!("the release lists no checksum for yt-dlp"))?;
    let bytes = http
        .get(format!("{base}/yt-dlp"))
        .header("User-Agent", agent)
        .timeout(Duration::from_secs(600))
        .send()
        .await?
        .error_for_status()?
        .bytes()
        .await?;
    let got = format!("{:x}", Sha256::digest(&bytes));
    if got != wanted {
        bail!("the download did not match its checksum");
    }
    if let Some(dir) = target.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let part = target.with_extension("part");
    std::fs::write(&part, &bytes)?;
    std::fs::rename(&part, &target)?;
    log::info!("yt-dlp {tag} installed at {}", target.display());
    Ok(target)
}

/// Moves to the newest release, if this is not it.
pub async fn update(path: &Path, http: &reqwest::Client) -> Result<String> {
    let have = version(path).await.unwrap_or_default();
    let newest = latest(http).await?;
    if !newer(&newest, &have) {
        return Ok(format!("yt-dlp is up to date ({have})"));
    }
    install(http).await?;
    Ok(format!("Updated yt-dlp to {newest}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn versions_compare_by_date() {
        assert!(newer("2026.11.02", "2026.10.26"));
        assert!(!newer("2026.10.26", "2026.10.26"));
        assert!(newer("2026.10.26.1", "2026.10.26"));
        assert!(!newer("2025.12.31", "2026.01.01"));
    }
}
