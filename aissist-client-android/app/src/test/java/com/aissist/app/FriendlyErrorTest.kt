package com.aissist.app

import com.aissist.app.data.Repository
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class FriendlyErrorTest {
    private fun msg(e: Throwable) = Repository.friendlyError(e)

    @Test fun `each network failure names its cause and keeps the system message`() {
        val dns = msg(UnknownHostException("Unable to resolve host \"mac.tail.ts.net\""))
        assertTrue(dns, dns.startsWith("Can't find the server's name") && dns.contains("mac.tail.ts.net"))

        val tls = msg(SSLHandshakeException("Hostname mac not verified"))
        assertTrue(tls, tls.startsWith("The secure connection failed") && tls.contains("not verified"))

        val refused = msg(ConnectException("Failed to connect to /127.0.0.1:8000"))
        assertTrue(refused, refused.startsWith("Nothing answered") && refused.contains("127.0.0.1:8000"))

        val timeout = msg(SocketTimeoutException("connect timed out"))
        assertTrue(timeout, timeout.startsWith("The server didn't answer in time"))
    }

    @Test fun `other IO errors show their type`() {
        val other = msg(IOException("unexpected end of stream"))
        assertTrue(other, other.contains("IOException: unexpected end of stream"))
    }
}
