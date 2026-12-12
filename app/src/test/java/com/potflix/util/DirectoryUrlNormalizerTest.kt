package com.potflix.util

import org.junit.Assert.assertEquals
import org.junit.Test

class DirectoryUrlNormalizerTest {
    @Test
    fun normalizesSchemeHostDefaultPortAndTrailingSlash() {
        assertEquals(
            "http://example.com/Movies/2024",
            DirectoryUrlNormalizer.key("HTTP://WWW.EXAMPLE.COM:80/Movies/2024///")
        )
    }

    @Test
    fun resolvesDotSegmentsWithoutChangingPathCase() {
        assertEquals(
            "https://example.com/Movies/English",
            DirectoryUrlNormalizer.key("https://example.com/Movies/Year/../English/")
        )
    }

    @Test
    fun preservesNonDefaultPortAndQueryParameters() {
        assertEquals(
            "https://example.com:8443/Movies?token=abc",
            DirectoryUrlNormalizer.key("https://EXAMPLE.com:8443/Movies/?token=abc")
        )
    }

    @Test
    fun leavesUnparseableUrlsStable() {
        assertEquals("not a url", DirectoryUrlNormalizer.key("not a url"))
    }
}
