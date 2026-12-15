package com.potflix.presentation.detail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.potflix.data.repository.WatchlistRepository
import com.potflix.data.local.entity.toLocalMovieEntity
import com.potflix.domain.model.Movie
import com.potflix.domain.model.Season
import com.potflix.domain.repository.MovieRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import com.potflix.util.DownloadHelper
import javax.inject.Inject

import android.content.Context
import android.app.DownloadManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay

@HiltViewModel
class DetailViewModel @Inject constructor(
    private val repository: MovieRepository,
    private val watchlistRepository: WatchlistRepository,
    private val localDownloadDao: com.potflix.data.local.dao.LocalDownloadDao,
    private val downloadHelper: DownloadHelper,
    savedStateHandle: SavedStateHandle,
    @ApplicationContext private val context: Context
) : ViewModel() {

    val downloads = localDownloadDao.getAllDownloads().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    private val encodedJson: String = checkNotNull(savedStateHandle["movieJson"])
    private val movieJson: String = String(android.util.Base64.decode(encodedJson, android.util.Base64.URL_SAFE), Charsets.UTF_8)
    private val initialMovie: Movie = com.google.gson.Gson().fromJson(movieJson, Movie::class.java)

    private val _movie = MutableStateFlow<Movie?>(initialMovie)
    val movie = _movie.asStateFlow()

    private val _seasons = MutableStateFlow<List<Season>>(emptyList())
    val seasons = _seasons.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading = _isLoading.asStateFlow()

    private val _streamError = MutableStateFlow<String?>(null)
    val streamError = _streamError.asStateFlow()

    private val prefs = context.getSharedPreferences("potflix_prefs", Context.MODE_PRIVATE)

    private val _selectedSeasonIndex = MutableStateFlow(0)
    val selectedSeasonIndex = _selectedSeasonIndex.asStateFlow()

    private val _lastPlayedEpisodeUrl = MutableStateFlow<String?>(prefs.getString("last_played_${initialMovie.url}", null))
    val lastPlayedEpisodeUrl = _lastPlayedEpisodeUrl.asStateFlow()

    fun setSeasonIndex(index: Int) {
        _selectedSeasonIndex.value = index
    }

    fun onPlayStarted() {
        viewModelScope.launch {
            repository.addToWatchHistory(initialMovie)
        }
    }

    fun saveLastPlayedEpisode(episodeUrl: String) {
        prefs.edit().putString("last_played_${initialMovie.url}", episodeUrl).apply()
        _lastPlayedEpisodeUrl.value = episodeUrl
    }

    val isInWatchlist = watchlistRepository.isInWatchlist(initialMovie.url).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = false
    )

    init {
        loadDetails()
    }

    private fun loadDetails() {
        _isLoading.value = true
        
        // 1. Immediately fetch play URLs / Episodes to unblock the UI instantly
        if (initialMovie.type == "tv") {
            viewModelScope.launch {
                val sourceUrls = (
                    initialMovie.videos.orEmpty().map { it.url } + initialMovie.url
                ).filter { url ->
                    val path = runCatching { java.net.URI(url).path }.getOrNull() ?: url.substringBefore("?")
                    path.substringAfterLast(".", "").lowercase() !in
                        setOf("mkv", "mp4", "avi", "wmv", "mov", "flv", "webm", "ts", "m2ts", "vob", "m4v")
                }.filter { it.startsWith("http://") || it.startsWith("https://") }.distinct()

                val merged = java.util.LinkedHashMap<Int, java.util.LinkedHashMap<String, com.potflix.domain.model.Episode>>()
                for (sourceUrl in sourceUrls) {
                    val sourceSeasons = repository.getSeriesEpisodes(sourceUrl).getOrNull().orEmpty()
                    for (season in sourceSeasons) {
                        var episodes = merged[season.number]
                        if (episodes == null) {
                            episodes = java.util.LinkedHashMap<String, com.potflix.domain.model.Episode>()
                            merged[season.number] = episodes
                        }
                        for (episode in season.episodes) {
                            val key = episode.number?.toString() ?: episode.title.lowercase()
                            val existing = episodes[key]
                            if (existing == null) {
                                episodes[key] = episode
                            } else {
                                episodes[key] = existing.copy(
                                    alternativeUrls = (existing.alternativeUrls + episode.url + episode.alternativeUrls)
                                        .filter { alternateUrl -> alternateUrl != existing.url }
                                        .distinct()
                                )
                            }
                        }
                    }
                }

                val rawSeasons = merged.entries.map { entry ->
                    val seasonNumber = entry.key
                    val episodes = entry.value
                    Season(
                        name = "Season $seasonNumber",
                        number = seasonNumber,
                        episodes = episodes.values.toList()
                    )
                }.sortedBy { season -> season.number }

                val rankedSeasons = mutableListOf<Season>()
                for (season in rawSeasons) {
                    val rankedEpisodes = mutableListOf<com.potflix.domain.model.Episode>()
                    for (episode in season.episodes) {
                        val orderedUrls = rankSourceUrls(listOf(episode.url) + episode.alternativeUrls)
                        rankedEpisodes.add(
                            episode.copy(
                                url = orderedUrls.firstOrNull() ?: episode.url,
                                alternativeUrls = orderedUrls.drop(1)
                            )
                        )
                    }
                    rankedSeasons.add(season.copy(episodes = rankedEpisodes))
                }
                _seasons.value = rankedSeasons

                val lastUrl = _lastPlayedEpisodeUrl.value
                if (lastUrl != null) {
                    val seasonIdx = rankedSeasons.indexOfFirst { season ->
                        season.episodes.any { it.url == lastUrl || lastUrl in it.alternativeUrls }
                    }
                    if (seasonIdx != -1) _selectedSeasonIndex.value = seasonIdx
                }
                _isLoading.value = false
            }
        } else {
            // It's a movie, load stream URL instantly
            viewModelScope.launch {
                repository.getMovieStreamUrl(initialMovie.url).onSuccess { streamUrl ->
                    _movie.value = _movie.value?.copy(url = streamUrl)
                    _isLoading.value = false
                }.onFailure { err ->
                    _streamError.value = err.message ?: "Unknown error loading stream"
                    _isLoading.value = false
                }
            }
        }

        // 2. Fetch TMDB metadata slowly in the background
        viewModelScope.launch {
            repository.getMovieDetails(initialMovie).onSuccess { enrichedMovie ->
                // Preserve streamUrl if it was already updated by the instant loader
                val currentStreamUrl = _movie.value?.url ?: enrichedMovie.url
                _movie.value = enrichedMovie.copy(url = currentStreamUrl)
                
                // If it's a TV series, kick off episode enrichment using the newly found tmdbId
                if (enrichedMovie.type == "tv") {
                    val tmdbId = enrichedMovie.tmdbId
                    if (tmdbId != null) {
                        val enrichedSeasons = _seasons.value.toMutableList()
                        for ((index, season) in enrichedSeasons.withIndex()) {
                            val tmdbSeasonResult = repository.getTmdbSeasonDetails(tmdbId, season.number)
                            if (tmdbSeasonResult.isSuccess) {
                                val tmdbSeason = tmdbSeasonResult.getOrNull()
                                val newEpisodes = season.episodes.map { rawEpisode ->
                                    val tmdbEpisode = tmdbSeason?.episodes?.find { it.episode_number == rawEpisode.number }
                                    if (tmdbEpisode != null) {
                                        rawEpisode.copy(
                                            title = tmdbEpisode.name ?: rawEpisode.title,
                                            overview = tmdbEpisode.overview,
                                            stillPath = tmdbEpisode.still_path?.let { path -> "https://image.tmdb.org/t/p/w300$path" }
                                        )
                                    } else {
                                        rawEpisode
                                    }
                                }
                                enrichedSeasons[index] = season.copy(episodes = newEpisodes)
                                _seasons.value = enrichedSeasons.toList()
                            }
                        }
                    }
                }
            }
        }
    }

    fun toggleWatchlist() {
        viewModelScope.launch {
            if (isInWatchlist.value) {
                watchlistRepository.removeByUrl(initialMovie.url)
            } else {
                movie.value?.toLocalMovieEntity()?.copy(url = initialMovie.url)?.let {
                    watchlistRepository.addToWatchlist(it)
                }
            }
        }
    }

    fun startDownload(title: String, streamUrl: String, poster: String?) {
        downloadHelper.startDownload(title, streamUrl, poster)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(context, "Download started: $title", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    private fun sourceQualityRank(url: String): Int {
        val path = runCatching { java.net.URLDecoder.decode(java.net.URI(url).path, "UTF-8") }
            .getOrDefault(url)
            .lowercase()
        return when {
            Regex("(?i)(2160p|4k|uhd)").containsMatchIn(path) -> 4
            Regex("(?i)1080p|full.?hd").containsMatchIn(path) -> 3
            Regex("(?i)720p|hd").containsMatchIn(path) -> 2
            Regex("(?i)480p|sd").containsMatchIn(path) -> 1
            else -> 0
        }
    }

    private suspend fun rankSourceUrls(urls: List<String>): List<String> = withContext(Dispatchers.IO) {
        coroutineScope {
            urls.distinct().map { sourceUrl ->
                async {
                    val latency = runCatching {
                        val connection = java.net.URL(sourceUrl).openConnection() as java.net.HttpURLConnection
                        connection.requestMethod = "HEAD"
                        connection.connectTimeout = 1500
                        connection.readTimeout = 1800
                        val started = System.nanoTime()
                        connection.connect()
                        connection.responseCode
                        val elapsed = (System.nanoTime() - started) / 1_000_000
                        connection.disconnect()
                        elapsed
                    }.getOrDefault(Long.MAX_VALUE)
                    Triple(sourceUrl, sourceQualityRank(sourceUrl), latency)
                }
            }.awaitAll()
                .sortedWith(compareByDescending<Triple<String, Int, Long>> { it.second }.thenBy { it.third })
                .map { it.first }
        }
    }

}
