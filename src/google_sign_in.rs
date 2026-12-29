//! Signing in on Google's own page, in Edge's WebView2, as the Android app
//! does in its web view. What is typed there stays between the person and
//! Google: the app takes only the cookies YouTube Music is left with.
//!
//! The page runs in a process of its own (`native-ytm --google-sign-in DIR`):
//! it prints the cookie header, or why there is none, and ends. DIR is a
//! browser profile of the app's own, where Google stays signed in until the
//! person signs out: Google ends a session nobody renews within a day or
//! two, so the same page is opened unseen now and then (`--renew`), which
//! goes straight through to YouTube Music with new cookies.

use std::path::Path;

use anyhow::{Result, bail};

/// The argument that starts the sign-in window instead of the app.
pub const FLAG: &str = "--google-sign-in";
/// After the folder: unseen, for new cookies.
const RENEW: &str = "--renew";
/// How long Google may take to let a renewal through, before it is taken
/// to want the person.
#[cfg(windows)]
const RENEW_WITHIN_MS: u32 = 25_000;

#[cfg(windows)]
const PAGE: &str = "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F";
const MUSIC: &str = "https://music.youtube.com";

/// Opens the window: the cookie header once signed in, none if it was
/// closed. To `renew`, unseen: none if Google wants the person. Dropped,
/// the window goes.
pub async fn obtain(profile: &Path, renew: bool) -> Result<Option<String>> {
    let exe = std::env::current_exe()?;
    let mut child = tokio::process::Command::new(exe)
        .arg(FLAG)
        .arg(profile)
        .args(renew.then_some(RENEW))
        .stdin(std::process::Stdio::piped())
        .stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::null())
        .kill_on_drop(true)
        .spawn()?;
    // Held until it answers: closing with the app, it takes the window along.
    let _alive = child.stdin.take();
    let out = child.wait_with_output().await?;
    let text = String::from_utf8_lossy(&out.stdout);
    let line = text.lines().last().unwrap_or_default();
    if let Some(cookie) = line.strip_prefix("cookie ") {
        Ok(Some(cookie.trim().to_owned()))
    } else if line == "closed" {
        Ok(None)
    } else if let Some(why) = line.strip_prefix("failed ") {
        bail!("{why}")
    } else {
        bail!("the sign-in window ended ({})", out.status)
    }
}

/// The window's own process: prints `cookie …`, `closed` or `failed …`.
pub fn child(args: &[String]) {
    std::thread::spawn(|| {
        // Nothing is ever written: this ends when the app does.
        let _ = std::io::copy(&mut std::io::stdin(), &mut std::io::sink());
        std::process::exit(0);
    });
    let Some(profile) = args.first() else {
        println!("failed no folder for it");
        return;
    };
    match run(profile.into(), args.get(1).is_some_and(|a| a == RENEW)) {
        Ok(Some(cookie)) => println!("cookie {cookie}"),
        Ok(None) => println!("closed"),
        Err(error) => println!("failed {}", format!("{error:#}").replace(['\r', '\n'], " ")),
    }
}

/// Whether `url` is a page of YouTube Music's, not of one named like it.
fn is_music(url: &str) -> bool {
    url.strip_prefix(MUSIC).is_some_and(|rest| rest.is_empty() || rest.starts_with(['/', '?', '#']))
}

/// The cookies as a header, once they are a signed-in account's.
fn header<'a>(cookies: impl Iterator<Item = (&'a str, &'a str)>) -> Option<String> {
    let mut signed_in = false;
    let mut said = String::new();
    for (name, value) in cookies {
        signed_in |= matches!(name, "SAPISID" | "__Secure-3PAPISID");
        if !said.is_empty() {
            said.push_str("; ");
        }
        said.push_str(&format!("{name}={value}"));
    }
    signed_in.then_some(said)
}

#[cfg(not(windows))]
fn run(_profile: std::path::PathBuf, _renew: bool) -> Result<Option<String>> {
    bail!("WebView2 is Windows' own")
}

#[cfg(windows)]
fn run(profile: std::path::PathBuf, renew: bool) -> Result<Option<String>> {
    use std::cell::RefCell;

    use windows_sys::Win32::Foundation::HWND;
    use windows_sys::Win32::UI::HiDpi::GetDpiForSystem;
    use windows_sys::Win32::UI::WindowsAndMessaging::{DispatchMessageW, GetMessageW, MSG, PostMessageW, SetTimer, TranslateMessage, WM_APP, WM_TIMER};

    use crate::web_window::{self, Window};

    thread_local! {
        /// Pages that began or finished loading: which, and whether finished.
        static LOADED: RefCell<Vec<(String, bool)>> = const { RefCell::new(Vec::new()) };
    }
    /// A message to the loop that there are some.
    const WM_LOADED: u32 = WM_APP + 1;

    // SAFETY: it only asks.
    let scale = f64::from(unsafe { GetDpiForSystem() }.max(96)) / 96.0;
    let size = |points: f64| (points * scale).round() as i32;
    let window = Window::open("NativeYtmSignIn", "Sign in", (size(520.0), size(720.0)), true)?;
    let target = window.0 as usize;
    let mut context = wry::WebContext::new(Some(profile));
    let webview = wry::WebViewBuilder::new_with_web_context(&mut context)
        .with_url(PAGE)
        .with_navigation_handler(|url| url.starts_with("https://") || url.starts_with("about:"))
        .with_new_window_req_handler(move |url, _| {
            // Its help and terms open in the browser.
            if !renew && url.starts_with("https://") {
                crate::platform::open_url(&url);
            }
            wry::NewWindowResponse::Deny
        })
        .with_on_page_load_handler(move |event, url| {
            LOADED.with(|l| l.borrow_mut().push((url, matches!(event, wry::PageLoadEvent::Finished))));
            // SAFETY: a message to this thread's own window.
            unsafe { PostMessageW(target as HWND, WM_LOADED, 0, 0) };
        })
        .build(&window)?;
    if renew {
        // SAFETY: a timer on this thread's own window.
        unsafe { SetTimer(window.0, 1, RENEW_WITHIN_MS, None) };
    } else {
        window.show();
    }

    // SAFETY: a message loop on the window's thread.
    let mut msg: MSG = unsafe { std::mem::zeroed() };
    while unsafe { GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) } > 0 {
        unsafe {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
        if renew && msg.message == WM_TIMER && msg.hwnd == window.0 && msg.wParam == 1 {
            return Ok(None);
        }
        for (url, finished) in LOADED.with(|l| std::mem::take(&mut *l.borrow_mut())) {
            // Whose page it is, where the person can see it.
            if let Some(host) = url.strip_prefix("https://").and_then(|rest| rest.split(['/', '?', '#']).next()) {
                window.set_title(host);
            }
            if !finished || !is_music(&url) {
                continue;
            }
            // Not from the page's own handler, where asking would wait on itself.
            let cookies = webview.cookies_for_url(MUSIC)?;
            if let Some(header) = header(cookies.iter().map(|c| (c.name(), c.value()))) {
                return Ok(Some(header));
            }
        }
    }
    drop(webview);
    if web_window::closed() { Ok(None) } else { bail!("the sign-in window ended early") }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_a_signed_in_youtube_music_is_taken() {
        assert!(is_music("https://music.youtube.com") && is_music("https://music.youtube.com/?a=b"));
        assert!(!is_music("https://music.youtube.com.evil.example/") && !is_music("https://accounts.google.com/?continue=https://music.youtube.com/"));
        assert_eq!(header([("YSC", "a"), ("PREF", "b")].into_iter()), None);
        assert_eq!(header([("YSC", "a"), ("SAPISID", "b/c")].into_iter()).as_deref(), Some("YSC=a; SAPISID=b/c"));
    }
}
