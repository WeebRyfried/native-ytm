package com.nativeytm.phone

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.Window
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.nativeytm.ui.player.lyricsInSight
import org.json.JSONObject
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Better Lyrics' server asks for a Cloudflare check before it answers: its
 * own check page, run here in a web view. Most times it passes unseen; when
 * Cloudflare wants a tap, the page comes up for the person to give it, once
 * the lyrics are on screen (in the full player or beside the page) with the
 * app in front. A pass lasts a day. Nothing here solves or makes up the
 * check.
 */
object LyricsCheck {
    /** How long the check may pass unseen before its page comes up. */
    private const val SHOW_AFTER = 5_000L

    /** How long a check waits, for the lyrics to be looked at and then for a tap. */
    private const val GIVE_UP_AFTER = 120L

    /** How often a check that wants a tap looks again for the lyrics on screen. */
    private const val LOOK_AGAIN = 1_000L

    private val busy = AtomicBoolean()

    /** Waits for the check's token; an exception says why there is none. */
    fun obtain(context: Context, page: String): String {
        check(busy.compareAndSet(false, true)) { "a check is already under way" }
        try {
            return Check(context, page).run()
        } finally {
            busy.set(false)
        }
    }

    /** What the page says, "token …" or "failed …". */
    private class Check(val context: Context, val page: String) {
        private val said = ArrayBlockingQueue<Result<String>>(1)
        private val main = Handler(Looper.getMainLooper())
        private var web: WebView? = null
        private var dialog: Dialog? = null

        private val show: Runnable = Runnable {
            val view = web ?: return@Runnable
            val activity = Phone.activity
            val front = (activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
            // Not over whatever else is on screen: it waits for the lyrics.
            if (activity == null || activity.isFinishing || !front || !lyricsInSight()) {
                main.postDelayed(show, LOOK_AGAIN)
                return@Runnable
            }
            (view.parent as? ViewGroup)?.removeView(view)
            dialog = Dialog(activity).apply {
                requestWindowFeature(Window.FEATURE_NO_TITLE)
                setContentView(view, ViewGroup.LayoutParams(dp(320), dp(420)))
                setOnCancelListener { said.offer(Result.failure(Exception("it was closed"))) }
                show()
            }
        }

        fun run(): String {
            main.post(::open)
            main.postDelayed(show, SHOW_AFTER)
            try {
                val answer = said.poll(GIVE_UP_AFTER, TimeUnit.SECONDS) ?: error("nobody answered it")
                return answer.getOrThrow()
            } finally {
                main.removeCallbacks(show)
                main.post {
                    dialog?.dismiss()
                    web?.destroy()
                    web = null
                }
            }
        }

        private fun dp(n: Int) = (n * context.resources.displayMetrics.density).toInt()

        @SuppressLint("SetJavaScriptEnabled")
        private fun open() {
            web = WebView(context).apply {
                setBackgroundColor(Color.rgb(17, 17, 17))
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                addJavascriptInterface(Bridge(), "nativeYtm")
                webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                        // The page tells the frame it expects to be in; at
                        // the top that is the page itself.
                        view.evaluateJavascript(
                            """
                            window.addEventListener('message', function (e) {
                              if (e.data && typeof e.data.type === 'string' && e.data.type.indexOf('turnstile-') === 0)
                                nativeYtm.said(JSON.stringify(e.data));
                            });
                            """.trimIndent(),
                            null,
                        )
                    }
                }
                loadUrl(page)
            }
        }

        inner class Bridge {
            @JavascriptInterface
            fun said(text: String) {
                val message = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (message.optString("type")) {
                    "turnstile-token" -> {
                        val token = message.optString("token")
                        said.offer(if (token.isEmpty()) Result.failure(Exception("an empty token")) else Result.success(token))
                    }
                    "turnstile-expired" -> main.post {
                        web?.evaluateJavascript("window.postMessage({ type: 'reset-turnstile' }, '*')", null)
                    }
                    "turnstile-error" -> said.offer(Result.failure(Exception("Cloudflare: ${message.opt("error")}")))
                    "turnstile-timeout" -> said.offer(Result.failure(Exception("Cloudflare timed out")))
                }
            }
        }
    }
}
