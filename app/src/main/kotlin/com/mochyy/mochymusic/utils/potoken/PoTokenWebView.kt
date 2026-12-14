// PoTokenWebView.kt

package com.mochyy.mochymusic.utils.potoken

import android.content.Context
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.annotation.MainThread
import com.mochyy.mochymusic.utils.PendingRequests
import kotlinx.coroutines.CompletableDeferred
import com.music.innertube.YouTube
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import timber.log.Timber
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class PoTokenWebView private constructor(
    context: Context,
) {
    private val webView = WebView(context)
    private val scope = MainScope()
    private val ready = CompletableDeferred<Unit>()
    private val activeCalls = mutableSetOf<okhttp3.Call>() // Main only
    private val requests = PendingRequests<Continuation<String>>()
    @Volatile private var closed = false
    private val exceptionHandler = CoroutineExceptionHandler { _, t ->
        fail(t)
    }
    @Volatile private var expirationInstant: Instant = Instant.EPOCH

    init {
        val webViewSettings = webView.settings

        webViewSettings.javaScriptEnabled = true
        webViewSettings.userAgentString = USER_AGENT
        webViewSettings.blockNetworkLoads = true

        webView.addJavascriptInterface(this, JS_INTERFACE)

        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                // Console output may include credentials, session identifiers and raw responses.
                if (m.message().contains("Uncaught")) {
                    fail(BadWebViewException("Uncaught script error at line ${m.lineNumber()}"))
                }
                return true
            }
        }
    }

    private fun loadHtmlAndObtainBotguard() {
        Timber.tag(TAG).d("loadHtmlAndObtainBotguard() called")

        scope.launch(exceptionHandler) {
            val html = withContext(Dispatchers.IO) {
                webView.context.assets.open("po_token.html").bufferedReader().use { it.readText() }
            }

            val data = html.replaceFirst("</script>", "\n$JS_INTERFACE.downloadAndRunBotguard()</script>")
            webView.loadDataWithBaseURL("https://www.youtube.com", data, "text/html", "utf-8", null)
        }
    }

    @JavascriptInterface
    fun downloadAndRunBotguard() {
        Timber.tag(TAG).d("downloadAndRunBotguard() called")

        makeBotguardServiceRequest(
            "https://www.youtube.com/api/jnn/v1/Create",
            "[ \"$REQUEST_KEY\" ]",
        ) { responseBody ->
            val parsedChallengeData = parseChallengeData(responseBody)
            webView.evaluateJavascript(
                """try {
                    data = $parsedChallengeData
                    runBotGuard(data).then(function (result) {
                        this.webPoSignalOutput = result.webPoSignalOutput
                        $JS_INTERFACE.onRunBotguardResult(result.botguardResponse)
                    }, function (error) {
                        $JS_INTERFACE.onJsInitializationError(error + "\n" + error.stack)
                    })
                } catch (error) {
                    $JS_INTERFACE.onJsInitializationError(error + "\n" + error.stack)
                }""",
                null
            )
        }
    }

    @JavascriptInterface
    fun onJsInitializationError(error: String) {
        scope.launch { fail(buildExceptionForJsError(error)) }
    }

    @JavascriptInterface
    fun onRunBotguardResult(botguardResponse: String) {
        makeBotguardServiceRequest(
            "https://www.youtube.com/api/jnn/v1/GenerateIT",
            "[ \"$REQUEST_KEY\", \"$botguardResponse\" ]",
        ) { responseBody ->
            try {
                val (integrityToken, expirationTimeInSeconds) = parseIntegrityTokenData(responseBody)

                expirationInstant = Instant.now().plusSeconds(expirationTimeInSeconds).minus(10, ChronoUnit.MINUTES)

                Timber.tag(TAG).d("Evaluating createPoTokenMinter JavaScript...")
                webView.evaluateJavascript(
                    """try {
                        this.integrityToken = $integrityToken
                        createPoTokenMinter(webPoSignalOutput, integrityToken).then(function() {
                            $JS_INTERFACE.onMinterCreated()
                        }).catch(function(error) {
                            $JS_INTERFACE.onJsInitializationError(error + "\n" + (error.stack || ''))
                        })
                    } catch (error) {
                        $JS_INTERFACE.onJsInitializationError(error + "\n" + error.stack)
                    }""",
                    null
                )
            } catch (e: Exception) {
                fail(PoTokenException("Invalid integrity response (${e.javaClass.simpleName})"))
            }
        }
    }

    @JavascriptInterface
    fun onMinterCreated() {
        if (expirationInstant == Instant.EPOCH) {
            scope.launch { fail(PoTokenException("Unexpected initialization callback")) }
        } else {
            ready.complete(Unit)
        }
    }

    suspend fun generatePoToken(identifier: String): String = withContext(Dispatchers.Main) {
        withTimeoutOrNull(MINT_TIMEOUT_MS) { mintPoToken(identifier) }
            ?: throw PoTokenException("Token request timed out")
    }

    private suspend fun mintPoToken(identifier: String): String =
        suspendCancellableCoroutine { cont ->
            val id = requests.register(cont)
            if (id == null) {
                cont.resumeWithException(PoTokenException("WebView closed"))
                return@suspendCancellableCoroutine
            }
            cont.invokeOnCancellation { requests.take(id) }
            if (!cont.isActive) return@suspendCancellableCoroutine
            try {
                // Keep the callback ID local to this invocation. Only byte literals enter the script.
                webView.evaluateJavascript(
                    """(function(requestId) {
                        try {
                            obtainPoToken(${stringToU8(identifier)}).then(function(bytes) {
                                $JS_INTERFACE.onObtainPoTokenResult(requestId, bytes.join(","))
                            }).catch(function(error) {
                                $JS_INTERFACE.onObtainPoTokenError(requestId, String(error))
                            })
                        } catch (error) {
                            $JS_INTERFACE.onObtainPoTokenError(requestId, String(error))
                        }
                    })("$id")""",
                    null
                )
            } catch (error: Exception) {
                requests.take(id)?.resumeWithException(error)
            }
        }

    @JavascriptInterface
    fun onObtainPoTokenError(id: String, error: String) {
        requests.take(id)?.resumeWithException(buildExceptionForJsError(error))
    }

    @JavascriptInterface
    fun onObtainPoTokenResult(id: String, poTokenU8: String) {
        val request = requests.take(id) ?: return
        val token = try {
            u8ToBase64(poTokenU8)
        } catch (error: IllegalArgumentException) {
            request.resumeWithException(PoTokenException("Invalid token encoding"))
            return
        }
        request.resume(token)
    }

    val isExpired: Boolean
        get() = closed || Instant.now().isAfter(expirationInstant)

    private fun makeBotguardServiceRequest(
        url: String,
        data: String,
        handleResponseBody: (String) -> Unit,
    ) {
        scope.launch(exceptionHandler) {
            val requestBuilder = okhttp3.Request.Builder()
                .post(data.toRequestBody())
                .headers(mapOf(
                    "User-Agent" to USER_AGENT,
                    "Accept" to "application/json",
                    "Content-Type" to "application/json+protobuf",
                    "x-goog-api-key" to GOOGLE_API_KEY,
                    "x-user-agent" to "grpc-web-javascript/0.1",
                ).toHeaders())
                .url(url)
            val call = httpClient.newCall(requestBuilder.build())
            activeCalls.add(call)
            val body = try {
                withContext(Dispatchers.IO) {
                    call.execute().use { response ->
                        if (response.code != 200) throw PoTokenException("Invalid response code: ${response.code}")
                        response.body.string()
                    }
                }
            } finally {
                activeCalls.remove(call)
            }
            handleResponseBody(body)
        }
    }

    @MainThread
    fun close() = fail(PoTokenException("WebView closed"))

    @MainThread
    private fun fail(error: Throwable) {
        if (closed) return
        closed = true
        scope.cancel()
        activeCalls.forEach { it.cancel() }
        activeCalls.clear()
        ready.completeExceptionally(error)
        requests.close().forEach { it.resumeWithException(error) }
        // clearCache(true) would also evict every other WebView's cache in this app.
        webView.stopLoading()
        webView.removeJavascriptInterface(JS_INTERFACE)
        webView.onPause()
        webView.removeAllViews()
        webView.destroy()
    }

    companion object {
        private const val TAG = "PoTokenWebView"
        private const val GOOGLE_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
        private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.3"
        private const val JS_INTERFACE = "PoTokenWebView"

        /** Cold start: WebView boot plus the BotGuard bootstrap round trips. */
        private const val COLD_START_TIMEOUT_MS = 45_000L

        /** Warm path: the engine is already up, so minting one token should be quick. */
        private const val MINT_TIMEOUT_MS = 10_000L

        private val httpClient = OkHttpClient.Builder()
            .proxy(YouTube.proxy)
            .callTimeout(COLD_START_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()

        /**
         * Booting BotGuard is the step that can silently never finish - the WebView simply
         * stops making progress and the continuation is never resumed. Without a bound on it
         * the caller waits forever, which on the playback path means a track that buffers
         * indefinitely and never raises an error anyone can see.
         */
        suspend fun getNewPoTokenGenerator(context: Context): PoTokenWebView {
            var pending: PoTokenWebView? = null
            try {
                return withContext(Dispatchers.Main) {
                    val engine = PoTokenWebView(context)
                    pending = engine
                    engine.loadHtmlAndObtainBotguard()
                    withTimeoutOrNull(COLD_START_TIMEOUT_MS) { engine.ready.await() }
                        ?: throw PoTokenException("WebView initialization timed out")
                    engine
                }
            } catch (failure: Throwable) {
                withContext(NonCancellable + Dispatchers.Main.immediate) { pending?.close() }
                throw failure
            }
        }
    }
}
