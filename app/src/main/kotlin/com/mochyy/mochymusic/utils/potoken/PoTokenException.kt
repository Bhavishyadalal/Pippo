// PoTokenException.kt

package com.mochyy.mochymusic.utils.potoken

class PoTokenException(message: String) : Exception(message)

class BadWebViewException(message: String) : Exception(message)

fun buildExceptionForJsError(error: String): Exception {
    return if (error.contains("SyntaxError"))
        BadWebViewException("WebView script syntax error")
    else
        PoTokenException("WebView script execution failed")
}
