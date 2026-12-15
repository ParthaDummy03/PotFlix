package com.potflix.presentation.search

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.potflix.domain.model.Category
import com.potflix.domain.model.Genre
import com.potflix.domain.model.Movie
import com.potflix.domain.repository.MovieRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@OptIn(FlowPreview::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val repository: MovieRepository,
    @ApplicationContext context: Context
) : ViewModel() {

    private val prefs = context.getSharedPreferences("search_prefs", Context.MODE_PRIVATE)
    private val _searchQuery = MutableStateFlow("")
    val searchQuery = _searchQuery.asStateFlow()

    private val _allResults = MutableStateFlow<List<Movie>>(emptyList())
    private val _searchResults = MutableStateFlow<List<Movie>>(emptyList())
    val searchResults = _searchResults.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading = _isLoading.asStateFlow()

    private val _recentSearches = MutableStateFlow(
        prefs.getString("recent", "")?.split(",")?.filter { it.isNotBlank() } ?: emptyList()
    )
    val recentSearches = _recentSearches.asStateFlow()

    private val _suggestedMovies = MutableStateFlow<List<Movie>>(emptyList())
    val suggestedMovies = _suggestedMovies.asStateFlow()

    private val _categories = MutableStateFlow<List<Category>>(emptyList())
    val categories = _categories.asStateFlow()
    private val _genres = MutableStateFlow<List<Genre>>(emptyList())
    val genres = _genres.asStateFlow()
    private val _years = MutableStateFlow<List<String>>(emptyList())
    val years = _years.asStateFlow()

    private val _selectedYear = MutableStateFlow<String?>(null)
    val selectedYear = _selectedYear.asStateFlow()
    private val _selectedCategory = MutableStateFlow<String?>(null)
    val selectedCategory = _selectedCategory.asStateFlow()
    private val _selectedGenre = MutableStateFlow<String?>(null)
    val selectedGenre = _selectedGenre.asStateFlow()

    private val fallbackGenres = listOf(
        "Action", "Adventure", "Animation", "Comedy", "Crime", "Documentary",
        "Drama", "Family", "Fantasy", "History", "Horror", "Music",
        "Mystery", "Romance", "Science Fiction", "Thriller", "War", "Western"
    ).mapIndexed { index, name -> Genre(id = -(index + 1L), name = name) }

    private var searchJob: Job? = null

    init {
        viewModelScope.launch {
            repository.getTrendingSuggestions("all").onSuccess { _suggestedMovies.value = it }
        }
        viewModelScope.launch {
            repository.getCategories().onSuccess { _categories.value = it }
        }
        viewModelScope.launch {
            repository.getGenres()
                .onSuccess { _genres.value = it.ifEmpty { fallbackGenres } }
                .onFailure { _genres.value = fallbackGenres }
        }
        viewModelScope.launch {
            repository.getSearchYears().onSuccess { _years.value = it }
        }
        _searchQuery
            .debounce(450)
            .distinctUntilChanged()
            .onEach { performSearch(it) }
            .launchIn(viewModelScope)
    }

    fun saveRecentSearch(query: String) {
        if (query.isBlank()) return
        val updated = _recentSearches.value.toMutableList().apply {
            remove(query)
            add(0, query)
            if (size > 5) removeAt(lastIndex)
        }
        _recentSearches.value = updated
        prefs.edit().putString("recent", updated.joinToString(",")).apply()
    }

    fun onQueryChange(query: String) {
        _searchQuery.value = query
    }

    fun setYearFilter(value: String?) {
        _selectedYear.value = value
        performSearch(_searchQuery.value)
    }

    fun setCategoryFilter(value: String?) {
        _selectedCategory.value = value
        performSearch(_searchQuery.value)
    }

    fun setGenreFilter(value: String?) {
        _selectedGenre.value = value
        performSearch(_searchQuery.value)
    }

    fun clearFilters() {
        _selectedYear.value = null
        _selectedCategory.value = null
        _selectedGenre.value = null
        performSearch(_searchQuery.value)
    }

    private fun applyFilters() {
        val year = _selectedYear.value
        val category = _selectedCategory.value
        val genre = _selectedGenre.value
        _searchResults.value = _allResults.value.filter { movie ->
            (year == null || movie.year?.toString() == year) &&
                (category == null || movie.categoryId.equals(category, ignoreCase = true)) &&
                (genre == null || movie.genres.orEmpty().any { it.equals(genre, ignoreCase = true) })
        }
    }

    private fun performSearch(query: String) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            if (query.isBlank() && _selectedYear.value == null && _selectedCategory.value == null && _selectedGenre.value == null) {
                _allResults.value = emptyList()
                _searchResults.value = emptyList()
                _isLoading.value = false
                return@launch
            }
            _isLoading.value = true
            try {
                val combined = coroutineScope {
                    val titleSearch = async {
                        repository.searchMoviesFiltered(
                            query,
                            _selectedYear.value,
                            _selectedCategory.value,
                            _selectedGenre.value
                        ).getOrDefault(emptyList())
                    }
                    val titleResults: List<Movie> = titleSearch.await()
                    val directorResults: List<Movie> = if (query.length >= 3) {
                        async { repository.searchMoviesByDirector(query).getOrDefault(emptyList()) }.await()
                    } else {
                        emptyList()
                    }
                    (titleResults + directorResults).distinctBy { it.url }
                }

                _allResults.value = combined
                _years.value = (_years.value + combined.mapNotNull { it.year?.toString() }).distinct().sortedDescending()
                applyFilters()
                _isLoading.value = false

                // Enrich only the first 12 visible candidates, with a small concurrency limit.
                val semaphore = Semaphore(3)
                coroutineScope {
                    combined.take(12).forEach { movie ->
                        launch {
                            semaphore.withPermit {
                                repository.getMovieDetails(movie).onSuccess { detailed ->
                                    if (detailed != movie) {
                                        _allResults.value = _allResults.value.map {
                                            if (it.url == movie.url) detailed else it
                                        }
                                        applyFilters()
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _allResults.value = emptyList()
                _searchResults.value = emptyList()
                _isLoading.value = false
                android.util.Log.e("SearchViewModel", "Search failed", error)
            }
        }
    }
}
