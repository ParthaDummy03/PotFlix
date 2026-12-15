package com.potflix.data.repository

import com.potflix.data.local.dao.MovieDao
import com.potflix.data.remote.PotFlixApi
import com.potflix.data.remote.PotFlixScraper

import com.potflix.domain.model.Category
import com.potflix.domain.model.Movie
import com.potflix.domain.model.Genre
import com.potflix.domain.model.Season
import com.potflix.domain.model.Episode
import com.potflix.domain.repository.MovieRepository
import javax.inject.Inject
import javax.inject.Singleton

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.potflix.data.remote.TmdbApi
import kotlinx.coroutines.delay
import java.io.IOException
import retrofit2.HttpException

@Singleton
class MovieRepositoryImpl @Inject constructor(
    private val movieDao: MovieDao,
    private val api: PotFlixApi,
    private val tmdbApi: TmdbApi,
    private val serverPreferences: com.potflix.data.local.preferences.ServerPreferences,
    private val aListScraper: com.potflix.data.remote.AListScraper,
    private val firebaseSyncManager: com.potflix.data.remote.FirebaseSyncManager,
    @ApplicationContext private val context: Context
) : MovieRepository {

    private val prefs = context.getSharedPreferences("continue_watching_prefs", Context.MODE_PRIVATE)
    private val catalogPrefs = context.getSharedPreferences("catalog_migration_prefs", Context.MODE_PRIVATE)
    private suspend fun <T> tmdbRequest(block: suspend () -> T): T {
        var retry = 0
        while (true) {
            try {
                return block()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: HttpException) {
                if ((e.code() != 429 && e.code() !in 500..599) || retry >= 2) throw e
                delay(500L * (1 shl retry))
                retry++
            } catch (e: IOException) {
                if (retry >= 2) throw e
                delay(500L * (1 shl retry))
                retry++
            }
        }
    }

    private val categoryNormalizationMutex = Mutex()
    private var categoryNormalizationChecked = false

    private suspend fun ensureLegacyCategoriesNormalized() {
        categoryNormalizationMutex.withLock {
            if (!categoryNormalizationChecked) {
                if (!catalogPrefs.getBoolean("legacy_source_categories_v1", false)) {
                    movieDao.normalizeLegacySourceCategories()
                    catalogPrefs.edit().putBoolean("legacy_source_categories_v1", true).apply()
                }
                categoryNormalizationChecked = true
            }
        }
    }
    private val gson = Gson()
    private val _watchHistory = MutableStateFlow<List<Movie>>(loadWatchHistory())

    private fun loadWatchHistory(): List<Movie> {
        val json = prefs.getString("history", null) ?: return emptyList()
        val type = object : TypeToken<List<Movie>>() {}.type
        return try {
            gson.fromJson(json, type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    override suspend fun getSearchYears(): Result<List<String>> {
        return try {
            Result.success(movieDao.getDistinctYears())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getCategories(): Result<List<Category>> {
        return try {
            ensureLegacyCategoriesNormalized()
            val distinctNames = movieDao.getDistinctCategories()
            
            // Format "movies-english" into "Movies English"
            val dynamicCategories = distinctNames.map { rawName ->
                val formattedTitle = rawName.split("-").joinToString(" ") { word -> 
                    word.replaceFirstChar { if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString() }
                }
                
                // Try to assign a relevant emoji
                val emoji = when {
                    rawName.contains("animation", ignoreCase = true) -> "🧸"
                    rawName.contains("hindi", ignoreCase = true) -> "🎭"
                    rawName.contains("korean", ignoreCase = true) -> "🇰🇷"
                    rawName.contains("bangla", ignoreCase = true) -> "🐯"
                    rawName.contains("foreign", ignoreCase = true) -> "🌍"
                    rawName.contains("tv", ignoreCase = true) -> "📺"
                    else -> "🎬"
                }

                Category(
                    id = rawName,
                    name = formattedTitle,
                    type = "movies", // Default, not heavily used for filtering right now
                    url = "", 
                    icon = emoji
                )
            }
            
            Result.success(dynamicCategories)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getLatestMovies(categoryId: String, limit: Int): Result<List<Movie>> {
        return try {
            val moviesWithDetails = if (categoryId == "IMDB Top 250") {
                movieDao.getImdbTop250Movies(limit)
            } else {
                movieDao.getRandomMoviesByCategory(categoryId, limit)
            }
            val activeServer = serverPreferences.activeServer.value
            Result.success(moviesWithDetails.map { it.toDomainModel(activeServer) })
        } catch (e: Exception) {
            android.util.Log.e("MovieRepositoryImpl", "Error getting latest movies", e)
            Result.failure(e)
        }
    }

    override suspend fun searchMoviesFiltered(
        query: String,
        year: String?,
        category: String?,
        genre: String?
    ): Result<List<Movie>> {
        return try {
            val limit = if (query.isBlank()) 500 else 100
            val results = movieDao.searchMoviesFiltered(query, year, category, genre, limit)
            val activeServer = serverPreferences.activeServer.value
            Result.success(results.map { it.toDomainModel(activeServer) })
        } catch (e: Exception) {
            android.util.Log.e("MovieRepositoryImpl", "Error applying search filters", e)
            Result.failure(e)
        }
    }

    override suspend fun searchMoviesByDirector(query: String): Result<List<Movie>> {
        if (query.isBlank()) return Result.success(emptyList())
        return try {
            val person = tmdbApi.searchPerson(query).results
                .filter { it.known_for_department.equals("Directing", true) || it.known_for_department.equals("Director", true) }
                .maxByOrNull { it.popularity ?: 0.0 }
                ?: return Result.success(emptyList())

            val credits = tmdbApi.getPersonCombinedCredits(person.id).crew.orEmpty()
                .filter { it.job.equals("Director", ignoreCase = true) }
                .distinctBy { it.id }
                .sortedByDescending { it.release_date ?: it.first_air_date ?: "" }

            if (credits.isEmpty()) return Result.success(emptyList())

            val ids = credits.map { it.id.toLong() }.distinct()
            val localById = movieDao.getAllByTmdbIds(ids)
            val activeServer = serverPreferences.activeServer.value
            val matched = localById.map { it.toDomainModel(activeServer) }.toMutableList()
            val matchedIds = localById.mapNotNull { it.movie.tmdbId }.toSet()

            // Older catalog rows may not have a TMDB ID yet; resolve the credited titles
            // with one bounded Room query instead of issuing one query per credit.
            val fallbackCredits = credits.filter { it.id.toLong() !in matchedIds }.take(40)
            val fallbackTitles = fallbackCredits.mapNotNull { (it.title ?: it.name)?.takeIf(String::isNotBlank) }.distinct()
            if (fallbackTitles.isNotEmpty()) {
                val localTitles = movieDao.searchMoviesByTitles(fallbackTitles)
                fallbackCredits.forEach { credit ->
                    val title = (credit.title ?: credit.name).orEmpty()
                    val normalized = title.lowercase().replace(Regex("[^a-z0-9]"), "")
                    val year = (credit.release_date ?: credit.first_air_date)?.take(4)
                    val local = localTitles.firstOrNull { item ->
                        item.movie.title.lowercase().replace(Regex("[^a-z0-9]"), "") == normalized &&
                            (year == null || item.movie.year.isNullOrBlank() || item.movie.year == year)
                    }
                    if (local != null) matched.add(local.toDomainModel(activeServer))
                }
            }

            Result.success(matched.distinctBy { it.url })
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            android.util.Log.e("MovieRepositoryImpl", "Director search failed for $query", e)
            Result.failure(e)
        }
    }

    override suspend fun getMovieDetails(movie: Movie): Result<Movie> {
        return try {
            val isTv = movie.type == "tv"
            val resolvedTmdbId = movie.tmdbId ?: run {
                val search = if (isTv) {
                    tmdbRequest { api.searchTv(movie.title, movie.year?.toString()) }
                } else {
                    tmdbRequest { api.searchMovie(movie.title, movie.year?.toString()) }
                }
                val normalizedTitle = movie.title.lowercase().replace(Regex("[^a-z0-9]"), "")
                search.results.firstOrNull { result ->
                    val candidateTitle = (result.title ?: result.name).orEmpty()
                        .lowercase().replace(Regex("[^a-z0-9]"), "")
                    val candidateDate = result.releaseDate ?: result.firstAirDate
                    candidateTitle == normalizedTitle &&
                        (movie.year == null || candidateDate.isNullOrBlank() ||
                            candidateDate.take(4) == movie.year.toString())
                }?.id
            } ?: return Result.success(movie)

            val details = if (isTv) {
                tmdbRequest { api.getTvDetail(resolvedTmdbId) }
            } else {
                tmdbRequest { api.getMovieDetail(resolvedTmdbId) }
            }
            val certification = if (isTv) {
                details.content_ratings?.results
                    ?.sortedBy { if (it.iso_3166_1 == "BD") 0 else if (it.iso_3166_1 == "US") 1 else 2 }
                    ?.firstOrNull { !it.rating.isNullOrBlank() }?.rating
            } else {
                details.release_dates?.results
                    ?.sortedBy { if (it.iso_3166_1 == "BD") 0 else if (it.iso_3166_1 == "US") 1 else 2 }
                    ?.flatMap { it.release_dates.orEmpty() }
                    ?.firstOrNull { !it.certification.isNullOrBlank() }?.certification
            }
            val releaseDate = (details.release_date ?: details.first_air_date)
                ?.takeIf { it.isNotBlank() } ?: movie.releaseDate
            val director = details.credits?.crew?.firstOrNull {
                it.job.equals("Director", ignoreCase = true)
            }?.name ?: details.created_by?.firstOrNull()?.name

            val trailerKey = details.videos?.results?.firstOrNull {
                it.site.equals("YouTube", ignoreCase = true) &&
                    it.type.equals("Trailer", ignoreCase = true)
            }?.key

            Result.success(movie.copy(
                tmdbId = resolvedTmdbId,
                poster = details.poster_path?.let { "https://image.tmdb.org/t/p/w500$it" } ?: movie.poster,
                backdrop = details.backdrop_path?.let { "https://image.tmdb.org/t/p/w1280$it" } ?: movie.backdrop,
                titleLogo = details.images?.logos?.firstOrNull { it.iso_639_1 == "en" }?.file_path
                    ?.let { "https://image.tmdb.org/t/p/w500$it" }
                    ?: details.images?.logos?.firstOrNull()?.file_path
                        ?.let { "https://image.tmdb.org/t/p/w500$it" }
                    ?: movie.titleLogo,
                trailerKey = trailerKey ?: movie.trailerKey,
                overview = details.overview?.takeIf { it.isNotBlank() } ?: movie.overview,
                year = releaseDate?.take(4)?.toIntOrNull() ?: movie.year,
                releaseDate = releaseDate,
                runtime = details.runtime ?: details.episode_run_time?.firstOrNull() ?: movie.runtime,
                language = details.original_language ?: movie.language,
                genres = details.genres?.map { it.name }?.takeIf { it.isNotEmpty() } ?: movie.genres,
                cast = details.credits?.cast?.sortedBy { it.order }?.map { it.name }?.distinct()?.take(12)
                    ?: movie.cast,
                director = director ?: movie.director,
                certification = certification ?: movie.certification,
                rating = details.vote_average?.takeIf { it > 0.0 } ?: movie.rating
            ))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            android.util.Log.e("MovieRepositoryImpl", "Failed to fetch TMDB details for ${movie.title}", e)
            Result.success(movie)
        }
    }

    override suspend fun getSeriesEpisodes(url: String): Result<List<Season>> {
        return try {
            val activeServer = serverPreferences.activeServer.value
            val isActiveAlistUrl = activeServer.type == com.potflix.data.local.preferences.ServerType.ALIST &&
                url.startsWith(activeServer.baseUrl, ignoreCase = true)
            val scraper = if (isActiveAlistUrl) aListScraper else PotFlixScraper
            val visited = HashSet<String>()
            val directoryCache = HashMap<String, List<com.potflix.data.remote.ScrapedEntry>>()
            var scannedDirectories = 0
            val maxDirectories = 300
            val maxDepth = 5

            suspend fun readDirectory(directoryUrl: String): List<com.potflix.data.remote.ScrapedEntry> {
                val key = com.potflix.util.DirectoryUrlNormalizer.key(directoryUrl)
                directoryCache[key]?.let { return it }
                if (key in visited || scannedDirectories >= maxDirectories) return emptyList()
                visited.add(key)
                scannedDirectories++
                val mappedUrl = if (
                    activeServer.type == com.potflix.data.local.preferences.ServerType.ALIST &&
                    directoryUrl.startsWith(activeServer.baseUrl, ignoreCase = true)
                ) {
                    com.potflix.util.ServerUrlMapper.mapUrl(directoryUrl, activeServer)
                } else directoryUrl
                return scraper.scrapeDirectory(mappedUrl).also { directoryCache[key] = it }
            }

            suspend fun findSeasonFolders(
                directoryUrl: String,
                depth: Int
            ): List<Pair<com.potflix.data.remote.ScrapedEntry, Int>> {
                if (depth > maxDepth || scannedDirectories >= maxDirectories) return emptyList()
                val entries = readDirectory(directoryUrl)
                val directories = entries.filter {
                    it.isDirectory && !com.potflix.util.MediaFileRules.isIgnoredDirectory(it.name)
                }
                val discovered = mutableListOf<Pair<com.potflix.data.remote.ScrapedEntry, Int>>()
                for (folder in directories) {
                    val number = com.potflix.util.MediaFileRules.seasonNumber(folder.name)
                    if (number != null) {
                        discovered.add(folder to number)
                    } else if (depth < maxDepth && scannedDirectories < maxDirectories) {
                        // Continue through sibling/wrapper folders even when this directory
                        // also contains a season folder; otherwise nested seasons are missed.
                        discovered.addAll(findSeasonFolders(folder.url, depth + 1))
                    }
                }
                return discovered
            }

            suspend fun collectVideos(
                directoryUrl: String,
                depth: Int
            ): List<com.potflix.data.remote.ScrapedEntry> {
                if (depth > maxDepth || scannedDirectories >= maxDirectories) return emptyList()
                val entries = readDirectory(directoryUrl)
                val videos = entries.filter { it.isVideo }
                if (depth == maxDepth) return videos

                val nestedVideos = mutableListOf<com.potflix.data.remote.ScrapedEntry>()
                for (folder in entries.filter {
                    it.isDirectory &&
                        !com.potflix.util.MediaFileRules.isIgnoredDirectory(it.name) &&
                        com.potflix.util.MediaFileRules.seasonNumber(it.name) == null
                }) {
                    if (scannedDirectories >= maxDirectories) break
                    nestedVideos.addAll(collectVideos(folder.url, depth + 1))
                }
                return (videos + nestedVideos).distinctBy {
                    com.potflix.util.DirectoryUrlNormalizer.key(it.url)
                }
            }

            val seasonFolders = findSeasonFolders(url, 0)
                .distinctBy { com.potflix.util.DirectoryUrlNormalizer.key(it.first.url) }
                .sortedWith(compareBy<Pair<com.potflix.data.remote.ScrapedEntry, Int>> { it.second }.thenBy { it.first.name })

            suspend fun toEpisodes(
                videos: List<com.potflix.data.remote.ScrapedEntry>,
                seasonNumber: Int
            ): List<Episode> = videos
                .distinctBy { com.potflix.util.DirectoryUrlNormalizer.key(it.url) }
                .map { entry ->
                    val resolvedUrl = if (
                        activeServer.type == com.potflix.data.local.preferences.ServerType.ALIST &&
                        entry.url.startsWith(activeServer.baseUrl, ignoreCase = true)
                    ) {
                        entry.url.replace(
                            activeServer.baseUrl,
                            activeServer.baseUrl.trimEnd('/') + "/d/",
                            ignoreCase = true
                        )
                    } else entry.url
                    val episodeNumber = com.potflix.util.MediaFileRules.episodeNumber(entry.name)
                    Episode(
                        title = if (episodeNumber != null) "Episode $episodeNumber" else entry.name,
                        url = resolvedUrl,
                        season = seasonNumber,
                        number = episodeNumber
                    )
                }.sortedWith(compareBy<Episode> { it.number ?: Int.MAX_VALUE }.thenBy { it.title })

            val seasonsByNumber = linkedMapOf<Int, Season>()
            for ((seasonFolder, number) in seasonFolders) {
                if (scannedDirectories >= maxDirectories) break
                val episodes = toEpisodes(collectVideos(seasonFolder.url, 0), number)
                if (episodes.isNotEmpty()) {
                    val existing = seasonsByNumber[number]
                    seasonsByNumber[number] = Season(
                        name = existing?.name ?: seasonFolder.name,
                        number = number,
                        episodes = (existing?.episodes.orEmpty() + episodes)
                            .distinctBy { com.potflix.util.DirectoryUrlNormalizer.key(it.url) }
                            .sortedWith(compareBy<Episode> { it.number ?: Int.MAX_VALUE }.thenBy { it.title })
                    )
                }
                android.util.Log.d(
                    "MovieRepositoryImpl",
                    "TV_SEASON_SCAN name=${seasonFolder.name} number=$number episodes=${episodes.size}"
                )
            }

            // Some hosts place episode files beside the season folders or inside
            // non-season wrapper folders. Preserve those files as Season 1.
            val rootVideos = toEpisodes(collectVideos(url, 0), 1)
            if (rootVideos.isNotEmpty()) {
                val existing = seasonsByNumber[1]
                seasonsByNumber[1] = Season(
                    name = existing?.name ?: "Season 1",
                    number = 1,
                    episodes = (existing?.episodes.orEmpty() + rootVideos)
                        .distinctBy { com.potflix.util.DirectoryUrlNormalizer.key(it.url) }
                        .sortedWith(compareBy<Episode> { it.number ?: Int.MAX_VALUE }.thenBy { it.title })
                )
            }

            val seasons = seasonsByNumber.values.sortedBy { it.number }
            android.util.Log.i(
                "MovieRepositoryImpl",
                "TV_SERIES_SCAN url=$url seasons=${seasons.size} episodes=${seasons.sumOf { it.episodes.size }} directories=$scannedDirectories seasonFolders=${seasonFolders.size}"
            )
            Result.success(seasons)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("MovieRepositoryImpl", "Failed to scan TV series: $url", e)
            Result.failure(e)
        }
    }

    private suspend fun getFallbackTrending(type: String): Result<List<Movie>> {
        return try {
            val calendar = java.util.Calendar.getInstance()
            val minYear = calendar.get(java.util.Calendar.YEAR) - 2
            
            val highRated = when (type) {
                "tv" -> movieDao.getRecentHighRatedTv(minYear, 10)
                "movie" -> movieDao.getRecentHighRatedMovies(minYear, 10)
                else -> movieDao.getRecentHighRatedAll(minYear, 10)
            }
            val activeServer = serverPreferences.activeServer.value
            Result.success(highRated.map { it.toDomainModel(activeServer) })
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getTrendingSuggestions(type: String): Result<List<Movie>> {
        return try {
            // Ask TMDB for actual world-wide popular content
            val tmdbResponse = when(type) {
                "tv" -> tmdbApi.getPopularTv()
                "movie" -> tmdbApi.getPopularMovies()
                else -> tmdbApi.getTrending() 
            }
            val tmdbIds = tmdbResponse.results.map { it.id.toLong() }
            
            if (tmdbIds.isEmpty()) {
                return getFallbackTrending(type)
            }
            
            // Check which popular items exist on our FTP server
            val localMatches = when(type) {
                "tv" -> movieDao.getTvSeriesByTmdbIds(tmdbIds)
                "movie" -> movieDao.getMoviesByTmdbIds(tmdbIds)
                else -> movieDao.getAllByTmdbIds(tmdbIds)
            }
            
            // Re-sort local matches to strictly preserve TMDB's official global ranking order
            val sortedMatches = localMatches.sortedBy { match -> tmdbIds.indexOf(match.movie.tmdbId) }
            
            if (sortedMatches.isNotEmpty()) {
                val activeServer = serverPreferences.activeServer.value
                Result.success(sortedMatches.map { it.toDomainModel(activeServer) })
            } else {
                getFallbackTrending(type)
            }
        } catch (e: Exception) {
            android.util.Log.e("MovieRepositoryImpl", "Error getting TMDB trending, falling back", e)
            getFallbackTrending(type)
        }
    }

    override fun getTrendingSuggestionsFlow(type: String): kotlinx.coroutines.flow.Flow<List<Movie>> = kotlinx.coroutines.flow.flow {
        val result = getTrendingSuggestions(type)
        if (result.isSuccess) {
            emit(result.getOrNull() ?: emptyList())
        }
    }

    override suspend fun getMovieStreamUrl(folderUrl: String): Result<String> {
        fun isVideoFile(url: String): Boolean {
            val path = runCatching { java.net.URI(url).path }.getOrNull()
                ?: url.substringBefore('?').substringBefore('#')
            return path.substringAfterLast('.', "").lowercase() in
                setOf("mkv", "mp4", "avi", "wmv", "mov", "flv", "webm", "ts", "m2ts", "vob", "m4v")
        }

        if (isVideoFile(folderUrl)) return Result.success(folderUrl)

        return try {
            val activeServer = serverPreferences.activeServer.value
            val isActiveAlistUrl = activeServer.type == com.potflix.data.local.preferences.ServerType.ALIST &&
                folderUrl.startsWith(activeServer.baseUrl, ignoreCase = true)
            val scraper = if (isActiveAlistUrl) aListScraper else PotFlixScraper

            suspend fun findVideos(url: String, depth: Int): List<com.potflix.data.remote.ScrapedEntry> {
                val entries = scraper.scrapeDirectory(url)
                val directVideos = entries.filter { it.isVideo || isVideoFile(it.url) }
                if (directVideos.isNotEmpty() || depth >= 2) return directVideos

                return entries.filter { it.isDirectory }.take(20).flatMap { folder ->
                    findVideos(folder.url, depth + 1)
                }
            }

            val videos = findVideos(folderUrl, 0)
            val bestVideo = videos.maxByOrNull { entry ->
                val quality = entry.quality ?: entry.name
                when {
                    Regex("2160p|4k", RegexOption.IGNORE_CASE).containsMatchIn(quality) -> 4
                    Regex("1080p", RegexOption.IGNORE_CASE).containsMatchIn(quality) -> 3
                    Regex("720p", RegexOption.IGNORE_CASE).containsMatchIn(quality) -> 2
                    Regex("480p", RegexOption.IGNORE_CASE).containsMatchIn(quality) -> 1
                    else -> 0
                }
            } ?: return Result.failure(IllegalStateException("No playable video file found in this folder."))

            Result.success(bestVideo.url)
        } catch (e: Exception) {
            android.util.Log.e("MovieRepositoryImpl", "Failed to resolve movie folder: $folderUrl", e)
            Result.failure(e)
        }
    }

    override suspend fun getTmdbSeasonDetails(tvId: Int, seasonNumber: Int): Result<com.potflix.data.remote.TmdbSeasonResponse> {
        return try {
            val response = api.getTvSeason(tvId, seasonNumber)
            Result.success(response)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getGenres(): Result<List<Genre>> {
        return try {
            val entities = movieDao.getAllGenres()
            Result.success(entities.map { Genre(id = it.id, name = it.name) })
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getMoviesByGenre(genreId: Long, type: String, limit: Int): Result<List<Movie>> {
        return try {
            val movies = if (type == "tv") {
                movieDao.getTvSeriesByGenreId(genreId, limit)
            } else {
                movieDao.getMoviesByGenreId(genreId, limit)
            }
            val activeServer = serverPreferences.activeServer.value
            Result.success(movies.map { it.toDomainModel(activeServer) })
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun addToWatchHistory(movie: Movie) {
        val currentHistory = _watchHistory.value.toMutableList()
        // Remove if already exists to move it to the front
        val existingIndex = currentHistory.indexOfFirst { it.url == movie.url }
        val existingMovie = if (existingIndex != -1) currentHistory.removeAt(existingIndex) else null
        
        // Preserve existing playback data when re-inserting
        val movieToInsert = if (existingMovie != null) {
            movie.copy(
                playbackPosition = existingMovie.playbackPosition ?: movie.playbackPosition,
                duration = existingMovie.duration ?: movie.duration,
                lastPlayedStreamUrl = existingMovie.lastPlayedStreamUrl ?: movie.lastPlayedStreamUrl,
                isWatched = existingMovie.isWatched
            )
        } else {
            movie
        }
        
        currentHistory.add(0, movieToInsert)
        
        // Keep only top 15
        if (currentHistory.size > 15) {
            currentHistory.removeLast()
        }
        
        _watchHistory.value = currentHistory
        
        // Save to SharedPreferences asynchronously so it doesn't block
        prefs.edit().putString("history", gson.toJson(currentHistory)).apply()
        firebaseSyncManager.syncWatchHistory(currentHistory)
    }

    override fun getWatchHistoryFlow(): Flow<List<Movie>> {
        return _watchHistory.asStateFlow()
    }

    override suspend fun updateWatchProgress(movieUrl: String, streamUrl: String, position: Long, duration: Long) {
        if (position <= 0L && duration <= 0L) return // Nothing to save
        
        val currentHistory = _watchHistory.value.toMutableList()
        val index = currentHistory.indexOfFirst { it.url == movieUrl }
        val isWatched = duration > 0 && position >= (duration * 0.9)
        
        if (index != -1) {
            currentHistory[index] = currentHistory[index].copy(
                playbackPosition = if (isWatched) 0L else position,
                duration = duration,
                lastPlayedStreamUrl = streamUrl,
                isWatched = isWatched
            )
        } else {
            // Movie not in history yet — add it
            val title = movieUrl.substringAfterLast("/").substringBeforeLast(".")
            currentHistory.add(0, Movie(
                title = title,
                url = movieUrl,
                type = "movie",
                playbackPosition = if (isWatched) 0L else position,
                duration = duration,
                lastPlayedStreamUrl = streamUrl,
                isWatched = isWatched
            ))
            if (currentHistory.size > 15) {
                currentHistory.removeLast()
            }
        }
        
        _watchHistory.value = currentHistory
        prefs.edit().putString("history", gson.toJson(currentHistory)).apply()
        firebaseSyncManager.syncWatchHistory(currentHistory)
        
        // Globally track watched streams
        if (isWatched) {
            val watchedSet = prefs.getStringSet("watched_streams", mutableSetOf())?.toMutableSet() ?: mutableSetOf()
            watchedSet.add(streamUrl)
            prefs.edit().putStringSet("watched_streams", watchedSet).apply()
        }
    }
}
