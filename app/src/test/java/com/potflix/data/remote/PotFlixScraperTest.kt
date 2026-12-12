package com.potflix.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PotFlixScraperTest {
    @Test
    fun parsesMovieTitleYearQualityAndVideoExtension() {
        val entry = PotFlixScraper.parseMovieName(
            "Dune Part Two (2024) 1080p WEB-DL.mkv",
            "https://example.com/Dune%20Part%20Two%20(2024).mkv?token=1",
            false
        )

        assertEquals("Dune Part Two", entry.title)
        assertEquals(2024, entry.year)
        assertEquals("1080p", entry.quality)
        assertTrue(entry.isVideo)
        assertFalse(entry.isDirectory)
    }

    @Test
    fun parsesDottedMovieNames() {
        val entry = PotFlixScraper.parseMovieName(
            "The.Matrix.2025.720p.WEBRip.mkv",
            "https://example.com/The.Matrix.2025.720p.WEBRip.mkv",
            false
        )

        assertEquals("The Matrix", entry.title)
        assertEquals(2025, entry.year)
        assertEquals("720p", entry.quality)
    }

    @Test
    fun recognizesYearFoldersAsStructureNotMovieTitles() {
        val entry = PotFlixScraper.parseMovieName("(2024)", "https://example.com/2024/", true)

        assertEquals("yearFolder", entry.type)
        assertEquals(2024, entry.year)
        assertTrue(entry.isDirectory)
        assertFalse(entry.isVideo)
    }
}
