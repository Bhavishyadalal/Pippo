// UriUtils.kt

package com.bhavishyadalal.pippo.ui.utils

import android.content.Context
import android.widget.Toast
import androidx.compose.ui.platform.UriHandler
import com.bhavishyadalal.pippo.R

fun UriHandler.safeOpenUri(context: Context, uri: String) {
    if (uri.isBlank()) return

    runCatching {
        openUri(uri)
    }.onFailure {
        Toast.makeText(
            context,
            context.getString(R.string.pc_error_no_app),
            Toast.LENGTH_SHORT
        ).show()
    }
}
