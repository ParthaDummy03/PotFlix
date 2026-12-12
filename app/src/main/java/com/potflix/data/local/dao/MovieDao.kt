package com.potflix.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.potflix.data.local.entity.CategoryEntity
import com.potflix.data.local.entity.MovieEntity
import com.potflix.data.local.entity.MovieWithDetails
import com.potflix.data.local.entity.GenreEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface MovieDao {
    
    @Transaction
    @Query("SELECT * FROM movies WHERE category = :category GROUP BY title, year ORDER BY RANDOM() LIMIT :limit")
    suspend fun getRandomMoviesByCategory(category: String, limit: Int): List<MovieWithDetails>

    @Transaction
    @Query("SELECT * FROM movies WHERE is_imdb_top_250 = 1 GROUP BY title, year ORDER BY RANDOM() LIMIT :limit")
    suspend fun getImdbTop250Movies(limit: Int): List<MovieWithDetails>

    @Transaction
    @Query("SELECT * FROM movies GROUP BY title, year ORDER BY RANDOM() LIMIT :limit")
    suspend fun getRandomMoviesAll(limit: Int): List<MovieWithDetails>

    @Transaction
    @Query("SELECT * FROM movies WHERE category NOT LIKE '%Series%' AND category NOT LIKE 'tvshows%' AND CAST(year AS INTEGER) >= :minYear GROUP BY title, year ORDER BY COALESCE(rating, 0.0) DESC, year DESC LIMIT :limit")
    suspend fun getRecentHighRatedMovies(minYear: Int, limit: Int): List<MovieWithDetails>
    
    @Transaction
    @Query("SELECT * FROM movies WHERE (category LIKE '%Series%' OR category LIKE 'tvshows%') AND CAST(year AS INTEGER) >= :minYear GROUP BY title, year ORDER BY COALESCE(rating, 0.0) DESC, year DESC LIMIT :limit")
    suspend fun getRecentHighRatedTv(minYear: Int, limit: Int): List<MovieWithDetails>

    @Transaction
    @Query("SELECT * FROM movies WHERE CAST(year AS INTEGER) >= :minYear GROUP BY title, year ORDER BY COALESCE(rating, 0.0) DESC, year DESC LIMIT :limit")
    suspend fun getRecentHighRatedAll(minYear: Int, limit: Int): List<MovieWithDetails>

    @Transaction
    @Query("SELECT * FROM movies WHERE tmdb_id IN (:tmdbIds) AND (category LIKE '%Series%' OR category LIKE 'tvshows%')")
    suspend fun getTvSeriesByTmdbIds(tmdbIds: List<Long>): List<MovieWithDetails>

    @Transaction
    @Query("SELECT * FROM movies WHERE tmdb_id IN (:tmdbIds) AND category NOT LIKE '%Series%' AND category NOT LIKE 'tvshows%'")
    suspend fun getMoviesByTmdbIds(tmdbIds: List<Long>): List<MovieWithDetails>

    @Transaction
    @Query("SELECT * FROM movies WHERE tmdb_id IN (:tmdbIds)")
    suspend fun getAllByTmdbIds(tmdbIds: List<Long>): List<MovieWithDetails>

    @Transaction
    @Query("""
        SELECT * FROM movies 
        WHERE title LIKE '%' || :query || '%' COLLATE NOCASE 
        GROUP BY title, year
        ORDER BY 
            CASE WHEN title LIKE :query COLLATE NOCASE THEN 0 
                 WHEN title LIKE :query || '%' COLLATE NOCASE THEN 1 
                 ELSE 2 END,
            year DESC 
        LIMIT 100
    """)
    suspend fun searchMovies(query: String): List<MovieWithDetails>

    @Transaction
    @Query("""
        SELECT m.* FROM movies m
        WHERE (:query = '' OR m.title LIKE '%' || :query || '%' COLLATE NOCASE)
          AND (:year IS NULL OR m.year = :year)
          AND (:category IS NULL OR m.category = :category)
          AND (:genre IS NULL OR EXISTS (
              SELECT 1 FROM movie_genres mg
              INNER JOIN genres g ON g.id = mg.genre_id
              WHERE mg.movie_id = m.id AND g.name = :genre COLLATE NOCASE
          ))
        GROUP BY m.title, m.year
        ORDER BY
            CASE WHEN m.title LIKE :query COLLATE NOCASE THEN 0
                 WHEN m.title LIKE :query || '%' COLLATE NOCASE THEN 1
                 ELSE 2 END,
            m.year DESC
        LIMIT :limit
    """)
    suspend fun searchMoviesFiltered(
        query: String,
        year: String?,
        category: String?,
        genre: String?,
        limit: Int
    ): List<MovieWithDetails>

    @Transaction
    @Query("SELECT * FROM movies WHERE title COLLATE NOCASE IN (:titles) GROUP BY title, year")
    suspend fun searchMoviesByTitles(titles: List<String>): List<MovieWithDetails>

    @Transaction
    @Query("SELECT * FROM movies WHERE id = :movieId LIMIT 1")
    suspend fun getMovieById(movieId: Long): MovieWithDetails?

    @Query("SELECT COUNT(*) FROM movies")
    suspend fun getMovieCount(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMovie(movie: MovieEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGenres(genres: List<com.potflix.data.local.entity.GenreEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGenre(genre: com.potflix.data.local.entity.GenreEntity): Long

    @Query("SELECT * FROM genres WHERE name = :name LIMIT 1")
    suspend fun getGenreByName(name: String): com.potflix.data.local.entity.GenreEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMovieGenreCrossRef(crossRef: com.potflix.data.local.entity.MovieGenreCrossRef)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertVideo(video: com.potflix.data.local.entity.VideoEntity)

    @Query("SELECT url FROM videos WHERE movie_id = :movieId")
    suspend fun getVideoUrlsForMovie(movieId: Long): List<String?>

    @Query("SELECT id FROM movies WHERE title = :title AND year = :year LIMIT 1")
    suspend fun getMovieIdByTitleAndYear(title: String, year: String?): Long?

    /**
     * Atomically returns the existing catalog row or inserts it.
     * This keeps concurrent sync workers from creating duplicate title/year rows
     * without changing the existing database schema.
     */
    @Transaction
    suspend fun getOrInsertMovie(movie: MovieEntity): Long {
        val existingId = getMovieIdByTitleAndYear(movie.title, movie.year)
        if (existingId != null) return existingId
        val insertedId = insertMovie(movie)
        return if (insertedId > 0L) insertedId
        else getMovieIdByTitleAndYear(movie.title, movie.year) ?: -1L
    }

    /**
     * Inserts only video URLs not already attached to this movie.
     * The read-and-insert sequence runs in one Room transaction.
     */
    @Transaction
    suspend fun insertVideosIfAbsent(movieId: Long, videos: List<com.potflix.data.local.entity.VideoEntity>): Int {
        if (videos.isEmpty()) return 0
        val knownUrls = getVideoUrlsForMovie(movieId).filterNotNull().toMutableSet()
        var insertedCount = 0
        for (video in videos) {
            val url = video.url
            if (!url.isNullOrBlank() && knownUrls.add(url)) {
                insertVideo(video)
                insertedCount++
            }
        }
        return insertedCount
    }

    // Categories (Legacy - we can keep this for any dynamic categories they had)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCategories(categories: List<CategoryEntity>)
    
    @Query("SELECT * FROM categories")
    suspend fun getCategories(): List<CategoryEntity>
    
    @Query("""
        UPDATE movies
        SET category = CASE
            WHEN lower(category) LIKE '%hindi%' THEN 'Hindi Movies'
            WHEN lower(category) LIKE '%bangla%' OR lower(category) LIKE '%bengali%' OR lower(category) = 'bangla' THEN 'Bangla Movies'
            WHEN lower(category) LIKE '%south indian%' OR lower(category) LIKE '%tamil%' OR lower(category) LIKE '%telugu%' OR lower(category) LIKE '%malayalam%' OR lower(category) LIKE '%kannada%' THEN 'South Indian Movies'
            WHEN lower(category) LIKE '%english%' THEN 'English Movies'
            WHEN lower(category) LIKE '%foreign%' OR lower(category) LIKE '%international%' OR lower(category) LIKE '%other%' THEN 'Foreign Language Movies'
            WHEN lower(category) LIKE '%anime%' THEN 'Anime Movies'
            WHEN lower(category) LIKE '%ctg movie disk%' OR lower(category) LIKE '%ctg media disk%' OR lower(category) LIKE '%ctg download%' OR lower(category) LIKE '%ctg data%' THEN 'Movies'
            ELSE category
        END
        WHERE category LIKE 'CTG %' OR category LIKE 'Plus %' OR category IN ('Bangla', 'Anime')
    """)
    suspend fun normalizeLegacySourceCategories(): Int

    @Query("SELECT DISTINCT category FROM movies WHERE category IS NOT NULL AND category != ''")
    suspend fun getDistinctCategories(): List<String>

    @Query("SELECT DISTINCT year FROM movies WHERE year IS NOT NULL AND year != '' ORDER BY year DESC")
    suspend fun getDistinctYears(): List<String>
    
    @Query("SELECT COUNT(*) FROM movies WHERE category = :category")
    suspend fun getCountForCategory(category: String): Int

    @Query("SELECT COUNT(*) FROM movies WHERE category = :category AND year = :year")
    suspend fun getCountForCategoryAndYear(category: String, year: String): Int
    
    @Query("SELECT * FROM categories")
    fun getCategoriesFlow(): Flow<List<CategoryEntity>>

    // New Genre Queries
    @Query("SELECT * FROM genres ORDER BY name ASC")
    suspend fun getAllGenres(): List<GenreEntity>

    @Transaction
    @Query("""
        SELECT m.* FROM movies m
        INNER JOIN movie_genres mg ON m.id = mg.movie_id
        INNER JOIN genres g ON mg.genre_id = g.id
        WHERE g.id = :genreId AND m.category NOT LIKE '%Series%' AND m.category NOT LIKE 'tvshows%'
        GROUP BY m.title, m.year
        ORDER BY RANDOM()
        LIMIT :limit
    """)
    suspend fun getMoviesByGenreId(genreId: Long, limit: Int): List<MovieWithDetails>

    @Transaction
    @Query("""
        SELECT m.* FROM movies m
        INNER JOIN movie_genres mg ON m.id = mg.movie_id
        INNER JOIN genres g ON mg.genre_id = g.id
        WHERE g.id = :genreId AND (m.category LIKE '%Series%' OR m.category LIKE 'tvshows%')
        GROUP BY m.title, m.year
        ORDER BY RANDOM()
        LIMIT :limit
    """)
    suspend fun getTvSeriesByGenreId(genreId: Long, limit: Int): List<MovieWithDetails>
}
