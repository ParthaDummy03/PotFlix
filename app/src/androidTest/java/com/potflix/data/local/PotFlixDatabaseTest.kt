package com.potflix.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.potflix.data.local.entity.MovieEntity
import com.potflix.data.local.entity.VideoEntity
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
        if (::database.isInitialized && database.isOpen) database.close()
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

        val restored = database.movieDao.getMovieById(movieId)
        assertNotNull(restored)
        assertEquals("Regression Test Movie", restored!!.movie.title)
        assertEquals("2024", restored.movie.year)
        assertEquals("English Movies", restored.movie.category)
        assertEquals(1, restored.videos.size)
        assertEquals("https://example.com/regression/movie.mkv", restored.videos.single().url)
    }

    @Test
    fun catalogInsertAndVideoInsertAreIdempotent() = runBlocking {
        val movie = MovieEntity(
            title = "Duplicate Guard Test",
            year = "2023",
            posterUrl = null,
            category = "Hindi Movies",
            region = "Hindi"
        )

        val firstId = database.movieDao.getOrInsertMovie(movie)
        val secondId = database.movieDao.getOrInsertMovie(movie.copy(category = "Movies"))

        assertEquals(firstId, secondId)
        assertEquals(1, database.movieDao.getMovieCount())

        val video = VideoEntity(
            movieId = firstId,
            quality = "720p",
            url = "https://example.com/duplicate/episode.mkv",
            fileName = "episode.mkv"
        )
        assertEquals(1, database.movieDao.insertVideosIfAbsent(firstId, listOf(video, video)))
        assertEquals(1, database.movieDao.getVideoUrlsForMovie(firstId).filterNotNull().distinct().size)
    }

    private fun openDatabase(): PotFlixDatabase =
        Room.databaseBuilder(context, PotFlixDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()
}
