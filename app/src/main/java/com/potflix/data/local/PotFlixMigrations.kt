package com.potflix.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Preserves user data and converts the original v5 movie catalogue into the
 * normalized v10+ schema. Versions 10 through 12 have identical Room tables.
 */
object PotFlixMigrations {
    val MIGRATION_5_10 = object : Migration(5, 10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS movies_new (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    title TEXT NOT NULL,
                    year TEXT,
                    poster_url TEXT,
                    category TEXT,
                    region TEXT,
                    is_imdb_top_250 INTEGER NOT NULL DEFAULT 0,
                    tmdb_id INTEGER,
                    overview TEXT,
                    rating REAL
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO movies_new (
                    id, title, year, poster_url, category, region,
                    is_imdb_top_250, tmdb_id, overview, rating
                )
                SELECT
                    rowid, title, CAST(year AS TEXT), poster,
                    COALESCE(categoryName, categoryId), language,
                    0, NULL, overview, rating
                FROM movies
                """.trimIndent()
            )

            db.execSQL("ALTER TABLE movies RENAME TO movies_legacy")
            db.execSQL("ALTER TABLE movies_new RENAME TO movies")

            db.execSQL("CREATE INDEX IF NOT EXISTS idx_movies_title ON movies(title)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_movies_category ON movies(category)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_movies_region ON movies(region)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS genres (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    name TEXT NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_genres_name ON genres(name)")

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS videos (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    movie_id INTEGER NOT NULL,
                    quality TEXT,
                    url TEXT,
                    file_name TEXT,
                    FOREIGN KEY(movie_id) REFERENCES movies(id)
                        ON UPDATE NO ACTION ON DELETE NO ACTION
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS index_videos_movie_id ON videos(movie_id)")
            db.execSQL(
                """
                INSERT INTO videos (movie_id, quality, url, file_name)
                SELECT rowid, quality, url, title
                FROM movies_legacy
                WHERE url IS NOT NULL AND url != ''
                """.trimIndent()
            )

            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS movie_genres (
                    movie_id INTEGER NOT NULL,
                    genre_id INTEGER NOT NULL,
                    PRIMARY KEY(movie_id, genre_id),
                    FOREIGN KEY(movie_id) REFERENCES movies(id)
                        ON UPDATE NO ACTION ON DELETE NO ACTION,
                    FOREIGN KEY(genre_id) REFERENCES genres(id)
                        ON UPDATE NO ACTION ON DELETE NO ACTION
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_movie_genres_movie_id ON movie_genres(movie_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_movie_genres_genre_id ON movie_genres(genre_id)")

            db.execSQL(
                """
                WITH RECURSIVE split(movie_id, rest, genre) AS (
                    SELECT rowid, COALESCE(genres, '') || ',', ''
                    FROM movies_legacy
                    UNION ALL
                    SELECT movie_id,
                           substr(rest, instr(rest, ',') + 1),
                           trim(substr(rest, 1, instr(rest, ',') - 1))
                    FROM split
                    WHERE rest != ''
                )
                INSERT OR IGNORE INTO genres(name)
                SELECT DISTINCT genre FROM split WHERE genre != ''
                """.trimIndent()
            )
            db.execSQL(
                """
                WITH RECURSIVE split(movie_id, rest, genre) AS (
                    SELECT rowid, COALESCE(genres, '') || ',', ''
                    FROM movies_legacy
                    UNION ALL
                    SELECT movie_id,
                           substr(rest, instr(rest, ',') + 1),
                           trim(substr(rest, 1, instr(rest, ',') - 1))
                    FROM split
                    WHERE rest != ''
                )
                INSERT OR IGNORE INTO movie_genres(movie_id, genre_id)
                SELECT split.movie_id, genres.id
                FROM split
                INNER JOIN genres ON genres.name = split.genre
                WHERE split.genre != ''
                """.trimIndent()
            )

            db.execSQL("DROP TABLE movies_legacy")

            db.execSQL(
                """
                CREATE TABLE downloads_new (
                    downloadId INTEGER NOT NULL,
                    title TEXT NOT NULL,
                    streamUrl TEXT NOT NULL,
                    localUri TEXT,
                    poster TEXT,
                    status INTEGER NOT NULL,
                    progress INTEGER NOT NULL,
                    totalBytes INTEGER NOT NULL,
                    bytesDownloaded INTEGER NOT NULL,
                    speedBytesPerSecond INTEGER NOT NULL,
                    etaSeconds INTEGER NOT NULL,
                    timestamp INTEGER NOT NULL,
                    PRIMARY KEY(downloadId)
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO downloads_new (
                    downloadId, title, streamUrl, localUri, poster, status, progress,
                    totalBytes, bytesDownloaded, speedBytesPerSecond, etaSeconds, timestamp
                )
                SELECT
                    downloadId, title, streamUrl, localUri, poster, status, progress,
                    0, 0, 0, 0, timestamp
                FROM downloads
                """.trimIndent()
            )
            db.execSQL("DROP TABLE downloads")
            db.execSQL("ALTER TABLE downloads_new RENAME TO downloads")
        }
    }

    // The v10 and v12 entity definitions are schema-identical.
    val MIGRATION_10_12 = object : Migration(10, 12) {
        override fun migrate(db: SupportSQLiteDatabase) = Unit
    }

    // Version 11 was not part of a published schema change.
    val MIGRATION_11_12 = object : Migration(11, 12) {
        override fun migrate(db: SupportSQLiteDatabase) = Unit
    }
}
