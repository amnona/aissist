package com.aissist

import com.aissist.data.ServerImport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinksTest {
    @Test fun normalizeBaseUrl() {
        assertEquals("https://box.tail1234.ts.net", ServerImport.normalizeBaseUrl(" box.tail1234.ts.net "))
        assertEquals("http://10.0.2.2:8000", ServerImport.normalizeBaseUrl("http://10.0.2.2:8000/"))
        assertEquals("https://a.b", ServerImport.normalizeBaseUrl("https://a.b/api/v1/"))
        assertEquals("", ServerImport.normalizeBaseUrl("  "))
    }

    @Test fun parsesSetupLinkWithEncodedValues() {
        val link = "aissist://setup?url=https%3A%2F%2Fbox.tail1234.ts.net&token=abc-_DEF123%3D"
        assertEquals(ServerImport.Link("https://box.tail1234.ts.net", "abc-_DEF123="), ServerImport.parseSetupLink(link))
    }

    @Test fun parsesUnencodedUrlAndIgnoresExtraParams() {
        val link = "aissist://setup?token=t0k&url=http://192.168.1.5:8000&v=1"
        assertEquals(ServerImport.Link("http://192.168.1.5:8000", "t0k"), ServerImport.parseSetupLink(link))
    }

    @Test fun rejectsOtherLinks() {
        assertNull(ServerImport.parseSetupLink("https://setup?url=x&token=y"))
        assertNull(ServerImport.parseSetupLink("aissist://other?url=x&token=y"))
        assertNull(ServerImport.parseSetupLink("aissist://setup?url=https%3A%2F%2Fx"))
        assertNull(ServerImport.parseSetupLink("aissist://setup?url=&token=y"))
        assertNull(ServerImport.parseSetupLink("aissist://setup"))
        assertNull(ServerImport.parseSetupLink("not a uri at all ::"))
    }
}
