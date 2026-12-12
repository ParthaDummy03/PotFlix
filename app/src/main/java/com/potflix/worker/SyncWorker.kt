package com.potflix.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.potflix.data.local.dao.MovieDao
import com.potflix.data.remote.PotFlixApi
import com.potflix.data.remote.PotFlixScraper
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import android.util.Log
import androidx.work.workDataOf
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.potflix.data.local.entity.PreCrawledMovie


@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val movieDao: MovieDao,
    private val api: PotFlixApi,
    private val serverPreferences: com.potflix.data.local.preferences.ServerPreferences,
    private val aListScraper: com.potflix.data.remote.AListScraper
) : CoroutineWorker(context, workerParams) {

    private val catalogMutex = Mutex()
    private val visitedMovieDirectories = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val visitedTvDirectories = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val visitedMixedDirectories = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val sourceDirectoryCounts = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
    private val directorySemaphore = Semaphore(8)
    private val maxDirectoriesPerSource = 900

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val folderUrl = inputData.getString("folderUrl")
            val categoryName = inputData.getString("categoryName")
            val isTvSeries = inputData.getBoolean("isTvSeries", false)
            val isFullSync = inputData.getBoolean("isFullSync", false)
            val isInitialLoad = inputData.getBoolean("isInitialLoad", true)

            if (folderUrl != null && categoryName != null) {
                setProgress(workDataOf("progress_msg" to "Starting sync for $categoryName...", "progress_pct" to 0f))
                Log.d("SyncWorker", "Starting sync for $categoryName at $folderUrl")

                if (isTvSeries) {
                    syncTvSeries(categoryName, folderUrl)
                } else {
                    val yearsToSync = listOf("2026", "2025", "2024", "2023", "2022")
                    syncMovies(categoryName, folderUrl, yearsToSync, 0f, 100f, isFullSync)
                }
            } else {
                // AUTOMATIC FETCHING
                setProgress(workDataOf("progress_msg" to "Discovering server content...", "progress_pct" to 0f))
                
                // Ignore the old single-server pre-crawled shortcut: every sync must merge all configured mirrors.

                // Always build the catalog from every configured content source.
                syncAllConfiguredSources()

            }

            applicationContext.getSharedPreferences("potflix_prefs", Context.MODE_PRIVATE)
                .edit()
                .putLong("last_sync_time", System.currentTimeMillis())
                .apply()
            if (folderUrl == null) {
                applicationContext.getSharedPreferences("potflix_prefs", Context.MODE_PRIVATE)
                    .edit().putInt("catalog_crawl_version", 3).apply()
            }
            setProgress(workDataOf("progress_msg" to "Sync completed successfully!", "progress_pct" to 100f))
            Log.d("SyncWorker", "Background sync completed successfully")
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("SyncWorker", "Sync failed; WorkManager will retry", e)
            Result.retry()
        }
    }

    private suspend fun syncAllConfiguredSources() {
        data class SourceRoot(
            val label: String,
            val url: String,
            val category: String = label,
            val tv: Boolean = false,
            val deepTraversal: Boolean = false
        )
        visitedMovieDirectories.clear()
        visitedTvDirectories.clear()
        visitedMixedDirectories.clear()
        sourceDirectoryCounts.clear()

        val movieRoots = listOf(
            SourceRoot("CTG English", "https://ftp.ctgfun.com/English/", "English Movies"),
            SourceRoot("CTG Hindi", "https://ftp.ctgfun.com/Indian/Hindi%20Movies/", "Hindi Movies"),
            SourceRoot("CTG South Indian", "https://ftp.ctgfun.com/Indian/South%20Indian%20Movies/", "South Indian Movies"),
            SourceRoot("CTG Others", "https://ftp.ctgfun.com/Others/", "Foreign Language Movies"),
            SourceRoot("Plus English", "https://fs.plus.net.bd/Movies/English/", "English Movies"),
            SourceRoot("Plus Hindi", "https://fs.plus.net.bd/Movies/Hindi/", "Hindi Movies"),
            SourceRoot("Plus Indian Bangla", "https://fs.plus.net.bd/Movies/Indian-Bangla/", "Bangla Movies"),
            SourceRoot("Plus South Indian", "https://fs.plus.net.bd/Movies/South-Indian/", "South Indian Movies"),
            SourceRoot("Plus Asian Anime", "https://fs.plus.net.bd/Movies/Asian-Anime/", "Anime Movies"),
            SourceRoot("FTP-1 English Movies", "http://146.196.48.10/FILE--SERVER/FTP-1/English%20Movies/", "English Movies", deepTraversal = true),
            SourceRoot("FTP-2 Foreign Language Movies", "http://146.196.48.10/FILE--SERVER/FTP-2/Foreign%20Language%20Movies/", "Foreign Language Movies", deepTraversal = true),
            SourceRoot("FTP-2 Hindi Movies", "http://146.196.48.10/FILE--SERVER/FTP-2/Hindi%20Movies/", "Hindi Movies", deepTraversal = true),
            SourceRoot("FTP-2 South Indian Movies", "http://146.196.48.10/FILE--SERVER/FTP-2/South%20Indian%20Movies/", "South Indian Movies", deepTraversal = true)
        ) + (1..11).flatMap { disk ->
            listOf(
                SourceRoot(
                    "CTG Movie Disk $disk",
                    "https://movie.ctgfun.com/disk$disk/",
                    "Movies",
                    deepTraversal = disk == 1
                ),
                SourceRoot(
                    "CTG Media Disk $disk",
                    "https://media.ctgfun.com/disk$disk/",
                    "Movies",
                    deepTraversal = disk == 2 || disk == 3
                )
            )
        } + listOf(
            SourceRoot("CTG Download", "https://dl.ctgfun.com/", "Movies"),
            SourceRoot("CTG Data", "https://data.ctgfun.com/", "Movies")
        )

        val tvRoots = listOf(
            SourceRoot("TV Series - CTGfun", "https://ftp.ctgfun.com/TV_Series/", "TV Series - CTGfun", true),
            SourceRoot("TV Series - Plus TV Shows", "https://fs.plus.net.bd/Shows/Tv-Shows/", "TV Series - Plus TV Shows", true),
            SourceRoot("TV Series - Plus Indian Web Series", "https://fs.plus.net.bd/Shows/Indian-Web-Series/", "TV Series - Plus Indian Web Series", true),
            SourceRoot("TV Series - Plus Anime Shows", "https://fs.plus.net.bd/Shows/Anime-Shows/", "TV Series - Plus Anime Shows", true),
            SourceRoot(
                "FTP-2 Hindi TV Series",
                "http://146.196.48.10/FILE--SERVER/FTP-2/Hindi%20Movies/Hindi%20Tv%20Series/",
                "Hindi TV Series",
                true
            )
        )
        val scraper = PotFlixScraper
        val total = movieRoots.size + tvRoots.size
        val completed = java.util.concurrent.atomic.AtomicInteger(0)
        val semaphore = Semaphore(6)

        coroutineScope {
            (movieRoots + tvRoots).map { root ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val current = completed.get()
                        setProgress(workDataOf(
                            "progress_msg" to "Scanning ${root.label}...",
                            "progress_pct" to (current * 100f / total)
                        ))
                        try {
                            val timeoutMs = if (root.deepTraversal) 360_000L else 180_000L
                            val finished = withTimeoutOrNull(timeoutMs) {
                                if (root.tv) {
                                    crawlTvSource(root.url, root.category, 0, scraper)
                                } else {
                                    crawlMovieSource(
                                        root.url,
                                        root.category,
                                        0,
                                        scraper,
                                        sourceKey = root.label,
                                        deepTraversal = root.deepTraversal
                                    )
                                }
                                true
                            } ?: false
                            if (!finished) {
                                Log.w("SyncWorker", "Source timed out after ${timeoutMs / 1000}s: ${root.label}")
                            } else {
                                Unit
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w("SyncWorker", "Source unavailable: ${root.url}", e)
                        } finally {
                            val done = completed.incrementAndGet()
                            setProgress(workDataOf(
                                "progress_msg" to "Scanned $done of $total sources",
                                "progress_pct" to (done * 100f / total)
                            ))
                        }
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun crawlMovieSource(
        url: String,
        category: String,
        depth: Int,
        scraper: com.potflix.data.remote.DirectoryScraper,
        folderName: String = url.trimEnd('/').substringAfterLast('/'),
        sourceKey: String = category,
        deepTraversal: Boolean = false
    ) {
        val maxDepth = if (deepTraversal) 10 else 7
        val directoryLimit = if (deepTraversal) 2500 else maxDirectoriesPerSource
        val normalizedUrl = url.trimEnd('/') + "/"
        if (depth > maxDepth || !visitedMovieDirectories.add(normalizedUrl)) return
        val count = sourceDirectoryCounts.computeIfAbsent(sourceKey) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
        if (count > directoryLimit) return
        val resolvedCategory = categoryForFolder(folderName, category)
        val entries = directorySemaphore.withPermit { scraper.scrapeDirectory(url) }
        if (entries.isEmpty()) return

        val yearFolder = entries.filter {
            it.isDirectory && it.name.matches(Regex("(?i)^(?:year\\s*)?\\(?((19|20)\\d{2})\\)?(?:\\s*(movies?|films?))?$"))
        }
        if (yearFolder.isNotEmpty()) {
            for (year in yearFolder) {
                val yearEntries = scraper.scrapeDirectory(year.url)
                val movieDirectories = yearEntries.filter {
                    it.isDirectory &&
                        !Regex("(?i)(tv\\s*series|web\\s*series|\\bseries\\b|season\\s*\\d|\\bnatok\\b|\\bserial\\b)")
                            .containsMatchIn(it.name) &&
                        !isStructuralMovieFolder(it.name)
                }
                processMovieFolders(movieDirectories, resolvedCategory, year.name.filter(Char::isDigit), scraper)
                processMovieFiles(
                    yearEntries.filter { it.isVideo && !Regex("(?i)S\\d{1,2}E\\d{1,2}|Episode\\s*\\d+").containsMatchIn(it.name) },
                    resolvedCategory
                )

                // Year directories can contain nested genre/language/letter folders.
                // Continue traversing those folders instead of stopping at the year level.
                val nestedStructuralFolders = yearEntries.filter { entry ->
                    entry.isDirectory &&
                        entry !in movieDirectories &&
                        !Regex("(?i)(tv\\s*series|web\\s*series|\\bseries\\b|season\\s*\\d|\\bnatok\\b|\\bserial\\b)")
                            .containsMatchIn(entry.name)
                }
                for (nestedFolder in nestedStructuralFolders.take(if (deepTraversal) 400 else 200)) {
                    crawlMovieSource(
                        nestedFolder.url,
                        resolvedCategory,
                        depth + 1,
                        scraper,
                        folderName = nestedFolder.name,
                        sourceKey = sourceKey,
                        deepTraversal = deepTraversal
                    )
                }
            }
            return
        }

        val movieFolders = entries.filter { entry ->
            entry.isDirectory &&
                !Regex("(?i)(tv\\s*series|web\\s*series|\\bseries\\b|season\\s*\\d|\\bnatok\\b|\\bserial\\b)")
                    .containsMatchIn(entry.name) &&
                (
                    Regex(".*\\((19|20)\\d{2}\\).*").matches(entry.name) ||
                    Regex(".*\\b(19|20)\\d{2}\\b.*").matches(entry.name)
                )
        }
        if (movieFolders.isNotEmpty()) {
            processMovieFolders(movieFolders, resolvedCategory, "", scraper)
        }
        processMovieFiles(entries.filter { it.isVideo }, resolvedCategory)

        val ignoredNames = setOf("apps", "games", "software", "tutorials", "streamx", "plex", "live")
        val seriesFolders = entries.filter { entry ->
            entry.isDirectory && Regex("(?i)(tv\\s*series|web\\s*series|\\bseries\\b|season\\s*\\d|\\bnatok\\b|\\bserial\\b)")
                .containsMatchIn(entry.name)
        }
        val structuralFolders = entries.filter { entry ->
            entry.isDirectory &&
                entry !in movieFolders &&
                entry !in yearFolder &&
                entry !in seriesFolders &&
                entry.name.trimEnd('/').lowercase() !in ignoredNames
        }
        for (folder in structuralFolders.take(if (deepTraversal) 400 else 200)) {
            crawlMovieSource(
                folder.url,
                resolvedCategory,
                depth + 1,
                scraper,
                folderName = folder.name,
                sourceKey = sourceKey,
                deepTraversal = deepTraversal
            )
        }
    }

    private fun categoryForFolder(folderName: String, fallback: String): String {
        val name = folderName.lowercase().replace('-', ' ').replace('_', ' ')
        return when {
            Regex("(?i)\\b(bangla|bengali|kolkata)\\b").containsMatchIn(name) -> "Bangla Movies"
            Regex("(?i)\\b(hindi|bollywood)\\b").containsMatchIn(name) -> "Hindi Movies"
            Regex("(?i)\\b(south\\s*indian|tamil|telugu|malayalam|kannada)\\b").containsMatchIn(name) -> "South Indian Movies"
            Regex("(?i)\\b(english|hollywood)\\b").containsMatchIn(name) -> "English Movies"
            Regex("(?i)\\banime\\b").containsMatchIn(name) -> "Anime Movies"
            Regex("(?i)\\b(foreign|international|korean|japanese|chinese|thai|asian)\\b").containsMatchIn(name) -> "Foreign Language Movies"
            else -> fallback
        }
    }

    private fun isStructuralMovieFolder(folderName: String): Boolean {
        val name = folderName.trim().lowercase()
        return name.matches(Regex("[a-z]")) ||
            name.matches(Regex("\\d{1,2}")) ||
            name.matches(Regex("(?i)^(?:year\\s*)?\\(?((19|20)\\d{2})\\)?(?:\\s*(movies?|films?))?$")) ||
            name.matches(Regex("(?i)^[a-z]\\s*[-–]\\s*[a-z]$")) ||
            name.matches(Regex("(?i)^[a-z]\\s+to\\s+[a-z]$")) ||
            Regex("(?i)^(english|english movies|hindi|hindi movies|bangla|bangla movies|bengali|bengali movies|foreign language|foreign language movies|foreign|international|south indian|south indian movies|tamil|telugu|malayalam|kannada|hollywood|bollywood|anime|anime movies|asian anime|movies|films|all movies|action|adventure|animation|comedy|crime|documentary|drama|family|fantasy|horror|mystery|romance|sci.?fi|thriller|war|western|dubbed|dual audio|subtitles|1080p|720p|480p)$")
                .matches(name)
    }

    private val tvDirectorySemaphore = Semaphore(12)

    private suspend fun crawlTvSource(
        url: String,
        category: String,
        depth: Int,
        scraper: com.potflix.data.remote.DirectoryScraper,
        folderName: String = url.trimEnd('/').substringAfterLast('/').ifBlank { category }
    ) {
        if (depth > 8 || !visitedTvDirectories.add("$category|$url")) return
        val count = sourceDirectoryCounts.computeIfAbsent(category) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
        if (count > maxDirectoriesPerSource) return

        val entries = directorySemaphore.withPermit { scraper.scrapeDirectory(url) }
        if (entries.isEmpty()) {
            Log.d("SyncWorker", "TV directory empty/unavailable: $url")
            return
        }

        val directories = entries.filter { it.isDirectory }
        val hasSeasonFolders = directories.any {
            Regex("(?i)^(season|s)\\s*\\d+").containsMatchIn(it.name)
        }
        val hasDirectEpisodes = entries.any { it.isVideo }

        // A show is a folder containing seasons or episode files.
        // Year/category/A-Z folders are traversed instead of being indexed as shows.
        val looksLikeMovieFolder = Regex("(?i).*\\b(19|20)\\d{2}\\b.*").matches(folderName) &&
            !Regex("(?i)(tv\\s*series|web\\s*series|season)").containsMatchIn(folderName)
        if (depth > 0 && (hasSeasonFolders || hasDirectEpisodes) && !looksLikeMovieFolder) {
            processSeriesFolder(folderName, url, category)
            Log.d("SyncWorker", "Indexed TV show candidate: $folderName ($url)")
            return
        }

        if (depth == 8) return

        coroutineScope {
            directories.take(200).map { child ->
                async(Dispatchers.IO) {
                    crawlTvSource(
                        url = child.url,
                        category = category,
                        depth = depth + 1,
                        scraper = scraper,
                        folderName = child.name
                    )
                }
            }.awaitAll()
        }
    }

    private suspend fun crawlMixedSource(
        url: String,
        movieCategory: String,
        tvCategory: String,
        depth: Int,
        scraper: com.potflix.data.remote.DirectoryScraper,
        folderName: String = url.trimEnd('/').substringAfterLast('/').ifBlank { movieCategory },
        inheritedMode: String? = null
    ) {
        if (depth > 8 || !visitedMixedDirectories.add(url)) return
        val count = sourceDirectoryCounts.computeIfAbsent(movieCategory) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
        if (count > maxDirectoriesPerSource) return
        val entries = directorySemaphore.withPermit { scraper.scrapeDirectory(url) }
        if (entries.isEmpty()) return

        val directories = entries.filter { it.isDirectory }
        val hasSeasonFolders = directories.any {
            Regex("(?i)^(season|s)\\s*\\d+").containsMatchIn(it.name)
        }
        val videoFiles = entries.filter { it.isVideo }
        val hasEpisodeFiles = videoFiles.any {
            Regex("(?i)S\\d{1,2}E\\d{1,2}|\\bE\\d{1,3}\\b|Episode\\s*\\d+").containsMatchIn(it.name)
        }
        val explicitTv = Regex("(?i)(tv\\s*series|web\\s*series|\\bseries\\b|season|\\bnatok\\b|\\bserial\\b|\\bdrama\\b)")
            .containsMatchIn(folderName)
        val explicitMovie = Regex("(?i)\\b(movie|movies|film|films|cinema)\\b").containsMatchIn(folderName)
        val hasYear = Regex("\\b(19|20)\\d{2}\\b").containsMatchIn(folderName)
        val mode = when {
            explicitTv -> "tv"
            explicitMovie || (hasYear && inheritedMode != "tv") -> "movie"
            else -> inheritedMode
        }

        if (depth > 0 && (hasSeasonFolders || hasEpisodeFiles || (videoFiles.isNotEmpty() && mode == "tv"))) {
            processSeriesFolder(folderName, url, tvCategory)
            return
        }

        if (depth > 0 && videoFiles.isNotEmpty() && mode == "movie") {
            val isYearFolder = folderName.matches(Regex("^\\(?((19|20)\\d{2})\\)?$"))
            if (isYearFolder) {
                processMovieFiles(videoFiles, movieCategory)
            } else {
                val parsed = PotFlixScraper.parseMovieName(folderName, url, true)
                processMovieFolders(
                    listOf(parsed),
                    movieCategory,
                    parsed.year?.toString().orEmpty(),
                    scraper
                )
            }
            return
        }

        if (videoFiles.isNotEmpty() && mode == null) {
            if (hasEpisodeFiles) processSeriesFolder(folderName, url, tvCategory)
            else processMovieFiles(videoFiles, movieCategory)
        }

        if (depth == 8) return
        coroutineScope {
            directories.take(200).map { child ->
                async(Dispatchers.IO) {
                    val childName = child.name
                    val childMode = when {
                        Regex("(?i)(tv\\s*series|web\\s*series|\\bseries\\b|season|\\bnatok\\b|\\bserial\\b|\\bdrama\\b)")
                            .containsMatchIn(childName) -> "tv"
                        Regex("(?i)\\b(movie|movies|film|films|cinema)\\b").containsMatchIn(childName) -> "movie"
                        Regex("\\b(19|20)\\d{2}\\b").containsMatchIn(childName) && mode != "tv" -> "movie"
                        else -> mode
                    }
                    crawlMixedSource(
                        child.url,
                        movieCategory,
                        tvCategory,
                        depth + 1,
                        scraper,
                        childName,
                        childMode
                    )
                }
            }.awaitAll()
        }
    }

    private fun getPreCrawledData(categoryName: String): List<PreCrawledMovie>? {
        val server = serverPreferences.activeServer.value
        if (server.type == com.potflix.data.local.preferences.ServerType.BDIX) return null
        val serverFolder = if (server.type == com.potflix.data.local.preferences.ServerType.ALIST) "nagordola" else "dhakaflix"
        val fileName = "${categoryName.replace(" ", "_").replace("-", "_").lowercase()}.json"
        return try {
            val inputStream = applicationContext.assets.open("database/$serverFolder/$fileName")
            val reader = java.io.InputStreamReader(inputStream, Charsets.UTF_8)
            val type = object : TypeToken<List<PreCrawledMovie>>() {}.type
            val result: List<PreCrawledMovie> = Gson().fromJson(reader, type)
            reader.close()
            result
        } catch (e: Exception) {
            Log.e("SyncWorker", "Failed to load pre-crawled data for $fileName", e)
            null
        }
    }

    private suspend fun syncMovies(categoryName: String, baseUrl: String, yearsToSync: List<String>, basePct: Float = 0f, maxPct: Float = 100f, isFullSync: Boolean = false) {
        val preCrawled = getPreCrawledData(categoryName)
        if (preCrawled != null && preCrawled.isNotEmpty()) {
            Log.d("SyncWorker", "Using pre-crawled database for $categoryName")
            setProgress(workDataOf("progress_msg" to "Importing $categoryName...", "progress_pct" to basePct))
            
            val toProcess = if (isFullSync) preCrawled else preCrawled.take(30)
            val pctPerMovie = (maxPct - basePct) / Math.max(1, toProcess.size)
            
            for ((index, item) in toProcess.withIndex()) {
                val existing = movieDao.getMovieIdByTitleAndYear(item.title, item.year ?: "")
                if (existing == null) {
                    val movieId = movieDao.insertMovie(
                        com.potflix.data.local.entity.MovieEntity(
                            title = item.title,
                            year = item.year ?: "",
                            posterUrl = item.posterUrl,
                            category = item.category,
                            region = null,
                            tmdbId = item.tmdbId,
                            overview = item.overview,
                            rating = item.rating?.takeIf { it > 0.0 },
                            isImdbTop250 = item.category == "IMDB Top 250"
                        )
                    )
                    if (movieId > 0) {
                        if (item.videos.isNotEmpty()) {
                            for (v in item.videos) {
                                movieDao.insertVideo(
                                    com.potflix.data.local.entity.VideoEntity(
                                        movieId = movieId,
                                        quality = v.quality,
                                        url = v.url,
                                        fileName = v.name
                                    )
                                )
                            }
                        }
                    }
                }
                if (index % 10 == 0) {
                    setProgress(workDataOf("progress_msg" to "Importing $categoryName...", "progress_pct" to (basePct + (index * pctPerMovie))))
                }
            }
            return
        }

        val scraper = if (serverPreferences.activeServer.value.type == com.potflix.data.local.preferences.ServerType.ALIST) aListScraper else PotFlixScraper
        
        setProgress(workDataOf("progress_msg" to "Fetching $categoryName directory...", "progress_pct" to basePct))
        val rootEntries = scraper.scrapeDirectory(baseUrl)
        
        val pctPerYear = (maxPct - basePct) / Math.max(1, yearsToSync.size)
        
        // 1. Check if we have year folders like "(2024)"
        val yearFoldersFound = rootEntries.filter { it.isDirectory && yearsToSync.any { year -> it.name.contains("($year)") } }
        
        if (yearFoldersFound.isNotEmpty()) {
            for ((index, year) in yearsToSync.withIndex()) {
                val currentBasePct = basePct + (index * pctPerYear)
                setProgress(workDataOf("progress_msg" to "Syncing $categoryName ($year)...", "progress_pct" to currentBasePct))
                
                val yearFolder = rootEntries.find { it.isDirectory && it.name.contains("($year)") }
                if (yearFolder != null) {
                    val movieFolders = scraper.scrapeDirectory(yearFolder.url)
                    val liveCount = movieFolders.size
                    val dbCount = movieDao.getCountForCategoryAndYear(categoryName, year)
                    if (liveCount > 0 && liveCount <= dbCount) {
                        Log.d("SyncWorker", "$categoryName ($year) is up to date (Live: $liveCount, DB: $dbCount). Skipping.")
                        continue
                    }
                    Log.d("SyncWorker", "Syncing $categoryName for year $year")
                    processMovieFolders(if (isFullSync) movieFolders else movieFolders.take(30), categoryName, year, scraper)
                }
            }
        } else {
            // No year folders found, assume movies are directly in the root directory (CDN Structure)
            val liveCount = rootEntries.size
            val dbCount = movieDao.getCountForCategory(categoryName)
            if (liveCount > 0 && liveCount <= dbCount) {
                Log.d("SyncWorker", "$categoryName is up to date (Live: $liveCount, DB: $dbCount). Skipping.")
                return
            }
            
            Log.d("SyncWorker", "No year folders found, syncing $categoryName directly...")
            setProgress(workDataOf("progress_msg" to "Syncing $categoryName...", "progress_pct" to basePct))
            
            // Critical Fix: Filter movies by year to avoid infinite sync times!
            val recentMovies = rootEntries.filter { it.year?.toString() in yearsToSync }
            val moviesToSync = if (isFullSync) {
                if (recentMovies.isNotEmpty()) recentMovies else rootEntries
            } else {
                if (recentMovies.isNotEmpty()) recentMovies.take(30) else rootEntries.take(30)
            }
            
            Log.d("SyncWorker", "Found ${moviesToSync.size} movies for $categoryName")
            processMovieFolders(moviesToSync, categoryName, "", scraper)
        }
    }

    private suspend fun processMovieFiles(
        files: List<com.potflix.data.remote.ScrapedEntry>,
        categoryName: String
    ) {
        for (file in files) {
            val parsed = PotFlixScraper.parseMovieName(file.name, file.url, false)
            val title = parsed.title?.takeIf { it.isNotBlank() } ?: file.name.substringBeforeLast(".").trim()
            val year = parsed.year?.toString()
                ?: Regex("\\b(19|20)\\d{2}\\b").find(file.name)?.value
                ?: ""
            if (title.isBlank()) continue
            try {
                val existingBeforeLock = movieDao.getMovieIdByTitleAndYear(title, year)
                val tmdbMatch = if (existingBeforeLock == null) {
                    try { api.searchMovie(title, year).results.firstOrNull() }
                    catch (e: Exception) { null }
                } else null
                catalogMutex.withLock {
                    var movieId = movieDao.getMovieIdByTitleAndYear(title, year)
                    if (movieId == null) {
                        val insertedId = movieDao.insertMovie(
                            com.potflix.data.local.entity.MovieEntity(
                                title = title,
                                year = year,
                                posterUrl = tmdbMatch?.posterPath?.let { "https://image.tmdb.org/t/p/w342$it" },
                                category = categoryName,
                                region = null,
                                tmdbId = tmdbMatch?.id?.toLong(),
                                overview = tmdbMatch?.overview,
                                rating = tmdbMatch?.voteAverage
                            )
                        )
                        movieId = if (insertedId > 0) insertedId else movieDao.getMovieIdByTitleAndYear(title, year)
                    }
                    if (movieId != null && movieId > 0 &&
                        file.url !in movieDao.getVideoUrlsForMovie(movieId).filterNotNull()
                    ) {
                        movieDao.insertVideo(
                            com.potflix.data.local.entity.VideoEntity(
                                movieId = movieId,
                                quality = parsed.quality ?: "720p",
                                url = file.url,
                                fileName = file.name
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w("SyncWorker", "Failed to index direct media file ${file.url}", e)
            }
        }
    }

    private suspend fun processMovieFolders(
        folders: List<com.potflix.data.remote.ScrapedEntry>,
        categoryName: String,
        defaultYear: String,
        scraper: com.potflix.data.remote.DirectoryScraper
    ) {
        for (mf in folders.filter { it.isDirectory }) {
            val parsedTitle = (mf.title ?: mf.name).substringBeforeLast(" (").trim()
                .ifBlank { mf.title ?: mf.name }
            val parsedYear = mf.year?.toString()
                ?: Regex("\\b(19|20)\\d{2}\\b").find(mf.name)?.value
                ?: defaultYear
            if (parsedTitle.isBlank() || parsedTitle.matches(Regex("(19|20)\\d{2}"))) continue

            try {
                suspend fun collectMedia(folderUrl: String, depth: Int): List<com.potflix.data.remote.ScrapedEntry> {
                    val entries = scraper.scrapeDirectory(folderUrl)
                    val videos = entries.filter { it.isVideo }
                    if (depth >= 6) return videos
                    val nested = mutableListOf<com.potflix.data.remote.ScrapedEntry>()
                    for (child in entries.filter { it.isDirectory }) {
                        nested.addAll(collectMedia(child.url, depth + 1))
                    }
                    return (videos + nested).distinctBy { it.url }
                }

                val contents = scraper.scrapeDirectory(mf.url)
                val nestedVideos = mutableListOf<com.potflix.data.remote.ScrapedEntry>()
                for (child in contents.filter { it.isDirectory }) {
                    nestedVideos.addAll(collectMedia(child.url, 1))
                }
                val allVideos = (contents.filter { it.isVideo } + nestedVideos).distinctBy { it.url }
                if (allVideos.isEmpty()) continue

                val existingBeforeLock = movieDao.getMovieIdByTitleAndYear(parsedTitle, parsedYear)
                val tmdbMatch = if (existingBeforeLock == null) {
                    try {
                        api.searchMovie(parsedTitle, parsedYear).results.firstOrNull()
                    } catch (e: Exception) {
                        Log.w("SyncWorker", "TMDB lookup failed for $parsedTitle", e)
                        null
                    }
                } else null

                catalogMutex.withLock {
                    var movieId = movieDao.getMovieIdByTitleAndYear(parsedTitle, parsedYear)
                    if (movieId == null) {
                        val insertedId = movieDao.insertMovie(
                            com.potflix.data.local.entity.MovieEntity(
                                title = parsedTitle,
                                year = parsedYear,
                                posterUrl = contents.find { it.isImage }?.url
                                    ?: tmdbMatch?.posterPath?.let { "https://image.tmdb.org/t/p/w342$it" },
                                category = categoryName,
                                region = null,
                                tmdbId = tmdbMatch?.id?.toLong(),
                                overview = tmdbMatch?.overview,
                                rating = tmdbMatch?.voteAverage,
                                isImdbTop250 = false
                            )
                        )
                        movieId = if (insertedId > 0) insertedId
                            else movieDao.getMovieIdByTitleAndYear(parsedTitle, parsedYear)
                    }

                    if (movieId != null && movieId > 0) {
                        val knownUrls = movieDao.getVideoUrlsForMovie(movieId).filterNotNull().toMutableSet()
                        for (video in allVideos) {
                            if (knownUrls.add(video.url)) {
                                movieDao.insertVideo(
                                    com.potflix.data.local.entity.VideoEntity(
                                        movieId = movieId,
                                        quality = video.quality ?: mf.quality ?: "720p",
                                        url = video.url,
                                        fileName = video.name
                                    )
                                )
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("SyncWorker", "Failed to process movie ${mf.url}", e)
            }
        }
    }

    private suspend fun syncTvSeries(categoryName: String, baseUrl: String) {
        val preCrawled = getPreCrawledData(categoryName)
        if (preCrawled != null && preCrawled.isNotEmpty()) {
            Log.d("SyncWorker", "Using pre-crawled database for TV Series: $categoryName")
            setProgress(workDataOf("progress_msg" to "Importing $categoryName...", "progress_pct" to 90f))
            
            for (item in preCrawled) {
                val existingSearch = movieDao.searchMovies(item.title)
                val exists = existingSearch.any { it.movie.category == categoryName && it.movie.title.equals(item.title, ignoreCase = true) }
                
                if (!exists) {
                    val movieId = movieDao.insertMovie(
                        com.potflix.data.local.entity.MovieEntity(
                            title = item.title,
                            year = item.year ?: "",
                            posterUrl = item.posterUrl,
                            category = item.category,
                            region = "English", // Defaulting to English as fallback
                            tmdbId = item.tmdbId,
                            overview = item.overview,
                            rating = item.rating?.takeIf { it > 0.0 }
                        )
                    )
                    if (movieId > 0) {
                        for (v in item.videos) {
                            movieDao.insertVideo(
                                com.potflix.data.local.entity.VideoEntity(
                                    movieId = movieId,
                                    quality = v.quality,
                                    url = v.url,
                                    fileName = v.name
                                )
                            )
                        }
                    }
                }
            }
            return
        }

        val scraper = if (serverPreferences.activeServer.value.type == com.potflix.data.local.preferences.ServerType.ALIST) aListScraper else PotFlixScraper
        
        // Root level delta check
        val rootEntries = scraper.scrapeDirectory(baseUrl)
        val liveCount = rootEntries.size
        val dbCount = movieDao.getCountForCategory(categoryName)
        if (liveCount > 0 && liveCount <= dbCount) {
            Log.d("SyncWorker", "TV Series ($categoryName) is up to date (Live: $liveCount, DB: $dbCount). Skipping.")
            return
        }

        // Recursively find series folders up to depth 2
        suspend fun crawl(entries: List<com.potflix.data.remote.ScrapedEntry>, depth: Int, parentFolderName: String = "") {
            if (depth > 2) return
            setProgress(workDataOf("progress_msg" to "Syncing TV Series...", "progress_pct" to 90f))
            for (folder in entries.filter { it.isDirectory }) {
                // If it looks like a series folder (has year or specific name structure)
                // Or if it's a structural folder like "A-L"
                val isSeasonFolder = folder.name.contains("Season", ignoreCase = true)
                val hasYear = folder.name.matches(Regex(".*\\((19|20)\\d{2}.*\\).*"))
                val hasTvSeriesKeyword = folder.name.contains("TV Series", ignoreCase = true)
                
                if (isSeasonFolder || hasTvSeriesKeyword || hasYear) {
                    // If it's just "Season 1", the title should be its parent folder's name (e.g. "13 Reasons Why")
                    val seriesTitle = if (isSeasonFolder) {
                        parentFolderName.takeIf { it.isNotEmpty() } ?: folder.name
                    } else {
                        folder.name
                    }
                    processSeriesFolder(seriesTitle, folder.url, categoryName)
                } else {
                    crawl(scraper.scrapeDirectory(folder.url), depth + 1, parentFolderName = folder.name)
                }
            }
        }
        crawl(rootEntries, 0)
    }

    private suspend fun processSeriesFolder(seriesTitleRaw: String, folderUrl: String, categoryName: String) {
        val title = seriesTitleRaw.substringBefore("(").trim().ifBlank { seriesTitleRaw }
        val seriesYear = Regex("\\b(19|20)\\d{2}\\b").find(seriesTitleRaw)?.value ?: ""
        if (title.isBlank()) return
        try {
            val existingBeforeLock = movieDao.getMovieIdByTitleAndYear(title, seriesYear)
            val tmdbMatch = if (existingBeforeLock == null) {
                try {
                    api.searchTv(title, null).results.firstOrNull()
                } catch (e: Exception) {
                    Log.w("SyncWorker", "TV metadata lookup failed for $title", e)
                    null
                }
            } else null

            catalogMutex.withLock {
                var movieId = movieDao.getMovieIdByTitleAndYear(title, seriesYear)
                if (movieId == null) {
                    val insertedId = movieDao.insertMovie(
                        com.potflix.data.local.entity.MovieEntity(
                            title = title,
                            year = seriesYear,
                            posterUrl = tmdbMatch?.posterPath?.let { "https://image.tmdb.org/t/p/w342$it" },
                            category = categoryName,
                            region = "English",
                            tmdbId = tmdbMatch?.id?.toLong(),
                            overview = tmdbMatch?.overview,
                            rating = tmdbMatch?.voteAverage
                        )
                    )
                    movieId = if (insertedId > 0) insertedId
                        else movieDao.getMovieIdByTitleAndYear(title, seriesYear)
                }
                if (movieId != null && movieId > 0) {
                    val knownUrls = movieDao.getVideoUrlsForMovie(movieId).filterNotNull().toSet()
                    if (folderUrl !in knownUrls) {
                        movieDao.insertVideo(
                            com.potflix.data.local.entity.VideoEntity(
                                movieId = movieId,
                                quality = "Tv & Web Series",
                                url = folderUrl,
                                fileName = title
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("SyncWorker", "Failed to process series $title", e)
        }
    }
}
