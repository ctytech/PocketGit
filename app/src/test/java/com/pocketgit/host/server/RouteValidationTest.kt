package com.pocketgit.host.server

import com.pocketgit.host.data.Visibility
import org.junit.Assert.*
import org.junit.Test

class RouteValidationTest {
    @Test fun `an unknown visibility is rejected rather than made public`() {
        assertEquals(Visibility.PUBLIC, parseVisibility("public"))
        assertEquals(Visibility.PRIVATE, parseVisibility(" Private "))
        assertEquals(Visibility.PUBLIC, parseVisibility("PUBLIC"))
        assertNull(parseVisibility("privat"))
        assertNull(parseVisibility(""))
        assertNull(parseVisibility(null))
    }

    @Test fun `release tags must be real git tags addressable in a path`() {
        assertTrue(isValidReleaseTag("v1.0.0"))
        assertTrue(isValidReleaseTag("release-1"))
        // The routes address a tag as one path segment.
        assertFalse(isValidReleaseTag("release/1.0"))
        assertFalse(isValidReleaseTag(""))
        assertFalse(isValidReleaseTag(" "))
        assertFalse(isValidReleaseTag("v1..0"))
        assertFalse(isValidReleaseTag("a b"))
        assertFalse(isValidReleaseTag("-v1"))
    }

    @Test fun `webhook targets must be http urls with a host`() {
        assertTrue(isHttpUrl("http://192.168.1.20:9000/hook"))
        assertTrue(isHttpUrl("https://ci.example.com/hook"))
        assertFalse(isHttpUrl("file:///etc/passwd"))
        assertFalse(isHttpUrl("ftp://host/x"))
        assertFalse(isHttpUrl("not a url"))
        assertFalse(isHttpUrl("http://"))
        assertFalse(isHttpUrl("gopher://host"))
    }
}
