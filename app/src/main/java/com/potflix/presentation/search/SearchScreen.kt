package com.potflix.presentation.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.potflix.presentation.common.MovieCard
import com.potflix.presentation.navigation.Screen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    navController: NavController,
    viewModel: SearchViewModel = hiltViewModel()
) {
    val query by viewModel.searchQuery.collectAsState()
    val results by viewModel.searchResults.collectAsState()
    val loading by viewModel.isLoading.collectAsState()
    val recent by viewModel.recentSearches.collectAsState()
    val suggestions by viewModel.suggestedMovies.collectAsState()
    val categories by viewModel.categories.collectAsState()
    val genres by viewModel.genres.collectAsState()
    val years by viewModel.years.collectAsState()
    val selectedYear by viewModel.selectedYear.collectAsState()
    val selectedCategory by viewModel.selectedCategory.collectAsState()
    val selectedGenre by viewModel.selectedGenre.collectAsState()
    var active by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            SearchBar(
                query = query,
                onQueryChange = viewModel::onQueryChange,
                onSearch = {
                    viewModel.saveRecentSearch(it)
                    active = false
                },
                active = active,
                onActiveChange = { active = it },
                placeholder = { Text("Search title or director...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                colors = SearchBarDefaults.colors(
                    containerColor = Color(0xCC252C3C),
                    dividerColor = Color(0xFF2E2E2E)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (active) 0.dp else 16.dp, vertical = if (active) 0.dp else 8.dp)
            ) {
                LazyColumn(Modifier.fillMaxSize().background(Color.Transparent)) {
                    items(results.take(12), key = { it.url }) { movie ->
                        ListItem(
                            headlineContent = { Text(movie.title) },
                            supportingContent = {
                                Text(listOfNotNull(movie.year?.toString(), movie.director).joinToString(" · "))
                            },
                            leadingContent = { Icon(Icons.Default.Search, contentDescription = null) },
                            modifier = Modifier.clickable {
                                viewModel.saveRecentSearch(movie.title)
                                active = false
                                navController.navigate(Screen.Detail.createRoute(movie))
                            },
                            colors = ListItemDefaults.colors(containerColor = Color(0xFF0A0A0A))
                        )
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SearchFilterMenu("Year", selectedYear, years.map { it to it }, viewModel::setYearFilter)
                SearchFilterMenu(
                    "Category",
                    selectedCategory,
                    categories.map { it.id to it.name },
                    viewModel::setCategoryFilter
                )
                SearchFilterMenu(
                    "Genre",
                    selectedGenre,
                    genres.map { it.name to it.name },
                    viewModel::setGenreFilter
                )
                if (selectedYear != null || selectedCategory != null || selectedGenre != null) {
                    FilterChip(
                        selected = false,
                        onClick = viewModel::clearFilters,
                        label = { Text("Clear") }
                    )
                }
            }

            if (loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            if (query.isBlank() && selectedYear == null && selectedCategory == null && selectedGenre == null) {
                LazyColumn(Modifier.fillMaxSize()) {
                    if (recent.isNotEmpty()) {
                        item {
                            Text(
                                "Recent Searches",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 8.dp)
                            )
                        }
                        items(recent, key = { it }) { item ->
                            ListItem(
                                headlineContent = { Text(item) },
                                leadingContent = { Icon(Icons.Default.Search, contentDescription = null) },
                                modifier = Modifier.clickable { viewModel.onQueryChange(item) }
                            )
                        }
                    }
                    if (suggestions.isNotEmpty()) {
                        item {
                            Text(
                                "Suggested for You",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                suggestions.take(3).forEach { movie ->
                                    MovieCard(
                                        movie = movie,
                                        onClick = { navController.navigate(Screen.Detail.createRoute(movie)) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (results.isNotEmpty()) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    gridItems(results, key = { it.url }) { movie ->
                        MovieCard(
                            movie = movie,
                            onClick = { navController.navigate(Screen.Detail.createRoute(movie)) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            } else if (!loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "No matching movies or series found",
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchFilterMenu(
    title: String,
    selected: String?,
    options: List<Pair<String, String>>,
    onSelected: (String?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected != null,
            onClick = { expanded = true },
            label = { Text(selected?.let { value -> options.firstOrNull { it.first == value }?.second ?: value } ?: title) }
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Any $title") },
                onClick = { onSelected(null); expanded = false }
            )
            options.distinctBy { it.first }.forEach { (value, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = { onSelected(value); expanded = false }
                )
            }
        }
    }
}
