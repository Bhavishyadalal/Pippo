// AccountHttp.kt

package com.mochyy.mochymusic.importer.account

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object AccountHttp {

    val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val client by lazy {
        HttpClient(OkHttp) {
            install(HttpTimeout) {
                connectTimeoutMillis = 15_000
                requestTimeoutMillis = 30_000
                socketTimeoutMillis = 30_000
            }
            // Never forward provider credentials, including custom headers, to a redirect.
            followRedirects = false
            engine {
                config {
                    followRedirects(false)
                    followSslRedirects(false)
                }
            }
            expectSuccess = false
        }
    }

    // Pagination and web-player URLs originate outside the app. Check the final destination
    // immediately before attaching any provider credentials, including on retried requests.
    private fun endpoint(url: String, service: String): String {
        val target = requireNotNull(url.toHttpUrlOrNull())
        require(target.isHttps && target.port == 443 && target.username.isEmpty() && target.password.isEmpty())
        val rest = target.encodedPath.startsWith("/v1/")
        require(when (service) {
            "Spotify" -> (target.host == "api.spotify.com" && rest) || isSpotifyQuery(url)
            "Apple Music" -> target.host == "amp-api.music.apple.com" && rest
            "Tidal" -> target.host == "api.tidal.com" && rest
            else -> false
        })
        return target.toString()
    }

    fun isSpotifyQuery(url: String): Boolean {
        val target = url.toHttpUrlOrNull() ?: return false
        return target.isHttps && target.port == 443 && target.host == "api-partner.spotify.com" &&
            target.username.isEmpty() && target.password.isEmpty() &&
            target.encodedPath.startsWith("/pathfinder/")
    }

    class Response(val status: Int, val body: String, val retryAfterSeconds: Long?)

    suspend fun get(url: String, headers: Map<String, String>, service: String): Response = try {
        val response = client.get(endpoint(url, service)) { headers.forEach { (name, value) -> header(name, value) } }
        Response(response.status.value, response.bodyAsText(), response.headers["Retry-After"]?.trim()?.toLongOrNull())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw AccountImportException("Couldn't reach $service. Check your connection.")
    }

    suspend fun post(url: String, headers: Map<String, String>, body: String, service: String): Response = try {
        val response = client.post(endpoint(url, service)) {
            headers.forEach { (name, value) -> header(name, value) }
            setBody(TextContent(body, ContentType.Application.Json))
        }
        Response(response.status.value, response.bodyAsText(), response.headers["Retry-After"]?.trim()?.toLongOrNull())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw AccountImportException("Couldn't reach $service. Check your connection.")
    }

    fun parse(body: String): JsonObject? = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()

    /**
     * A library read: waits out rate limits, and turns failures into messages a user can act on.
     * Returns null for a 404 when [notFoundAsNull], which some services use for an empty list.
     */
    suspend fun getJson(
        url: String,
        headers: Map<String, String>,
        service: String,
        notFoundAsNull: Boolean = false,
    ): JsonObject? {
        repeat(MAX_ATTEMPTS) { attempt ->
            val response = get(url, headers, service)
            when {
                response.status in 200..299 ->
                    return parse(response.body) ?: throw AccountImportException("$service sent something we couldn't read.")
                response.status == 429 || response.status == 502 || response.status == 503 -> {
                    if (attempt == MAX_ATTEMPTS - 1) return@repeat
                    val waitSeconds = (response.retryAfterSeconds ?: (2L shl attempt)).coerceIn(1, 30)
                    delay(waitSeconds * 1000)
                }
                response.status == 401 ->
                    throw AccountImportException("$service signed you out. Sign in again.", signedOut = true)
                response.status == 404 && notFoundAsNull -> return null
                response.status == 403 ->
                    throw AccountImportException("$service won't share this one (403).")
                else -> throw AccountImportException("$service answered with an error (${response.status}).")
            }
        }
        throw AccountImportException("$service is busy right now. Try again in a minute.")
    }

    private const val MAX_ATTEMPTS = 5
}
