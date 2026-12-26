package com.aissist.app

import com.aissist.app.data.api.Links
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinksTest {
    @Test fun normalizeBaseUrl() {
        assertEquals("https://box.tail1234.ts.net/", Links.normalizeBaseUrl(" box.tail1234.ts.net "))
        assertEquals("http://10.0.2.2:8000/", Links.normalizeBaseUrl("http://10.0.2.2:8000"))
        assertEquals("https://a.b/", Links.normalizeBaseUrl("https://a.b/"))
        assertEquals("", Links.normalizeBaseUrl("  "))
    }

    @Test fun parsesSetupLinkWithEncodedValues() {
        val link = "aissist://setup?url=https%3A%2F%2Fbox.tail1234.ts.net&token=abc-_DEF123%3D"
        assertEquals(Links.SetupLink("https://box.tail1234.ts.net/", "abc-_DEF123="), Links.parseSetupLink(link))
    }

    @Test fun parsesUnencodedUrlAndIgnoresExtraParams() {
        val link = "aissist://setup?token=t0k&url=http://192.168.1.5:8000&v=1"
        assertEquals(Links.SetupLink("http://192.168.1.5:8000/", "t0k"), Links.parseSetupLink(link))
    }

    @Test fun rejectsOtherLinks() {
        assertNull(Links.parseSetupLink("https://setup?url=x&token=y"))
        assertNull(Links.parseSetupLink("aissist://other?url=x&token=y"))
        assertNull(Links.parseSetupLink("aissist://setup?url=https%3A%2F%2Fx"))
        assertNull(Links.parseSetupLink("aissist://setup?url=&token=y"))
        assertNull(Links.parseSetupLink("aissist://setup"))
        assertNull(Links.parseSetupLink("not a uri at all ::"))
    }
}
