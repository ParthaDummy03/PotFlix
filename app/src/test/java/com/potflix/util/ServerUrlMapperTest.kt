package com.potflix.util

import com.potflix.data.local.preferences.ServerConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerUrlMapperTest {
    @Test
    fun mapsDhakaflixAnimationYearPathToNagordola() {
        val source = "http://172.16.50.14/DHAKA-FLIX-14/Animation%20Movies/(2024)/10%20Lives%20(2024)/movie.mkv"

        val mapped = ServerUrlMapper.mapUrl(source, ServerConfig.NAGORDOLA)

        assertTrue(mapped.startsWith("https://cdn.nagordola.com.bd/p/movies/animations-english/"))
        assertTrue(mapped.contains("10%20Lives%20(2024)/movie.mkv"))
        assertTrue(mapped != source)
    }

    @Test
    fun leavesFtpSourceUnchangedWhenFtpIsActive() {
        val source = "http://172.16.50.14/DHAKA-FLIX-14/English%20Movies/movie.mkv"

        assertEquals(source, ServerUrlMapper.mapUrl(source, ServerConfig.DHAKAFLIX))
    }

    @Test
    fun leavesNonDhakaflixUrlsUnchanged() {
        val source = "https://ftp.ctgfun.com/English/movie.mkv"

        assertEquals(source, ServerUrlMapper.mapUrl(source, ServerConfig.NAGORDOLA))
    }
}
