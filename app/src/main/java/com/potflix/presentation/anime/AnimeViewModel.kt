package com.potflix.presentation.anime

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.potflix.domain.model.Category
import com.potflix.domain.model.Movie
import com.potflix.domain.repository.MovieRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AnimeViewModel @Inject constructor(
    private val repository: MovieRepository
) : ViewModel() {
    private val _categories = MutableStateFlow<List<Category>>(emptyList())
    val categories = _categories.asStateFlow()

    private val _categoryAnime = MutableStateFlow<Map<String, List<Movie>>>(emptyMap())
    val categoryAnime = _categoryAnime.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading = _isLoading.asStateFlow()

    init {
        loadAnime()
    }

    private fun loadAnime() {
        viewModelScope.launch {
            _isLoading.value = true
            repository.getCategories().onSuccess { allCategories ->
                val animeCategories = allCategories.filter { category ->
                    category.id.contains("anime", ignoreCase = true) ||
                        category.name.contains("anime", ignoreCase = true) ||
                        category.id.contains("animation", ignoreCase = true) ||
                        category.name.contains("animation", ignoreCase = true)
                }.sortedBy { it.name }

                val visibleCategories = mutableListOf<Category>()
                val content = linkedMapOf<String, List<Movie>>()
                animeCategories.forEach { category ->
                    repository.getLatestMovies(category.id).onSuccess { movies ->
                        if (movies.isNotEmpty()) {
                            val isTv = category.id.contains("tvshows", ignoreCase = true) ||
                                category.id.contains("series", ignoreCase = true)
                            visibleCategories.add(category.copy(type = if (isTv) "tv" else "movie"))
                            content[category.id] = movies.take(15)
                        }
                    }
                }
                _categories.value = visibleCategories
                _categoryAnime.value = content
            }
            _isLoading.value = false
        }
    }
}
