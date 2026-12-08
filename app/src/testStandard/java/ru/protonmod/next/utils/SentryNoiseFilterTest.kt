package ru.protonmod.next.utils

import io.sentry.SentryEvent
import io.sentry.protocol.Message
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.net.ConnectException
import javax.net.ssl.SSLPeerUnverifiedException

class SentryNoiseFilterTest {
    @Test fun `transport failures are noise even when wrapped`() {
        val wrapped = RuntimeException("API call failed", ConnectException("Failed to connect to /127.0.0.1:1080"))
        assertTrue(SentryNoiseFilter.isNoise(wrapped))
        assertTrue(SentryNoiseFilter.isNoise(SSLPeerUnverifiedException("Certificate pinning failure!")))
        assertTrue(SentryNoiseFilter.isNoise(IOException("Expected a SETTINGS preface")))
        assertTrue(SentryNoiseFilter.isNoise(SecurityException("Unable to start service: process is bad")))
    }

    @Test fun `app defects are still reported`() {
        assertFalse(SentryNoiseFilter.isNoise(IllegalStateException("No IPv4 address found")))
        assertFalse(SentryNoiseFilter.isNoise(NullPointerException()))
        assertFalse(SentryNoiseFilter.isNoise(SecurityException("Package android does not belong to 10123")))
        assertFalse(SentryNoiseFilter.isNoise(httpException(404)))
        assertFalse(SentryNoiseFilter.isNoise(null as Throwable?))
    }

    @Test fun `expected API statuses are noise`() {
        assertTrue(SentryNoiseFilter.isNoise(httpException(401)))
        assertTrue(SentryNoiseFilter.isNoise(httpException(429)))
    }

    @Test fun `exception-less messages from old releases are filtered`() {
        val noise = SentryEvent().apply {
            message = Message().apply { formatted = "Proxy connection failed for https://vpn-api.proton.me/: ECONNREFUSED" }
        }
        assertTrue(SentryNoiseFilter.isNoise(noise))
        val real = SentryEvent().apply { message = Message().apply { formatted = "Libbox setup failed" } }
        assertFalse(SentryNoiseFilter.isNoise(real))
    }

    @Test fun `message markers never hide a real exception`() {
        val event = SentryEvent(IllegalStateException("boom")).apply {
            message = Message().apply { formatted = "Proxy connection failed" }
        }
        assertFalse(SentryNoiseFilter.isNoise(event))
    }

    @Test fun `http failures are tagged with an identifier-free path`() {
        val failure = RuntimeException(httpException(404, "https://vpn-api.proton.me/vpn/v1/certificate/Zm9vYmFyYmF6cXV4MTIzNDU2"))
        val tags = SentryNoiseFilter.httpFailureTags(failure)
        assertEquals("404", tags["http.status"])
        assertEquals("/vpn/v1/certificate/{id}", tags["http.path"])
        assertTrue(SentryNoiseFilter.httpFailureTags(IOException("x")).isEmpty())
    }

    private fun httpException(code: Int, url: String = "https://vpn-api.proton.me/core/v4/users"): HttpException {
        val raw = okhttp3.Response.Builder()
            .request(Request.Builder().url(url).build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("HTTP $code")
            .build()
        return HttpException(Response.error<Any>("".toResponseBody(), raw))
    }
}
