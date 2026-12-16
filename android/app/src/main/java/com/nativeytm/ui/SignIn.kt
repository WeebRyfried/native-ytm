package com.nativeytm.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import com.nativeytm.R
import com.nativeytm.core.Core
import com.nativeytm.core.SignInState

private const val MUSIC = "music.youtube.com"
private const val SIGN_IN = "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F"

/**
 * Signing in: on Google's own page, shown here, or with a cookie pasted.
 * What is typed on the page stays between the person and Google; the app
 * takes only the cookie YouTube Music is left with.
 */
@Composable
fun SignIn(state: SignInState) {
    var paste by remember { mutableStateOf(WebView.getCurrentWebViewPackage() == null) }
    // An error is the way it came from's own: going to the other leaves it behind.
    var left by remember { mutableStateOf<String?>(null) }
    val error = state.error.takeIf { it != left && !state.busy }
    val focus = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.clearFocus() }
    val toggle = {
        left = state.error
        paste = !paste
    }
    val send = { cookie: String ->
        left = null
        Core.send("SignIn", cookie)
    }
    if (paste) PasteCookie(error, state.busy, toggle, send) else OnTheWeb(error, state.busy, toggle, send)
}

// ---- Google's page ----------------------------------------------------------------------

@Composable
private fun OnTheWeb(error: String?, busy: Boolean, onPaste: () -> Unit, onCookie: (String) -> Unit) {
    var host by remember { mutableStateOf("accounts.google.com") }
    var loading by remember { mutableStateOf(true) }
    var web by remember { mutableStateOf<WebView?>(null) }
    // A web view whose process was taken away cannot be used again: another.
    var attempt by remember { mutableIntStateOf(0) }
    val ground = look.bg.toArgb()
    BackHandler { if (!busy && web?.canGoBack() == true) web?.goBack() else Core.send("CloseSignIn") }
    Column(
        // Nothing under it can be touched.
        Modifier.fillMaxSize().background(look.bg).pointerInput(Unit) {}.statusBarsPadding().navigationBarsPadding().imePadding(),
    ) {
        Row(Modifier.fillMaxWidth().height(48.dp).padding(end = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            IconButton(R.drawable.ic_x, "Close", tint = look.textDim) { Core.send("CloseSignIn") }
            Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(14.dp), tint = look.textDim)
            Text(host, Modifier.weight(1f), style = medium(14.0), color = look.text, maxLines = 1, overflow = TextOverflow.StartEllipsis)
        }
        if (error != null) Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            Text(error, Modifier.weight(1f), style = regular(14.0), color = look.accentText)
            Pill("Try again", icon = R.drawable.ic_refresh_cw) {
                // From the start: the sign-in turned down is forgotten.
                CookieManager.getInstance().removeAllCookies { attempt++ }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            key(attempt) {
                AndroidView(
                    factory = { context ->
                        signInPage(
                            context, ground,
                            onPage = { host = it; loading = false },
                            onCookie = onCookie,
                            onGone = { attempt++ },
                        ).also { web = it }
                    },
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { if (web === it) web = null; it.destroy() },
                )
            }
            if (busy) Box(Modifier.fillMaxSize().background(black(160)).pointerInput(Unit) {})
            if (busy || loading) Spinner(color = if (busy) look.text else look.textDim)
        }
        Link("Paste a cookie instead", Modifier.align(Alignment.CenterHorizontally), onPaste)
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun signInPage(context: Context, ground: Int, onPage: (String) -> Unit, onCookie: (String) -> Unit, onGone: () -> Unit) = WebView(context).apply {
    setBackgroundColor(ground)
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    webViewClient = object : WebViewClient() {
        /** The cookie handed over: once, however many pages finish after it. */
        private var given: String? = null

        /** Only web pages: a link into another app is not followed. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme != "https"

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) = tell(url)

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = tell(url)

        private fun tell(url: String) {
            onPage(url.toUri().host.orEmpty())
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (url.toUri().host != MUSIC) return
            val cookie = CookieManager.getInstance().getCookie("https://$MUSIC") ?: return
            val signedIn = cookie.split(';').any { it.substringBefore('=').trim() in listOf("SAPISID", "__Secure-3PAPISID") }
            if (!signedIn || given != null) return
            given = cookie
            CookieManager.getInstance().flush()
            onCookie(cookie)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            onGone()
            return true
        }
    }
    loadUrl(SIGN_IN)
}

// ---- A cookie pasted --------------------------------------------------------------------

@Composable
private fun PasteCookie(error: String?, busy: Boolean, onWeb: () -> Unit, onCookie: (String) -> Unit) {
    // Not saved with the screen's state: it is the person's sign-in.
    var cookie by remember { mutableStateOf("") }
    val close = { Core.send("CloseSignIn") }
    Sheet("Sign in to YouTube Music", { if (!busy) close() }, buttons = {
        if (busy) Spinner(size = 20.dp, color = look.text)
        Pill("Cancel", onClick = close)
        if (!busy) Pill("Sign in", primary = true) { onCookie(cookie) }
    }) {
        Text(
            "In the browser's developer tools (F12, Network), copy the cookie header of a music.youtube.com request and paste it here.",
            style = regular(13.0), color = look.textDim,
        )
        Spacer(Modifier.height(8.dp))
        val style = regular(12.0).copy(fontFamily = FontFamily.Monospace)
        BasicTextField(
            cookie, { cookie = it },
            Modifier.fillMaxWidth().heightIn(max = 120.dp).clip(RoundedCornerShape(6.dp)).background(look.surface).padding(10.dp),
            textStyle = style.copy(color = look.text),
            minLines = 4,
            cursorBrush = SolidColor(look.text),
            // A sign-in is nothing for the keyboard to learn or mend.
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false),
            decorationBox = { field -> Hinted("SAPISID=...; __Secure-3PSID=...; ...".takeIf { cookie.isEmpty() }, style, field) },
        )
        if (error != null) Text(error, Modifier.padding(top = 10.dp), style = regular(14.0), color = look.accentText)
        Link("Get it from a browser instead", Modifier.padding(top = 4.dp), onWeb)
    }
}

/** The other way, as a quiet line of text. */
@Composable
private fun Link(text: String, modifier: Modifier, onClick: () -> Unit) = Text(
    text, modifier.clip(RoundedCornerShape(6.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 4.dp, vertical = 14.dp),
    style = regular(13.0), color = look.textDim,
)
