package com.potflix.presentation.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.potflix.domain.model.Category
import com.potflix.domain.model.Movie
import com.potflix.domain.repository.MovieRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import javax.inject.Inject
import com.potflix.data.repository.WatchlistRepository
import com.potflix.data.local.entity.LocalMovieEntity
import com.potflix.data.local.entity.toLocalMovieEntity

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: MovieRepository,
    private val watchlistRepository: WatchlistRepository,
    private val application: android.app.Application
) : ViewModel() {

    private val _categories = MutableStateFlow<List<Category>>(emptyList())
    val categories = _categories.asStateFlow()

    private val _trendingMovies = MutableStateFlow<List<Movie>>(emptyList())
    val trendingMovies = _trendingMovies.asStateFlow()

    private val _categoryMovies = MutableStateFlow<Map<String, List<Movie>>>(emptyMap())
    val categoryMovies = _categoryMovies.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading = _isLoading.asStateFlow()
    
    private val _isHeroInWatchlist = MutableStateFlow(false)
    val isHeroInWatchlist = _isHeroInWatchlist.asStateFlow()
    
    val isSyncing = MutableStateFlow(false)
    private var oneTimeSyncActive = false
    private var periodicSyncActive = false
    private fun updateSyncLoading() {
        // Background sync status is independent from screen content loading.
        isSyncing.value = oneTimeSyncActive || periodicSyncActive
    }
    val syncProgress = MutableStateFlow("Syncing Database...")

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage = _toastMessage.asStateFlow()

    val watchHistory = repository.getWatchHistoryFlow()

    fun clearToastMessage() {
        _toastMessage.value = null
    }

    fun toggleHeroWatchlist() {
        val heroMovie = _trendingMovies.value.firstOrNull() ?: return
        viewModelScope.launch {
            val entity = heroMovie.toLocalMovieEntity()
            if (_isHeroInWatchlist.value) {
                watchlistRepository.removeFromWatchlist(entity)
            } else {
                watchlistRepository.addToWatchlist(entity)
            }
        }
    }

    init {
        observeCatalogSync()
        loadHomeData()
    }

    private fun observeCatalogSync() {
        var wasOneTimeSyncing = false
        androidx.work.WorkManager.getInstance(application)
            .getWorkInfosByTagLiveData("PousheCatalogSync")
            .observeForever { workInfos ->
                val isActive = workInfos?.any {
                    it.state == androidx.work.WorkInfo.State.RUNNING ||
                        it.state == androidx.work.WorkInfo.State.ENQUEUED
                } == true

                oneTimeSyncActive = isActive
                updateSyncLoading()
                if (wasOneTimeSyncing && !isActive) loadHomeData()
                wasOneTimeSyncing = isActive
            }

        var wasPeriodicSyncing = false
        androidx.work.WorkManager.getInstance(application)
            .getWorkInfosByTagLiveData("PoushePeriodicCatalogSync")
            .observeForever { workInfos ->
                val isRunning = workInfos?.any {
                    it.state == androidx.work.WorkInfo.State.RUNNING
                } == true
                periodicSyncActive = isRunning
                updateSyncLoading()
                if (wasPeriodicSyncing && !isRunning) loadHomeData()
                wasPeriodicSyncing = isRunning
            }
    }

    private fun loadHomeData() {
        viewModelScope.launch {
            _isLoading.value = true
            
            // 1. Get Trending Banner (Top 10 mixed movies/series)
            launch {
                repository.getTrendingSuggestionsFlow("all").collect { movies ->
                    val top10 = movies.take(10)
                    _trendingMovies.value = top10
                    
                    val hero = top10.firstOrNull()
                    if (hero != null) {
                        launch {
                            watchlistRepository.isInWatchlist(hero.url).collectLatest { inWatchlist ->
                                _isHeroInWatchlist.value = inWatchlist
                            }
                        }
                    }
                    
                    // Lazy fetch TMDB details for the banner items
                    top10.forEach { movie ->
                        launch {
                            repository.getMovieDetails(movie).onSuccess { detailedMovie ->
                                if (detailedMovie.poster != null || detailedMovie.backdrop != null || detailedMovie.titleLogo != null) {
                                    val currentList = _trendingMovies.value.toMutableList()
                                    val index = currentList.indexOfFirst { it.url == movie.url }
                                    if (index != -1) {
                                        currentList[index] = detailedMovie
                                        _trendingMovies.value = currentList
                                    }
                                }
                            }
                        }
                    }
                }
            }
            
            // 2. Load all actual categories from the database
            repository.getCategories().onSuccess { dbCategories ->
                val categorySemaphore = Semaphore(4)
                val selectedCategories = dbCategories

                // Query independent Room categories concurrently, with a small cap to
                // avoid saturating SQLite on devices with a large source catalogue.
                val loadedRows = coroutineScope {
                    selectedCategories.map { category ->
                        async {
                            categorySemaphore.withPermit {
                                val movies = repository.getLatestMovies(category.id)
                                    .getOrDefault(emptyList())
                                    .take(15)
                                category to movies
                            }
                        }
                    }.awaitAll()
                }

                val dynamicCategories = loadedRows
                    .filter { it.second.isNotEmpty() }
                    .map { it.first }
                val dynamicCategoryMovies = loadedRows
                    .filter { it.second.isNotEmpty() }
                    .associate { (category, movies) -> category.id to movies }

                _categories.value = dynamicCategories
                _categoryMovies.value = dynamicCategoryMovies

                // Restore TMDB enrichment for all 15 displayed cards in each row, as in the
                // previously working behavior. Keep category database reads bounded.
                dynamicCategories.forEach { category ->
                    dynamicCategoryMovies[category.id].orEmpty().take(15).forEach { movie ->
                        launch {
                            repository.getMovieDetails(movie).onSuccess { detailedMovie ->
                                if (detailedMovie.poster != null || detailedMovie.backdrop != null || detailedMovie.titleLogo != null) {
                                    val currentMap = _categoryMovies.value.toMutableMap()
                                    val currentList = currentMap[category.id]?.toMutableList()
                                        ?: return@launch
                                    val index = currentList.indexOfFirst { it.url == movie.url }
                                    if (index >= 0) {
                                        currentList[index] = detailedMovie
                                        currentMap[category.id] = currentList
                                        _categoryMovies.value = currentMap
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Finish screen loading as soon as the local catalog query completes.
            _isLoading.value = false
        }
    }
}
