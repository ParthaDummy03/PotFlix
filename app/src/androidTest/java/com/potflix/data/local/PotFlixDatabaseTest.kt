package com.potflix.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.potflix.data.local.entity.MovieEntity
import com.potflix.data.local.entity.VideoEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PotFlixDatabaseTest {
    private lateinit var context: Context
    private lateinit var databaseName: String
    private lateinit var database: PotFlixDatabase

    @Before
    fun createDatabase() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        databaseName = "poushe-regression-${UUID.randomUUID()}.db"
        database = openDatabase()
    }

    @After
    fun closeDatabase() {
        if (::database.isInitialized) database.close()
        if (::context.isInitialized && ::databaseName.isInitialized) {
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun catalogMovieAndVideoSurviveDatabaseReopen() = runBlocking {
        val movieId = database.movieDao.getOrInsertMovie(
            MovieEntity(
                title = "Regression Test Movie",
                year = "2024",
                posterUrl = null,
                category = "English Movies",
                region = "English"
            )
        )
        assertTrue(movieId > 0)

        val insertedVideos = database.movieDao.insertVideosIfAbsent(
            movieId,
            listOf(
                VideoEntity(
                    movieId = movieId,
                    quality = "1080p",
                    url = "https://example.com/regression/movie.mkv",
                    fileName = "movie.mkv"
                )
            )
        )
        assertEquals(1, insertedVideos)

        database.close()
        database = openDatabase()

        val restoredId = database.movieDao.getMovieIdByTitleAndYear("Regression Test Movie", "2024")
        assertNotNull(restoredId)
        assertEquals(movieId, restoredId)
        assertEquals(1, database.movieDao.getCountForCategory("English Movies"))
        val restoredVideoUrls = database.movieDao.getVideoUrlsForMovie(movieId).filterNotNull()
        assertEquals(listOf("https://example.com/regression/movie.mkv"), restoredVideoUrls)
    }

    @Test
    fun catalogInsertAndVideoInsertAreIdempotent() = runBlocking {
        val movie = MovieEntity(
            title = "Duplicate Guard Test",
            year = null,
            posterUrl = null,
            category = "Hindi Movies",
            region = "Hindi"
        )

        val insertedIds = coroutineScope {
            (0 until 8).map { index ->
                async(Dispatchers.IO) {
                    database.movieDao.getOrInsertMovie(
                        movie.copy(title = "Duplicate Guard Test", year = if (index == 0) null else "", category = if (index % 2 == 0) "Hindi Movies" else "Movies")
                    )
                }
            }.awaitAll()
        }
        val firstId = insertedIds.first()

        assertTrue(insertedIds.all { it == firstId })
        assertEquals(1, database.movieDao.getCountForCategory("Hindi Movies") +
            database.movieDao.getCountForCategory("Movies"))

        val video = VideoEntity(
            movieId = firstId,
            quality = "720p",
            url = "https://example.com/duplicate/episode.mkv",
            fileName = "episode.mkv"
        )
        val videoInsertCounts = coroutineScope {
            (0 until 8).map { index ->
                async(Dispatchers.IO) {
                    val variant = if (index % 2 == 0) video
                    else video.copy(url = "https://EXAMPLE.COM:443/duplicate/episode.mkv")
                    database.movieDao.insertVideosIfAbsent(firstId, listOf(variant))
                }
            }.awaitAll()
        }
        assertEquals(1, videoInsertCounts.sum())
        assertEquals(1, database.movieDao.getVideoUrlsForMovie(firstId).filterNotNull().distinct().size)
    }

    private fun openDatabase(): PotFlixDatabase =
        Room.databaseBuilder(context, PotFlixDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()
}
