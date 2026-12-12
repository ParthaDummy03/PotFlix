package com.potflix.presentation.detail

import android.content.Intent

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.border
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import coil.compose.AsyncImage
import com.potflix.presentation.navigation.Screen

private fun isDirectVideoUrl(url: String): Boolean {
    if (url.isBlank()) return false
    val path = runCatching { java.net.URI(url).path }.getOrNull()
        ?: url.substringBefore('?').substringBefore('#')
    return path.substringAfterLast('.', "").lowercase() in
        setOf("mkv", "mp4", "avi", "wmv", "mov", "flv", "webm", "ts", "m2ts", "vob", "m4v")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    navController: NavController,
    viewModel: DetailViewModel = hiltViewModel()
) {
    val movie by viewModel.movie.collectAsState()
    val seasons by viewModel.seasons.collectAsState()
    val streamError by viewModel.streamError.collectAsState()
    val selectedSeasonIndex by viewModel.selectedSeasonIndex.collectAsState()
    val lastPlayedEpisodeUrl by viewModel.lastPlayedEpisodeUrl.collectAsState()
    val downloads by viewModel.downloads.collectAsState()
    val selectedSeason = seasons.getOrNull(selectedSeasonIndex)
    
    val context = androidx.compose.ui.platform.LocalContext.current
    val videoSources = movie?.videos.orEmpty()
        .distinctBy { it.url }
        .filter { source -> isDirectVideoUrl(source.url) }
    var latencyOrderedSources by remember(videoSources) {
        mutableStateOf(videoSources)
    }
    LaunchedEffect(videoSources) {
        latencyOrderedSources = withContext(Dispatchers.IO) {
            coroutineScope {
                videoSources.map { source ->
                    async {
                        val latency = runCatching {
                            val connection = java.net.URL(source.url).openConnection() as java.net.HttpURLConnection
                            connection.requestMethod = "HEAD"
                            connection.connectTimeout = 1800
                            connection.readTimeout = 2200
                            val started = System.nanoTime()
                            connection.connect()
                            connection.responseCode
                            val elapsed = (System.nanoTime() - started) / 1_000_000
                            connection.disconnect()
                            if (elapsed >= 0) elapsed else Long.MAX_VALUE
                        }.getOrDefault(Long.MAX_VALUE)
                        source to latency
                    }
                }.awaitAll().sortedBy { it.second }.map { it.first }
            }
        }
    }
    val autoVideoUrl = latencyOrderedSources.firstOrNull()?.url
        ?: movie?.url?.takeIf { isDirectVideoUrl(it) }.orEmpty()
    var selectedVideoUrl by remember(movie?.url, latencyOrderedSources) {
        mutableStateOf(autoVideoUrl)
    }
    fun playVideo(
        streamUrl: String,
        title: String,
        fallbackUrls: List<String> = latencyOrderedSources.map { it.url }.filter { it != streamUrl }
    ) {
        val pos = movie?.playbackPosition ?: 0L
        val movieUrl = movie?.url ?: streamUrl
        context.startActivity(
            Intent(context, com.potflix.presentation.player.PlayerActivity::class.java).apply {
                putExtra("movieUrl", movieUrl)
                putExtra("streamUrl", streamUrl)
                putExtra("title", title)
                putExtra("playbackPosition", pos)
                putStringArrayListExtra("fallbackUrls", ArrayList(fallbackUrls.filter { it != streamUrl }))
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(movie?.title ?: "Details") },
                navigationIcon = {
                    IconButton(onClick = { navController.navigateUp() }) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White
                )
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 80.dp
            )
        ) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(370.dp)
                ) {
                    AsyncImage(
                        model = movie?.backdrop ?: movie?.poster,
                        contentDescription = movie?.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                androidx.compose.ui.graphics.Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color.Black.copy(alpha = 0.12f),
                                        0.42f to Color.Black.copy(alpha = 0.18f),
                                        1.0f to MaterialTheme.colorScheme.background
                                    )
                                )
                            )
                    )
                    AsyncImage(
                        model = movie?.poster,
                        contentDescription = movie?.title,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 20.dp, bottom = 18.dp)
                            .width(104.dp)
                            .height(154.dp)
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                            .border(
                                1.dp,
                                Color.White.copy(alpha = 0.25f),
                                androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                            ),
                        contentScale = ContentScale.Crop
                    )
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 138.dp, end = 18.dp, bottom = 28.dp)
                    ) {
                        val titleLogo = movie?.titleLogo
                        if (!titleLogo.isNullOrBlank()) {
                            AsyncImage(
                                model = titleLogo,
                                contentDescription = movie?.title,
                                modifier = Modifier.widthIn(max = 220.dp).heightIn(max = 66.dp),
                                contentScale = ContentScale.Fit
                            )
                        } else {
                            Text(
                                text = movie?.title ?: "Loading details…",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                maxLines = 3,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = listOfNotNull(
                                movie?.year?.takeIf { it > 0 }?.toString(),
                                movie?.certification?.takeIf { it.isNotBlank() },
                                movie?.runtime?.takeIf { it > 0 }?.let { "${it} min" }
                            ).joinToString("  •  "),
                            color = Color.White.copy(alpha = 0.88f),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }

            item {
                Column(modifier = Modifier.padding(16.dp)) {
                    // Netflix-style Metadata Row
                    val inWatchlist by viewModel.isInWatchlist.collectAsState()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            movie?.rating?.let { rating ->
                                if (rating > 0) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(androidx.compose.material.icons.Icons.Default.Star, contentDescription = "Rating", tint = Color(0xFFFFC107), modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = String.format("%.1f", rating),
                                            color = Color(0xFFFFC107),
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp
                                        )
                                        Text("TMDB", color = Color.White.copy(alpha = 0.58f), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            movie?.year?.let { year ->
                                if (year > 0) {
                                    if ((movie?.rating ?: 0.0) > 0) Text("•", color = Color.Gray)
                                    Text(year.toString(), color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp)
                                }
                            }
                            movie?.quality?.let { quality ->
                                Text("•", color = Color.Gray)
                                Box(
                                    modifier = Modifier
                                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                                        .background(Color.White.copy(alpha = 0.2f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(quality.uppercase(), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            movie?.certification?.takeIf { it.isNotBlank() }?.let { certification ->
                                Box(
                                    modifier = Modifier
                                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
                                        .background(MaterialTheme.colorScheme.secondaryContainer)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        certification,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        
                        var myListFocused by remember { mutableStateOf(false) }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                                .background(if (inWatchlist) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.15f))
                                .onFocusChanged { myListFocused = it.isFocused }
                                .then(if (myListFocused) Modifier.border(2.dp, Color.White, androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) else Modifier)
                                .clickable { viewModel.toggleWatchlist() }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = if (inWatchlist) Icons.Default.Check else Icons.Default.Add,
                                contentDescription = null,
                                tint = if (inWatchlist) MaterialTheme.colorScheme.primary else Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "My List", 
                                color = if (inWatchlist) MaterialTheme.colorScheme.primary else Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }
                    
                    movie?.trailerKey?.takeIf { it.isNotBlank() }?.let { trailerKey ->
                        Spacer(modifier = Modifier.height(18.dp))
                        Text(text = "Trailer", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Spacer(modifier = Modifier.height(10.dp))
                        AndroidView(
                            factory = { viewContext ->
                                WebView(viewContext).apply {
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    webChromeClient = WebChromeClient()
                                    webViewClient = WebViewClient()
                                    loadUrl("https://www.youtube-nocookie.com/embed/$trailerKey?playsinline=1&rel=0")
                                }
                            },
                            modifier = Modifier.fillMaxWidth().height(210.dp)
                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
                        )
                    }

                    if (!movie?.genres.isNullOrEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = movie!!.genres!!.joinToString(" • "),
                            color = Color.White.copy(alpha = 0.9f),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp
                        )
                    }
                    
                    if (!movie?.cast.isNullOrEmpty()) {
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Cast",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        androidx.compose.foundation.lazy.LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(movie!!.cast!!) { actor ->
                                Box(
                                    modifier = Modifier
                                        .background(Color(0xFF222222), shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = actor,
                                        color = Color.LightGray,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                    movie?.director?.takeIf { it.isNotBlank() }?.let { director ->
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = if (movie?.type == "tv") "Created by  $director" else "Directed by  $director",
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.82f),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    movie?.releaseDate?.takeIf { it.isNotBlank() }?.let { releaseDate ->
                        Text(
                            text = "Release date  $releaseDate",
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    
                    Text(
                        text = movie?.overview?.takeIf { it.isNotBlank() } ?: "No overview available.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                        lineHeight = 22.sp
                    )
                    
                    Spacer(modifier = Modifier.height(24.dp))
                    
                    if (seasons.isEmpty()) {
                        val isVideoUrl = isDirectVideoUrl(movie?.url.orEmpty()) || videoSources.isNotEmpty()
                        
                        if (streamError != null) {
                            Text(
                                text = "Failed to load stream: $streamError\nURL: ${movie?.url}",
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                        }

                        if (isVideoUrl) {
                            Text("Available quality", fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = selectedVideoUrl == autoVideoUrl,
                                    onClick = { selectedVideoUrl = autoVideoUrl },
                                    label = { Text("AUTO") }
                                )
                                videoSources.sortedByDescending { source ->
                                    when (source.quality.lowercase()) {
                                        "1080p" -> 3
                                        "720p" -> 2
                                        "480p" -> 1
                                        else -> 0
                                    }
                                }.forEach { source ->
                                    FilterChip(
                                        selected = selectedVideoUrl == source.url,
                                        onClick = { selectedVideoUrl = source.url },
                                        label = { Text(source.quality.uppercase()) }
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            var playBtnFocused by remember { mutableStateOf(false) }
                            Button(
                                onClick = {
                                    movie?.let {
                                        viewModel.onPlayStarted()
                                        playVideo(selectedVideoUrl.ifBlank { autoVideoUrl.ifBlank { it.url } }, it.title)
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .onFocusChanged { playBtnFocused = it.isFocused }
                                    .then(
                                        if (playBtnFocused) Modifier.padding(0.dp) else Modifier
                                    ),
                                border = if (playBtnFocused) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color.White,
                                    contentColor = Color.Black
                                ),
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = "Play", modifier = Modifier.size(24.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Play", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            }
                            
                            Spacer(modifier = Modifier.height(12.dp))
                            
                            val download = downloads.find { it.streamUrl == selectedVideoUrl }
                            
                            var downloadBtnFocused by remember { mutableStateOf(false) }
                            Button(
                                onClick = {
                                    if (download == null || download.status == com.potflix.service.DownloadService.STATUS_FAILED) {
                                        movie?.let {
                                            viewModel.startDownload(it.title, selectedVideoUrl.ifBlank { it.url }, it.poster)
                                        }
                                    } else if (download.status == com.potflix.service.DownloadService.STATUS_SUCCESSFUL) {
                                        val streamUrl = download.localUri
                                        if (streamUrl != null) {
                                            val movieUrl = movie?.url ?: streamUrl
                                            navController.navigate(Screen.Player.createRoute(movieUrl, streamUrl, download.title ?: "Video"))
                                        }
                                    } else {
                                        navController.navigate(Screen.Watchlist.route)
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .onFocusChanged { downloadBtnFocused = it.isFocused }
                                    .then(if (downloadBtnFocused) Modifier.padding(0.dp) else Modifier)
                                    .background(
                                        if (download != null && download.status != com.potflix.service.DownloadService.STATUS_FAILED && download.status != com.potflix.service.DownloadService.STATUS_SUCCESSFUL)
                                            Color.White.copy(alpha = 0.15f)
                                        else
                                            Color.Transparent,
                                        shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
                                    )
                                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                                    .drawWithContent {
                                        if (download != null && download.status != com.potflix.service.DownloadService.STATUS_FAILED && download.status != com.potflix.service.DownloadService.STATUS_SUCCESSFUL) {
                                            val fraction = download.progress / 100f
                                            drawRect(
                                                color = Color(0xFFE50914).copy(alpha = 0.6f),
                                                size = Size(width = size.width * fraction, height = size.height)
                                            )
                                        }
                                        drawContent()
                                    },
                                border = if (downloadBtnFocused) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (download?.status == com.potflix.service.DownloadService.STATUS_SUCCESSFUL) 
                                        Color(0xFF4CAF50) 
                                    else if (download != null && download.status != com.potflix.service.DownloadService.STATUS_FAILED)
                                        Color.Transparent
                                    else Color.White.copy(alpha = 0.15f),
                                    contentColor = Color.White
                                )
                            ) {
                                if (download != null) {
                                    if (download.status == com.potflix.service.DownloadService.STATUS_SUCCESSFUL) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Play Offline", fontWeight = FontWeight.SemiBold)
                                    } else if (download.status == com.potflix.service.DownloadService.STATUS_FAILED) {
                                        Icon(painter = androidx.compose.ui.res.painterResource(id = com.potflix.R.drawable.ic_nav_downloads), contentDescription = null, modifier = Modifier.size(20.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Retry Download", fontWeight = FontWeight.SemiBold)
                                    } else {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            color = Color.White,
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        val statusText = if (download.status == com.potflix.service.DownloadService.STATUS_PAUSED) "Paused" else "Downloading..."
                                        Text("$statusText ${download.progress}%", fontWeight = FontWeight.SemiBold)
                                    }
                                } else {
                                    Icon(painter = androidx.compose.ui.res.painterResource(id = com.potflix.R.drawable.ic_nav_downloads), contentDescription = null, modifier = Modifier.size(20.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Download", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        } else if (streamError == null) {
                            Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }

            if (seasons.isNotEmpty()) {
                item {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Episodes",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                        
                        androidx.compose.foundation.lazy.LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(seasons.size) { index ->
                                val season = seasons[index]
                                val isSelected = index == selectedSeasonIndex
                                var seasonFocused by remember { mutableStateOf(false) }
                                Box(
                                    modifier = Modifier
                                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                                        .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.15f))
                                        .onFocusChanged { seasonFocused = it.isFocused }
                                        .then(if (seasonFocused) Modifier.border(2.dp, Color.White, androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) else Modifier)
                                        .clickable { viewModel.setSeasonIndex(index) }
                                        .padding(horizontal = 16.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = season.name,
                                        color = if (isSelected) MaterialTheme.colorScheme.onPrimary else Color.White,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        fontSize = 14.sp
                                    )
                                }
                            }
                        }
                    }
                }
                
                if (selectedSeason != null) {
                    itemsIndexed(
                        items = selectedSeason.episodes,
                        key = { index, episode -> "${episode.url}#episode-$index" }
                    ) { _, episode ->
                        var episodeFocused by remember { mutableStateOf(false) }
                        ListItem(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { episodeFocused = it.isFocused }
                                .then(if (episodeFocused) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).background(Color.White.copy(alpha=0.05f)) else Modifier)
                                .clickable {
                                    val epDownload = downloads.find { it.streamUrl == episode.url }
                                    viewModel.onPlayStarted()
                                    viewModel.saveLastPlayedEpisode(episode.url)
                                    
                                    if (epDownload?.status == com.potflix.service.DownloadService.STATUS_SUCCESSFUL && epDownload.localUri != null) {
                                        playVideo(epDownload.localUri, epDownload.title)
                                    } else {
                                        playVideo(episode.url, episode.title, episode.alternativeUrls)
                                    }
                                },
                            headlineContent = { 
                                val titleText = if ((episode.number ?: 0) > 0) "${episode.number}. ${episode.title}" else episode.title
                                Text(
                                    text = titleText, 
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                ) 
                            },
                            supportingContent = { 
                                Column {
                                    if (!episode.overview.isNullOrEmpty()) {
                                        Text(
                                            text = episode.overview ?: "",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.White.copy(alpha = 0.7f),
                                            maxLines = 2,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(vertical = 4.dp)
                                        )
                                    }
                                    if (!episode.quality.isNullOrEmpty()) {
                                        Text(episode.quality ?: "", style = MaterialTheme.typography.labelMedium) 
                                    }
                                    if (episode.url == lastPlayedEpisodeUrl) {
                                        Text(
                                            text = "Last Played",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(top = 2.dp)
                                        )
                                    }
                                }
                            },
                            leadingContent = {
                                if (episode.stillPath != null) {
                                    Box(modifier = Modifier.width(120.dp).height(68.dp)) {
                                        AsyncImage(
                                            model = episode.stillPath,
                                            contentDescription = null,
                                            modifier = Modifier.fillMaxSize().clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)),
                                            contentScale = ContentScale.Crop
                                        )
                                        Icon(
                                            Icons.Default.PlayArrow,
                                            contentDescription = "Play",
                                            tint = Color.White,
                                            modifier = Modifier.align(Alignment.Center).size(24.dp).background(Color.Black.copy(alpha = 0.6f), androidx.compose.foundation.shape.CircleShape)
                                        )
                                    }
                                } else {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(40.dp))
                                }
                            },
                            trailingContent = {
                                val epDownload = downloads.find { it.streamUrl == episode.url }
                                IconButton(
                                    onClick = {
                                        if (epDownload == null || epDownload.status == com.potflix.service.DownloadService.STATUS_FAILED) {
                                            val fullTitle = "${movie?.title ?: "TV Show"} - S${selectedSeason?.number ?: 1}E${episode.number ?: 1} - ${episode.title}"
                                            viewModel.startDownload(
                                                title = fullTitle,
                                                streamUrl = episode.url,
                                                poster = episode.stillPath ?: movie?.poster
                                            )
                                        } else {
                                            navController.navigate(Screen.Watchlist.route)
                                        }
                                    }
                                ) {
                                    if (epDownload != null) {
                                        if (epDownload.status == com.potflix.service.DownloadService.STATUS_SUCCESSFUL) {
                                            Icon(androidx.compose.material.icons.Icons.Default.Check, contentDescription = "Downloaded", tint = Color(0xFF4CAF50))
                                        } else if (epDownload.status == com.potflix.service.DownloadService.STATUS_FAILED) {
                                            Icon(painter = androidx.compose.ui.res.painterResource(id = com.potflix.R.drawable.ic_nav_downloads), contentDescription = "Retry", tint = MaterialTheme.colorScheme.error)
                                        } else {
                                            CircularProgressIndicator(
                                                progress = { epDownload.progress / 100f },
                                                modifier = Modifier.size(24.dp),
                                                color = MaterialTheme.colorScheme.primary,
                                                strokeWidth = 2.dp
                                            )
                                        }
                                    } else {
                                        Icon(painter = androidx.compose.ui.res.painterResource(id = com.potflix.R.drawable.ic_nav_downloads), contentDescription = "Download")
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}
