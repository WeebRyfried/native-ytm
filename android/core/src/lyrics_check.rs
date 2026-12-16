//! Better Lyrics' lyrics server wants a Cloudflare Turnstile check passed
//! before it answers, and this passes it the way its browser extension
//! does: the server's own check page, in Android's web view, whose widget
//! hands over a token once it is satisfied. Most times that happens unseen;
//! when Cloudflare wants a click, the page comes up for the person to give
//! it. Nothing here solves or makes up the check.

use anyhow::{Result, anyhow, bail};

/// The server's check page.
const PAGE: &str = "https://lyrics.api.dacubeking.com/challenge";

/// Runs the check: its token, or why not.
pub async fn obtain() -> Result<String> {
    let token = tokio::task::spawn_blocking(|| crate::host::call("lyrics_check", PAGE))
        .await?
        .map_err(|why| anyhow!("the lyrics check failed: {why}"))?;
    if token.trim().is_empty() {
        bail!("the lyrics check gave an empty token");
    }
    Ok(token.trim().to_owned())
}
