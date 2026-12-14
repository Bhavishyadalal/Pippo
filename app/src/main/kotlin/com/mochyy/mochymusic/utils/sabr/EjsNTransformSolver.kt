// EjsNTransformSolver.kt

package com.mochyy.mochymusic.utils.sabr

import android.content.Context
import android.net.Uri
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import com.mochyy.mochymusic.utils.cipher.CipherDeobfuscator
import com.mochyy.mochymusic.utils.cipher.PlayerJsFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.mochyy.mochymusic.utils.WebViewRequests
import com.mochyy.mochymusic.utils.openPlaybackView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File

object EjsNTransformSolver {
    private const val TAG = "mochy_EjsNSolver"

    private val access = Mutex()
    private var solverWebView: SolverWebView? = null

    suspend fun transformNParamInUrl(url: String): String {
        val nMatch = Regex("[?&]n=([^&]+)").find(url)
        if (nMatch == null) {
            Timber.tag(TAG).d("No 'n' parameter in SABR URL")
            return url
        }
        val nValue = Uri.decode(nMatch.groupValues[1])

        return access.withLock {
            val solver = getOrCreateSolver()
            if (solver == null) {
                return@withLock url
            }

            if (!solver.nFunctionAvailable) {
                Timber.tag(TAG).e("EJS n-solver not available")
                return@withLock url
            }

            try {
                val transformed = solver.transformN(nValue)
                url.replaceFirst(
                    Regex("([?&])n=[^&]+"),
                    "$1n=${Uri.encode(transformed)}"
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Timber.tag(TAG).e("Playback transform failed (%s)", e.javaClass.simpleName)
                url
            }
        }
    }

    private suspend fun getOrCreateSolver(): SolverWebView? {
        solverWebView?.let { return it }

        val result = PlayerJsFetcher.getPlayerJs(forceRefresh = false) ?: return null
        return try {
            SolverWebView.create(CipherDeobfuscator.appContext, result.first).also { solverWebView = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag(TAG).e("Could not initialize playback WebView (%s)", error.javaClass.simpleName)
            null
        }
    }

    suspend fun close() {
        access.withLock {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                solverWebView?.close()
                solverWebView = null
            }
        }
    }

    class SolverWebView private constructor(
        context: Context,
        private val playerJs: String,
    ) {
        private val webView = WebView(context)
        private val ready = CompletableDeferred<Unit>()
        private val requests = WebViewRequests()

        @Volatile
        var nFunctionAvailable: Boolean = false
            private set

        init {
            val settings = webView.settings
            @Suppress("SetJavaScriptEnabled")
            settings.javaScriptEnabled = true
            settings.allowFileAccess = true
            @Suppress("DEPRECATION")
            settings.allowFileAccessFromFileURLs = true
            settings.blockNetworkLoads = true

            webView.addJavascriptInterface(this, "EjsBridge")

            webView.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                    val msg = m.message()
                    if (msg.contains("Uncaught")) {
                        Timber.tag(TAG).e("EJS WebView error at line %d", m.lineNumber())
                    }
                    return true
                }
            }
        }

        private suspend fun loadSolverAndPlayer() {
            val context = webView.context
            val cacheDir = File(context.cacheDir, "ejs_solver")
            withContext(Dispatchers.IO) {
                cacheDir.mkdirs()

                val assetManager = context.assets
                for (file in listOf("meriyah.js", "astring.js", "yt.solver.core.js")) {
                    assetManager.open("solver/$file").use { input ->
                        File(cacheDir, file).outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                }

                File(cacheDir, "player.js").writeText(playerJs)
                Timber.tag(TAG).d("EJS solver assets written (${playerJs.length} chars)")
            }

            val html = """<!DOCTYPE html>
<html><head>
<script src="meriyah.js"></script>
<script src="astring.js"></script>
<script src="yt.solver.core.js"></script>
<script>
var _nSolver = null;

function initSolver() {
    try {
        EjsBridge.onLog('Reading player.js via XHR...');
        var xhr = new XMLHttpRequest();
        xhr.open('GET', 'player.js', true);
        xhr.onload = function() {
            try {
                var playerCode = xhr.responseText;
                if (!playerCode || playerCode.length < 1000) {
                    EjsBridge.onSolverError('Player JS too small: ' + (playerCode ? playerCode.length : 0));
                    return;
                }
                EjsBridge.onLog('Preprocessing with EJS solver (' + playerCode.length + ' chars)...');

                var result = jsc({
                    type: 'player',
                    player: playerCode,
                    requests: [],
                    output_preprocessed: true
                });

                if (result.type === 'error') {
                    EjsBridge.onSolverError('EJS preprocess: ' + result.error);
                    return;
                }

                EjsBridge.onLog('Evaluating preprocessed code...');
                var resultObj = {n: null, sig: null};
                (new Function('_result', result.preprocessed_player))(resultObj);

                _nSolver = resultObj.n;
                EjsBridge.onSolverReady((typeof _nSolver === 'function').toString());
            } catch(e) {
                EjsBridge.onSolverError(e.toString() + '\n' + (e.stack || ''));
            }
        };
        xhr.onerror = function() {
            EjsBridge.onSolverError('XHR failed to read player.js');
        };
        xhr.send();
    } catch(e) {
        EjsBridge.onSolverError(e.toString() + '\n' + (e.stack || ''));
    }
}

function transformN(requestId, nValue) {
    try {
        if (!_nSolver) {
            EjsBridge.onNError(requestId, 'N solver not available');
            return;
        }
        var result = _nSolver(nValue);
        if (result === undefined || result === null) {
            EjsBridge.onNError(requestId, 'N solver returned null/undefined');
            return;
        }
        EjsBridge.onNResult(requestId, String(result));
    } catch(e) {
        EjsBridge.onNError(requestId, e.toString() + '\n' + (e.stack || ''));
    }
}
</script>
</head><body onload="initSolver()"></body></html>"""

            webView.loadDataWithBaseURL(
                "file://${cacheDir.absolutePath}/",
                html, "text/html", "utf-8", null
            )
        }

        @JavascriptInterface
        fun onLog(message: String) {
            Timber.tag(TAG).d("Playback script progress")
        }

        @JavascriptInterface
        fun onSolverReady(nAvailable: String) {
            nFunctionAvailable = nAvailable == "true"
            Timber.tag(TAG).d("EJS solver ready: n=$nFunctionAvailable")
            ready.complete(Unit)
        }

        @JavascriptInterface
        fun onSolverError(error: String) {
            ready.completeExceptionally(SabrException("Playback script initialization failed"))
        }

        suspend fun transformN(nValue: String): String {
            if (!nFunctionAvailable) {
                throw SabrException("EJS n-transform not available")
            }

            return requests.request { id ->
                webView.evaluateJavascript("transformN('$id', '${escapeJsString(nValue)}')", null)
            }
        }

        @JavascriptInterface
        fun onNResult(id: String, result: String) = requests.success(id, result)

        @JavascriptInterface
        fun onNError(id: String, error: String) = requests.failure(id, SabrException("Playback transform failed"))

        fun close() {
            requests.close()
            webView.stopLoading()
            webView.removeJavascriptInterface("EjsBridge")
            webView.onPause()
            webView.removeAllViews()
            webView.destroy()
            Timber.tag(TAG).d("EJS solver WebView closed")
        }

        private fun escapeJsString(s: String): String {
            return s.replace("\\", "\\\\")
                .replace("'", "\\'")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
        }

        companion object {
            suspend fun create(context: Context, playerJs: String): SolverWebView {
                return openPlaybackView(
                    create = { SolverWebView(context, playerJs) },
                    initialize = {
                        it.loadSolverAndPlayer()
                        it.ready.await()
                    },
                    close = { it.close() },
                )
            }
        }
    }
}
