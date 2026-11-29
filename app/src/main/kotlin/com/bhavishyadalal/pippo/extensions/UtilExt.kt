// UtilExt.kt

package com.bhavishyadalal.pippo.extensions

fun <T> tryOrNull(block: () -> T): T? =
    try {
        block()
    } catch (e: Exception) {
        null
    }
