//! Updates: the newest release on GitHub, and moving to it in one click.
//!
//! The check asks GitHub's API for the latest release that has an Android
//! package. It is downloaded, checked against the SHA-256 digest GitHub
//! keeps for it, and handed to Android's installer, which asks the person.

use std::path::PathBuf;
use std::sync::Arc;
use std::time::{Duration, Instant};

use parking_lot::Mutex;
use sha2::{Digest, Sha256};

/// Where releases are published.
pub const REPO: &str = "WeebRyfried/native-ytm";

/// The program's file in a release.
const ASSET: &str = "native-ytm.apk";

/// How often a running app looks again.
const EVERY: Duration = Duration::from_secs(12 * 3600);

#[derive(Clone, Debug, PartialEq, serde::Serialize, serde::Deserialize)]
pub struct Release {
    /// "0.2.4".
    pub version: String,
    /// The release's first line, for people.
    pub summary: String,
    /// Its page on GitHub.
    pub page: String,
    download_url: String,
    size: u64,
    /// "sha256:…", as GitHub gives it.
    digest: Option<String>,
}

#[derive(Clone, Debug, PartialEq)]
pub enum State {
    Idle,
    Checking,
    /// The newest release is the one running.
    UpToDate,
    Available(Release),
    /// Downloading, from 0 to 1.
    Downloading(Release, f32),
    /// The new package is downloaded and checked: Android installs it.
    Ready(PathBuf),
    Failed(String),
}

pub struct Updater {
    state: Arc<Mutex<State>>,
    runtime: tokio::runtime::Handle,
    http: reqwest::Client,
    wake: Arc<dyn Fn() + Send + Sync>,
    last_check: Option<Instant>,
}

impl Updater {
    pub fn new(runtime: tokio::runtime::Handle, http: reqwest::Client, wake: Arc<dyn Fn() + Send + Sync>) -> Self {
        Self {
            state: Arc::new(Mutex::new(State::Idle)),
            runtime,
            http,
            wake,
            last_check: None,
        }
    }

    pub fn state(&self) -> State {
        self.state.lock().clone()
    }

    /// The version running: `NATIVE_YTM_VERSION` stands in for it in tests
    /// (dev), to be offered the release already out.
    pub fn current() -> String {
        std::env::var("NATIVE_YTM_VERSION").unwrap_or_else(|_| env!("CARGO_PKG_VERSION").to_owned())
    }

    /// Looks now, or when automatic and the last look is old enough.
    pub fn check(&mut self, automatic: bool) {
        if automatic && self.last_check.is_some_and(|at| at.elapsed() < EVERY) {
            return;
        }
        {
            let mut state = self.state.lock();
            if matches!(*state, State::Checking | State::Downloading(..) | State::Ready(_)) {
                return;
            }
            // An automatic look leaves a failure from a manual one alone.
            if automatic && matches!(*state, State::Failed(_)) {
                *state = State::Idle;
            }
            *state = State::Checking;
        }
        self.last_check = Some(Instant::now());
        let (state, http, wake) = (self.state.clone(), self.http.clone(), self.wake.clone());
        self.runtime.spawn(async move {
            let result = latest(&http).await;
            *state.lock() = match result {
                Ok(Some(release)) if newer(&release.version, &Updater::current()) => {
                    log::info!("update: {} is out", release.version);
                    State::Available(release)
                }
                Ok(_) => State::UpToDate,
                Err(error) => {
                    log::warn!("update check: {error}");
                    if automatic { State::Idle } else { State::Failed(error) }
                }
            };
            wake();
        });
    }

    /// Downloads the release and checks it; the state turns Ready when done.
    pub fn install(&mut self) {
        let State::Available(release) = self.state() else {
            return;
        };
        *self.state.lock() = State::Downloading(release.clone(), 0.0);
        let (state, http, wake) = (self.state.clone(), self.http.clone(), self.wake.clone());
        self.runtime.spawn(async move {
            let result = download(&http, &release, &state, &*wake).await;
            *state.lock() = match result {
                Ok(exe) => State::Ready(exe),
                Err(error) => {
                    log::warn!("update: {error}");
                    State::Failed(error)
                }
            };
            wake();
        });
    }

    /// The package went to Android's installer.
    pub fn handed_over(&mut self) {
        *self.state.lock() = State::Idle;
    }

    /// Forgets a failure, so the next look starts afresh.
    pub fn dismiss_failure(&mut self) {
        let mut state = self.state.lock();
        if matches!(*state, State::Failed(_)) {
            *state = State::Idle;
        }
    }
}

/// "0.2.10" is newer than "0.2.9".
pub fn newer(candidate: &str, current: &str) -> bool {
    let parts = |v: &str| -> Vec<u64> {
        v.trim()
            .trim_start_matches('v')
            .split(['.', '-', '+'])
            .take(3)
            .map(|p| p.parse().unwrap_or(0))
            .collect()
    };
    parts(candidate) > parts(current)
}

async fn get(http: &reqwest::Client, url: &str, accept: &str) -> reqwest::Result<reqwest::Response> {
    let mut request = http
        .get(url)
        .header("User-Agent", concat!("native-ytm/", env!("CARGO_PKG_VERSION")))
        .header("Accept", accept)
        .header("X-GitHub-Api-Version", "2022-11-28");
    if accept != "application/octet-stream" {
        // A whole download takes longer; it is watched for stalls instead.
        request = request.timeout(Duration::from_secs(30));
    }
    request.send().await
}

/// The latest release; none when it has no package for Android.
async fn latest(http: &reqwest::Client) -> Result<Option<Release>, String> {
    let url = format!("https://api.github.com/repos/{REPO}/releases/latest");
    let response = get(http, &url, "application/vnd.github+json").await.map_err(|e| offline(&e))?;
    if response.status().as_u16() == 404 {
        return Ok(None);
    }
    if !response.status().is_success() {
        return Err(format!("GitHub answered {}", response.status()));
    }
    let body: serde_json::Value = response.json().await.map_err(|e| e.to_string())?;
    let version = body["tag_name"].as_str().unwrap_or_default().trim_start_matches('v').to_owned();
    let Some(asset) = body["assets"].as_array().and_then(|assets| assets.iter().find(|a| a["name"].as_str() == Some(ASSET))) else {
        return Ok(None);
    };
    let summary = body["body"]
        .as_str()
        .unwrap_or_default()
        .lines()
        .map(str::trim)
        .find(|l| !l.is_empty() && !l.starts_with('#'))
        .unwrap_or_default()
        .to_owned();
    Ok(Some(Release {
        version,
        summary,
        page: body["html_url"].as_str().unwrap_or_default().to_owned(),
        download_url: asset["browser_download_url"].as_str().unwrap_or_default().to_owned(),
        size: asset["size"].as_u64().unwrap_or(0),
        digest: asset["digest"].as_str().map(str::to_owned),
    }))
}

fn offline(error: &reqwest::Error) -> String {
    if error.is_connect() || error.is_timeout() {
        "Cannot reach GitHub. Check the connection.".into()
    } else {
        error.to_string()
    }
}

async fn download(http: &reqwest::Client, release: &Release, state: &Mutex<State>, wake: &(dyn Fn() + Send + Sync)) -> Result<PathBuf, String> {
    let dir = crate::host::dirs().1.join("update");
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let partial = dir.join("native-ytm.apk.part");
    let response = get(http, &release.download_url, "application/octet-stream").await.map_err(|e| offline(&e))?;
    if !response.status().is_success() {
        return Err(format!("The download failed: GitHub answered {}", response.status()));
    }
    let total = response.content_length().unwrap_or(release.size).max(1);
    let mut file = tokio::fs::File::create(&partial)
        .await
        .map_err(|e| e.to_string())?;
    let mut hasher = Sha256::new();
    let mut got = 0u64;
    let mut response = response;
    let mut last_note = Instant::now();
    loop {
        let chunk = match tokio::time::timeout(Duration::from_secs(30), response.chunk()).await {
            Ok(Ok(Some(chunk))) => chunk,
            Ok(Ok(None)) => break,
            Ok(Err(error)) => {
                let _ = tokio::fs::remove_file(&partial).await;
                return Err(offline(&error));
            }
            Err(_) => {
                let _ = tokio::fs::remove_file(&partial).await;
                return Err("The download stalled".into());
            }
        };
        hasher.update(&chunk);
        tokio::io::AsyncWriteExt::write_all(&mut file, &chunk).await.map_err(|e| e.to_string())?;
        got += chunk.len() as u64;
        if last_note.elapsed() > Duration::from_millis(120) {
            last_note = Instant::now();
            *state.lock() = State::Downloading(release.clone(), (got as f32 / total as f32).min(1.0));
            wake();
        }
    }
    tokio::io::AsyncWriteExt::flush(&mut file).await.map_err(|e| e.to_string())?;
    drop(file);
    let digest = format!("sha256:{:x}", hasher.finalize());
    let size_ok = release.size == 0 || got == release.size;
    let digest_ok = release.digest.as_ref().is_none_or(|d| d.eq_ignore_ascii_case(&digest));
    if !size_ok || !digest_ok || got < 1024 * 1024 {
        let _ = tokio::fs::remove_file(&partial).await;
        return Err("The download did not match what GitHub published, so it was not used".into());
    }
    let apk = dir.join(ASSET);
    std::fs::rename(&partial, &apk).map_err(|e| e.to_string())?;
    log::info!("update: {} is downloaded ({got} bytes, {digest})", release.version);
    Ok(apk)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn versions_compare_as_numbers() {
        assert!(newer("0.2.10", "0.2.9"));
        assert!(newer("v0.3.0", "0.2.9"));
        assert!(newer("1.0.0", "0.9.99"));
        assert!(!newer("0.2.3", "0.2.3"));
        assert!(!newer("0.2.2", "0.2.3"));
    }
}
