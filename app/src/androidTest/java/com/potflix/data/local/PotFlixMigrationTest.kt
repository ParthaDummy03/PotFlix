package com.potflix.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PotFlixMigrationTest {

    @Test
    fun migrationFromVersion5PreservesWatchlistDownloadsAndMovieSources() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-test-${System.currentTimeMillis()}.db"
        context.deleteDatabase(databaseName)

        val legacy = context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null)
        legacy.execSQL(
            """
            CREATE TABLE movies (
                url TEXT NOT NULL PRIMARY KEY,
                title TEXT NOT NULL,
                year INTEGER,
                quality TEXT,
                type TEXT NOT NULL,
                categoryId TEXT NOT NULL,
                categoryName TEXT,
                poster TEXT,
                backdrop TEXT,
                overview TEXT,
                rating REAL,
                releaseDate TEXT,
                genres TEXT,
                cast TEXT,
                language TEXT,
                runtime INTEGER
            )
            """.trimIndent()
        )
        legacy.execSQL(
            """
            CREATE TABLE categories (
                id TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                url TEXT NOT NULL,
                type TEXT NOT NULL,
                icon TEXT NOT NULL
            )
            """.trimIndent()
        )
        legacy.execSQL(
            """
            CREATE TABLE watchlist (
                url TEXT NOT NULL PRIMARY KEY,
                title TEXT NOT NULL,
                year INTEGER,
                quality TEXT,
                type TEXT NOT NULL,
                poster TEXT,
                backdrop TEXT,
                overview TEXT,
                rating REAL,
                genres TEXT,
                cast TEXT,
                language TEXT,
                runtime INTEGER,
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )
        legacy.execSQL(
            """
            CREATE TABLE downloads (
                downloadId INTEGER NOT NULL PRIMARY KEY,
                title TEXT NOT NULL,
                streamUrl TEXT NOT NULL,
                localUri TEXT,
                poster TEXT,
                status INTEGER NOT NULL,
                progress INTEGER NOT NULL,
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )
        legacy.execSQL(
            """
            INSERT INTO movies (
                url, title, year, quality, type, categoryId, categoryName,
                poster, overview, rating, genres, language
            ) VALUES (
                'https://media.example/movie.mp4', 'Migration Movie', 2024,
                '1080p', 'movie', 'movies-en', 'English Movies',
                'poster-url', 'overview', 8.5, 'Action, Drama', 'English'
            )
            """.trimIndent()
        )
        legacy.execSQL(
            """
            INSERT INTO watchlist (url, title, type, timestamp)
            VALUES ('https://media.example/movie.mp4', 'Migration Movie', 'movie', 123)
            """.trimIndent()
        )
        legacy.execSQL(
            """
            INSERT INTO downloads (downloadId, title, streamUrl, status, progress, timestamp)
            VALUES (7, 'Saved Download', 'https://media.example/download.mp4', 2, 35, 456)
            """.trimIndent()
        )
        legacy.execSQL("PRAGMA user_version = 5")
        legacy.close()

        val database = Room.databaseBuilder(
            context,
            PotFlixDatabase::class.java,
            databaseName
        ).addMigrations(
            PotFlixMigrations.MIGRATION_5_10,
            PotFlixMigrations.MIGRATION_10_12,
            PotFlixMigrations.MIGRATION_11_12
        ).build()

        try {
            val migrated = database.openHelper.writableDatabase
            migrated.query("SELECT COUNT(*) FROM watchlist").use {
                it.moveToFirst()
                assertEquals(1, it.getInt(0))
            }
            migrated.query("SELECT title, poster_url FROM movies").use {
                it.moveToFirst()
                assertEquals("Migration Movie", it.getString(0))
                assertEquals("poster-url", it.getString(1))
            }
            migrated.query("SELECT url, quality FROM videos").use {
                it.moveToFirst()
                assertEquals("https://media.example/movie.mp4", it.getString(0))
                assertEquals("1080p", it.getString(1))
            }
            migrated.query("SELECT COUNT(*) FROM movie_genres").use {
                it.moveToFirst()
                assertEquals(2, it.getInt(0))
            }
            migrated.query("SELECT title, progress, totalBytes FROM downloads WHERE downloadId = 7").use {
                it.moveToFirst()
                assertEquals("Saved Download", it.getString(0))
                assertEquals(35, it.getInt(1))
                assertEquals(0L, it.getLong(2))
            }
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun noOpMigrationsFromVersions10And11ValidateTheCurrentSchema() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        for (fromVersion in listOf(10, 11)) {
            val databaseName = "migration-test-v$fromVersion-${System.currentTimeMillis()}.db"
            context.deleteDatabase(databaseName)

            val current = Room.databaseBuilder(
                context,
                PotFlixDatabase::class.java,
                databaseName
            ).build()
            current.openHelper.writableDatabase
            current.close()

            val file = context.getDatabasePath(databaseName)
            SQLiteDatabase.openDatabase(
                file.path,
                null,
                SQLiteDatabase.OPEN_READWRITE
            ).use { it.version = fromVersion }

            val migrated = Room.databaseBuilder(
                context,
                PotFlixDatabase::class.java,
                databaseName
            ).addMigrations(
                PotFlixMigrations.MIGRATION_10_12,
                PotFlixMigrations.MIGRATION_11_12
            ).build()

            try {
                val db = migrated.openHelper.writableDatabase
                db.query("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table'").use {
                    it.moveToFirst()
                    assertEquals(true, it.getInt(0) > 0)
                }
            } finally {
                migrated.close()
                context.deleteDatabase(databaseName)
            }
        }
    }
}
