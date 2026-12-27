package com.aissist

import com.aissist.data.Repository
import com.aissist.engine.HttpStatusException
import com.aissist.engine.LlmException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class FriendlyErrorTest {
    private fun msg(e: Throwable) = Repository.friendlyError(e)

    @Test fun `OpenRouter key and credit problems say what to do`() {
        assertTrue(msg(LlmException("x", status = 401)).contains("API key"))
        assertTrue(msg(LlmException("x", status = 402)).contains("credits"))
        assertEquals("boom", msg(LlmException("boom", status = 500)))
    }

    @Test fun `each network failure names its cause and keeps the system message`() {
        val dns = msg(UnknownHostException("Unable to resolve host \"openrouter.ai\""))
        assertTrue(dns, dns.startsWith("Can't find that address") && dns.contains("openrouter.ai"))
        val tls = msg(SSLHandshakeException("Hostname mac not verified"))
        assertTrue(tls, tls.startsWith("The secure connection failed") && tls.contains("not verified"))
        val refused = msg(ConnectException("Failed to connect to /127.0.0.1:8000"))
        assertTrue(refused, refused.startsWith("Nothing answered") && refused.contains("127.0.0.1:8000"))
        assertTrue(msg(SocketTimeoutException("timeout")).startsWith("No answer in time"))
        assertTrue(msg(HttpStatusException(401, "x")).contains("token"))
    }

    @Test fun `other IO errors show their type`() {
        val other = msg(IOException("unexpected end of stream"))
        assertTrue(other, other.contains("IOException: unexpected end of stream"))
    }
}
