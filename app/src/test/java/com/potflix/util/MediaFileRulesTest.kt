package com.potflix.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaFileRulesTest {
    @Test
    fun onlyPlayableVideoExtensionsAreAccepted() {
        assertTrue(MediaFileRules.isVideoUrl("https://host/movie.mkv"))
        assertTrue(MediaFileRules.isVideoUrl("https://host/movie.mp4?token=abc"))
        assertFalse(MediaFileRules.isVideoUrl("https://host/game.iso"))
        assertFalse(MediaFileRules.isVideoUrl("https://host/app.apk"))
        assertFalse(MediaFileRules.isVideoUrl("https://host/setup.exe"))
        assertFalse(MediaFileRules.isVideoUrl("https://host/archive.zip"))
    }

    @Test
    fun seasonFolderVariantsAreRecognized() {
        assertEquals(1, MediaFileRules.seasonNumber("Season 01"))
        assertEquals(2, MediaFileRules.seasonNumber("Season_02 [1080p]"))
        assertEquals(3, MediaFileRules.seasonNumber("S-03"))
        assertEquals(4, MediaFileRules.seasonNumber("s04 - Complete"))
        assertEquals(1, MediaFileRules.seasonNumber("Series 1"))
        assertEquals(1, MediaFileRules.seasonNumber("1st Season"))
        assertEquals(2, MediaFileRules.seasonNumber("02"))
        assertEquals(0, MediaFileRules.seasonNumber("Specials"))
        assertEquals(0, MediaFileRules.seasonNumber("Extras"))
    }

    @Test
    fun qualityFoldersAreRecognizedAsTvWrappers() {
        assertTrue(MediaFileRules.isQualityFolder("1080p"))
        assertTrue(MediaFileRules.isQualityFolder("WEB-DL"))
        assertTrue(MediaFileRules.isQualityFolder("Blu-Ray"))
        assertTrue(MediaFileRules.isTvWrapperFolder("Season 1"))
        assertTrue(MediaFileRules.isTvWrapperFolder("720p"))
        assertFalse(MediaFileRules.isTvWrapperFolder("Breaking Bad (2008)"))
    }

    @Test
    fun episodeNumberVariantsAreRecognized() {
        assertEquals(2, MediaFileRules.episodeNumber("Show.S01E02.1080p.mkv"))
        assertEquals(7, MediaFileRules.episodeNumber("Show.2x07.mkv"))
        assertEquals(8, MediaFileRules.episodeNumber("Episode 08.mkv"))
        assertEquals(9, MediaFileRules.episodeNumber("EP_09.mkv"))
    }

    @Test
    fun nonMediaDirectoriesAreSkipped() {
        assertTrue(MediaFileRules.isIgnoredDirectory("Games"))
        assertTrue(MediaFileRules.isIgnoredDirectory("Android_Apps"))
        assertTrue(MediaFileRules.isIgnoredDirectory("PC Software"))
        assertFalse(MediaFileRules.isIgnoredDirectory("Season 2"))
        assertFalse(MediaFileRules.isIgnoredDirectory("The Office"))
    }
}
