/*
 * Copyright (C) 2026 SMH01
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package ru.protonmod.next.utils

import io.sentry.SentryEvent
import kotlinx.coroutines.CancellationException
import retrofit2.HttpException
import ru.protonmod.next.data.repository.ProtonApiException
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Decides which Sentry events describe the user's network, the OS or an upstream server rather
 * than a defect in the app. Such events made up the vast majority of reports and buried crashes.
 */
internal object SentryNoiseFilter {
    /**
     * HTTP statuses the Proton API returns for situations the UI already handles and explains:
     * expired sessions, restricted access, wrong credentials, captcha/human-verification steps and
     * rate limiting. Reporting them buries real defects under user-driven noise.
     */
    private val EXPECTED_HTTP_CODES = setOf(400, 401, 403, 408, 409, 422, 429)

    /** Guards against a self-referencing cause chain. */
    private const val MAX_CAUSE_DEPTH = 16

    /** Path segments at least this long are treated as identifiers when tagging HTTP failures. */
    private const val ID_SEGMENT_MIN_LENGTH = 16

    /**
     * Matched by name: one type is internal to OkHttp and the Android ones must not be class-loaded
     * on API levels that lack them.
     */
    private val NOISE_CLASS_NAMES = setOf(
        // HTTP/2 connection torn down by a middlebox or the server (ANDROID-220).
        "okhttp3.internal.http2.ConnectionShutdownException",
        // The system server died while the framework restarts (ANDROID-23G/24D).
        "android.os.DeadSystemException",
        // The device storage is full (ANDROID-24A).
        "android.database.sqlite.SQLiteFullException",
        // 5xx answers recorded by the OkHttp integration: the upstream server is down, which the
        // app cannot fix (ANDROID-22Y/20D/24M/27Y). HTTP breadcrumbs keep them as context.
        "io.sentry.exception.SentryHttpClientException",
    )

    /** Lower-case fragments of transport failures that only exist as plain [IOException]s. */
    private val NOISE_IO_MARKERS = listOf(
        "socket",
        "connection",
        "reset",
        // A proxy or DPI box answered HTTP/2 with garbage (ANDROID-203/246).
        "settings preface",
        // Storage full while DataStore writes its file (ANDROID-14W/244).
        "freespace",
        "inoperable file",
        "no space left",
    )

    /**
     * Lower-case fragments of messages that earlier releases reported without an exception for
     * expected conditions. Current code logs them as warnings; this keeps old builds quiet too.
     */
    private val NOISE_MESSAGE_MARKERS = listOf(
        "proxy connection failed",
        "failed even with doh fallback ip",
        "ota update fetch failed",
        "ota endpoint returned non-json",
        "refresh request failed",
        "webview error",
        "net::err_",
    )

    fun isNoise(event: SentryEvent): Boolean {
        if (isNoise(event.throwable)) return true
        if (event.exceptions?.any { "${it.module}.${it.type}" in NOISE_CLASS_NAMES } == true) return true
        // Message markers apply only to exception-less reports, never to a real stack trace.
        if (event.throwable != null || !event.exceptions.isNullOrEmpty()) return false
        return isNoiseMessage(event.message?.formatted ?: event.message?.message)
    }

    fun isNoise(throwable: Throwable?): Boolean {
        var current = throwable ?: return false
        // Coroutines and Retrofit routinely wrap transport failures and cancellations, so the
        // interesting type is often a cause rather than the exception that was captured.
        repeat(MAX_CAUSE_DEPTH) {
            if (isNoiseCause(current)) return true
            current = current.cause ?: return false
        }
        return false
    }

    fun isNoiseMessage(message: String?): Boolean {
        val normalized = message?.lowercase() ?: return false
        return NOISE_MESSAGE_MARKERS.any { normalized.contains(it) }
    }

    /** Status and identifier-free endpoint path of the first Retrofit HTTP failure in the chain. */
    fun httpFailureTags(throwable: Throwable?): Map<String, String> {
        var current = throwable
        repeat(MAX_CAUSE_DEPTH) {
            val failure = current ?: return emptyMap()
            if (failure is HttpException) {
                val tags = mutableMapOf("http.status" to failure.code().toString())
                failure.response()?.raw()?.request?.url?.encodedPath?.let { path ->
                    tags["http.path"] = normalizePath(path)
                }
                return tags
            }
            current = failure.cause
        }
        return emptyMap()
    }

    /** Collapses identifier-like segments (tokens, IDs, serials) so no user data reaches a tag. */
    internal fun normalizePath(path: String): String = path.split('/').joinToString("/") { segment ->
        val looksLikeId = segment.length >= ID_SEGMENT_MIN_LENGTH ||
            (segment.length > 6 && segment.any(Char::isDigit))
        if (looksLikeId) "{id}" else segment
    }

    private fun isNoiseCause(throwable: Throwable): Boolean {
        if (throwable.javaClass.name in NOISE_CLASS_NAMES) return true
        val message = throwable.message?.lowercase().orEmpty()
        return when (throwable) {
            is HttpException -> throwable.code() in EXPECTED_HTTP_CODES
            is ProtonApiException -> throwable.code in EXPECTED_HTTP_CODES
            is SocketTimeoutException,
            is SocketException,
            is UnknownHostException,
            // Handshake, certificate pinning, hostname and TLS record failures: interception or
            // DPI on the user's network (ANDROID-20Y/206/20C/23N and their duplicates).
            is SSLException,
            is CancellationException,
            is EOFException -> true
            is IOException -> NOISE_IO_MARKERS.any { message.contains(it) }
            // The platform refused to start a service in a dying process (ANDROID-23C).
            is SecurityException -> message.contains("process is bad")
            else -> false
        }
    }
}
