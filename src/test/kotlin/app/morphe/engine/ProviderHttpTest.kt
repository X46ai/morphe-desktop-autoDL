package app.morphe.engine

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlin.test.*

class ProviderHttpTest {
    private class Response(val status: Int, val headers: Map<String, String> = emptyMap()) :
        HttpURLConnection(URI("https://example.test/").toURL()) {
        var closed = false
        override fun connect() {}
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getHeaderField(name: String) = headers[name]
        override fun getInputStream() = byteArrayOf(1, 2, 3).inputStream()
    }

    @Test fun oneRetryWithServerDelay() {
        val retry = MirrorRetry()
        val response = Response(403, mapOf("Retry-After" to "3"))
        assertEquals(3000L, retry.delayMillis(response))
        assertNull(retry.delayMillis(response))
        assertEquals(1500L, MirrorRetry().delayMillis(Response(403)))
        assertEquals(2000L, MirrorRetry().delayMillis(
            Response(403, mapOf("Retry-After" to "Thu, 01 Jan 1970 00:00:02 GMT")), 0))
    }

    @Test fun noRetryDuringLongWaitOrChallenge() {
        for (headers in listOf(mapOf("Retry-After" to "60"), mapOf("Retry-After" to "invalid"),
            mapOf("cf-mitigated" to "challenge"), mapOf("X-RateLimit-Remaining" to "0"),
            mapOf("WWW-Authenticate" to "Basic"))) {
            assertNull(MirrorRetry().delayMillis(Response(403, headers)))
        }
        assertNull(MirrorRetry().delayMillis(Response(429)))
    }

    @Test fun ignoredRangeUsesSameStreamAndDoesNotRetryDenials() {
        for (status in listOf(200, 403, 429)) {
            val response = Response(status)
            val calls = mutableListOf<Boolean>()
            assertSame(response, UptodownGuard(setOf(42)).probe({ calls.add(it); response }, {}))
            assertEquals(listOf(true), calls)
            assertFalse(response.closed)
        }
    }

    @Test fun partialResponseCannotBeMistakenForTheFullFile() {
        for (status in listOf(206, 416)) {
            val partial = Response(status, mapOf("Content-Range" to "bytes 0-2/888"))
            val full = Response(200)
            val calls = mutableListOf<Boolean>()
            assertSame(full, UptodownGuard(setOf(42)).probe({
                calls.add(it)
                if (it) partial else full
            }, {}, knownCode = 42))
            assertEquals(listOf(true, false), calls)
            assertTrue(partial.closed)
        }
        val invalid = Response(206, mapOf("Content-Range" to "bytes 99-101/888"))
        assertFailsWith<IOException> { UptodownGuard(setOf(42)).probe({ invalid }, {}) }
        assertTrue(invalid.closed)
    }

    @Test fun onlyMatchingBuildStartsFullTransfer() {
        val guard = UptodownGuard(setOf(42))
        val full = mutableListOf<Int>()
        val checked = mutableListOf<Int>()
        for (i in 1..48) {
            guard.start("file-$i")
            try {
                guard.probe({ range ->
                    if (range) {
                        checked += i
                        Response(206, mapOf("Content-Range" to "bytes 0-2/888"))
                    } else {
                        full += i
                        Response(200)
                    }
                }, {}, knownCode = i.toLong())
                break
            } catch (_: IOException) {}
        }
        assertEquals((1..42).toList(), checked)
        assertEquals(listOf(42), full)
    }

    @Test fun unknownPrefixDoesNotStartUnverifiedTransfer() {
        val response = Response(206, mapOf("Content-Range" to "bytes 0-2/888"))
        assertFailsWith<IOException> {
            UptodownGuard(setOf(42)).probe({ range -> assertTrue(range); response }, {})
        }
        assertTrue(response.closed)
    }
}
