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

package ru.protonmod.next.data.network.dns

import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.decodeBase64
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * Pins [isEncryptedNegativeAnswer] to what the bundled OkHttp DoH client
 * actually throws. An OkHttp upgrade that changes the shape of a negative
 * answer fails here instead of silently restoring the DoT fall-through or,
 * worse, turning transport failures into NXDOMAIN.
 */
class DohNegativeAnswerTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `NXDOMAIN over DoH is a negative answer`() {
        answerWith(RCODE_NXDOMAIN)
        val failure = lookupFailure()
        assertTrue(describe(failure), isNegative(failure))
    }

    @Test
    fun `empty NOERROR answer is a negative answer`() {
        answerWith(RCODE_NOERROR)
        val failure = lookupFailure()
        assertTrue(describe(failure), isNegative(failure))
    }

    @Test
    fun `SERVFAIL is not a negative answer`() {
        answerWith(RCODE_SERVFAIL)
        val failure = lookupFailure()
        assertFalse(describe(failure), isNegative(failure))
    }

    @Test
    fun `HTTP error from the provider is not a negative answer`() {
        respondToEveryQuery { MockResponse().setResponseCode(500) }
        val failure = lookupFailure()
        assertFalse(describe(failure), isNegative(failure))
    }

    @Test
    fun `dropped connection is not a negative answer`() {
        respondToEveryQuery { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START) }
        val failure = lookupFailure()
        assertFalse(describe(failure), isNegative(failure))
    }

    @Test
    fun `wrapped transport failure is not a negative answer`() {
        val wrapped = UnknownHostException(OKHTTP_EMPTY_ANSWER_PREFIX + " dead.example.com")
        wrapped.initCause(IOException("connection reset"))
        assertFalse(isEncryptedNegativeAnswer(wrapped))
    }

    @Test
    fun `other unknown host failures are not negative answers`() {
        assertFalse(isEncryptedNegativeAnswer(UnknownHostException("private hosts not resolved")))
        assertFalse(
            isEncryptedNegativeAnswer(
                UnknownHostException("BootstrapDns called for dead.example.com instead of dns.example"),
            ),
        )
    }

    private fun doh(): DnsOverHttps =
        DnsOverHttps.Builder()
            .client(
                OkHttpClient.Builder()
                    .callTimeout(5, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .build(),
            )
            .url(server.url("/dns-query"))
            .includeIPv6(false)
            // Skips the public-suffix check, which has no bearing on how
            // answers are classified.
            .resolvePrivateAddresses(true)
            .build()

    private fun lookupFailure(): Exception {
        try {
            doh().lookup("dead.example.com")
        } catch (e: Exception) {
            return e
        }
        throw AssertionError("lookup unexpectedly succeeded")
    }

    private fun isNegative(e: Exception): Boolean =
        e is UnknownHostException && isEncryptedNegativeAnswer(e)

    private fun describe(e: Exception): String =
        "${e.javaClass.name}: ${e.message} (cause=${e.cause})"

    private fun respondToEveryQuery(response: () -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = response()
        }
    }

    /** Echoes each query back with [rcode] and an empty answer section. */
    private fun answerWith(rcode: Int) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val query = queryOf(request)
                val body = Buffer()
                    .write(query.substring(0, 2))
                    .writeShort(FLAGS_RESPONSE or rcode)
                    .writeShort(1)
                    .writeShort(0)
                    .writeShort(0)
                    .writeShort(0)
                    .write(query.substring(HEADER_SIZE, endOfQuestion(query)))
                return MockResponse()
                    .setHeader("Content-Type", "application/dns-message")
                    .setBody(body)
            }
        }
    }

    private fun queryOf(request: RecordedRequest): ByteString =
        request.requestUrl?.queryParameter("dns")?.decodeBase64()
            ?: request.body.readByteString()

    /** Offset just past the first question: labels, root byte, type and class. */
    private fun endOfQuestion(query: ByteString): Int {
        var offset = HEADER_SIZE
        while (query[offset].toInt() != 0) {
            offset += (query[offset].toInt() and 0xff) + 1
        }
        return offset + 1 + 4
    }

    private companion object {
        const val HEADER_SIZE = 12
        const val FLAGS_RESPONSE = 0x8180 // QR, RD, RA
        const val RCODE_NOERROR = 0
        const val RCODE_SERVFAIL = 2
        const val RCODE_NXDOMAIN = 3
    }
}
