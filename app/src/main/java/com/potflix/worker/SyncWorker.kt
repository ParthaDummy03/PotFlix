package com.potflix.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.potflix.data.local.dao.MovieDao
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
import com.potflix.util.DirectoryUrlNormalizer


private data class TvScanNode(
    val url: String,
    val folderName: String,
    val depth: Int,
    var emptyAttempts: Int = 0
)

private data class TvScanCheckpoint(
    val rootUrl: String,
    val pending: MutableList<TvScanNode>,
    val visited: MutableSet<String>
)

@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val movieDao: MovieDao,
    private val serverPreferences: com.potflix.data.local.preferences.ServerPreferences,
    private val aListScraper: com.potflix.data.remote.AListScraper
) : CoroutineWorker(context, workerParams) {

    private val catalogMutex = Mutex()
    private val visitedMovieDirectories = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val visitedTvDirectories = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val sourceDirectoryCounts = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
    private val directorySemaphore = Semaphore(8)
    private val tvHostGates = java.util.concurrent.ConcurrentHashMap<String, Semaphore>()
    private val tvDirectoryCache = java.util.concurrent.ConcurrentHashMap<String, List<com.potflix.data.remote.ScrapedEntry>>()
    private val tvDirectoryLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    private val movieFolderSemaphore = Semaphore(4)

    private fun tvHostGate(url: String): Semaphore {
        val host = runCatching { java.net.URL(url).host.lowercase() }.getOrDefault("")
        return tvHostGates.computeIfAbsent(host) { Semaphore(4) }
    }

    private suspend fun scrapeTvDirectory(
        scraper: com.potflix.data.remote.DirectoryScraper,
        url: String,
        sourceKey: String
    ): List<com.potflix.data.remote.ScrapedEntry> {
        val cacheKey = DirectoryUrlNormalizer.key(url)
        tvDirectoryCache[cacheKey]?.let {
            Log.d("SyncWorker", "TV_DIR_CACHE_HIT source=$sourceKey url=$url")
            return it
        }
        return tvDirectoryLocks.computeIfAbsent(cacheKey) { Mutex() }.withLock {
            tvDirectoryCache[cacheKey]?.let {
                Log.d("SyncWorker", "TV_DIR_CACHE_HIT source=$sourceKey url=$url")
                return@withLock it
            }
            val backoffMs = longArrayOf(0L, 700L, 2000L)
            var lastFailure: Exception? = null
            for (index in backoffMs.indices) {
                if (backoffMs[index] > 0L) kotlinx.coroutines.delay(backoffMs[index])
                val startedAt = System.nanoTime()
                try {
                    val entries = tvHostGate(url).withPermit {
                        directorySemaphore.withPermit { scraper.scrapeDirectory(url) }
                    }
                    val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
                    // An empty directory is a valid response; cache it, but never cache a failed request.
                    tvDirectoryCache[cacheKey] = entries
                    if (index > 0) {
                        Log.i("SyncWorker", "TV_DIR_RECOVERED source=$sourceKey attempt=${index + 1} entries=${entries.size} elapsedMs=$elapsedMs url=$url")
                    }
                    return@withLock entries
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastFailure = e
                    val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
                    Log.w("SyncWorker", "TV_DIR_RETRY source=$sourceKey attempt=${index + 1}/${backoffMs.size} elapsedMs=$elapsedMs url=$url", e)
                }
            }
            Log.e("SyncWorker", "TV_DIR_FAILED source=$sourceKey attempts=${backoffMs.size} url=$url", lastFailure)
            throw lastFailure ?: IllegalStateException("TV directory scan failed: $url")
        }
    }

    private val maxDirectoriesPerSource = 900
    private val sourceMovieCounts = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val folderUrl = inputData.getString("folderUrl")
            val categoryName = inputData.getString("categoryName")
            val isTvSeries = inputData.getBoolean("isTvSeries", false)
            val isFullSync = inputData.getBoolean("isFullSync", false)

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

                // Keep the WorkManager run incomplete when any TV root still has pending work.
                if (!syncAllConfiguredSources()) {
                    setProgress(workDataOf("progress_msg" to "TV scan incomplete; retry scheduled", "progress_pct" to 99f))
                    return@withContext Result.retry()
                }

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

    private suspend fun syncAllConfiguredSources(): Boolean {
        data class SourceRoot(
            val label: String,
            val url: String,
            val category: String = label,
            val tv: Boolean = false,
            val deepTraversal: Boolean = false
        )
        visitedMovieDirectories.clear()
        visitedTvDirectories.clear()
        tvDirectoryCache.clear()
        tvDirectoryLocks.clear()
        sourceDirectoryCounts.clear()
        sourceMovieCounts.clear()

        val movieRoots = listOf(
            SourceRoot("CTG English", "https://ftp.ctgfun.com/English/", "English Movies"),
            SourceRoot("CTG Hindi", "https://ftp.ctgfun.com/Indian/Hindi%20Movies/", "Hindi Movies"),
            SourceRoot("CTG South Indian", "https://ftp.ctgfun.com/Indian/South%20Indian%20Movies/", "South Indian Movies"),
            SourceRoot("CTG 4K Movies Collection", "https://movie.ctgfun.com/disk5/4K%20Movies%20Collection/", "4K Movies", deepTraversal = true),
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
                    deepTraversal = disk == 2 || disk == 3 || disk == 4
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
            SourceRoot("TV Series - Plus English", "https://fs.plus.net.bd/TV-Series/English/", "TV Series - English", true),
            SourceRoot("TV Series - Plus Foreign", "https://fs.plus.net.bd/TV-Series/Foreign/", "TV Series - Foreign", true),
            SourceRoot("TV Series - Plus Indian Web Shows", "https://fs.plus.net.bd/TV-Series/Indian-Web-Shows/", "TV Series - Indian Web Shows", true),
            SourceRoot("TV Series - Plus Japanese Anime Animated", "https://fs.plus.net.bd/TV-Series/Japanese-Anime-Animated/", "TV Series - Japanese Anime Animated", true),
            SourceRoot("TV Series - Plus Korean", "https://fs.plus.net.bd/TV-Series/Korean/", "TV Series - Korean", true),
            SourceRoot("TV Series - Plus Pakistani", "https://fs.plus.net.bd/TV-Series/Pakistani-TV-Series/", "TV Series - Pakistani", true),
            SourceRoot("TV Series - Plus Documentary Films", "https://fs.plus.net.bd/Video%20%26%20Documentary/Documentary-Films/", "TV Series - Documentary Films", true),
            SourceRoot("TV Series - Plus Documentary Series", "https://fs.plus.net.bd/Video%20%26%20Documentary/Documentary-Series/", "TV Series - Documentary Series", true),
            SourceRoot("TV Series - CTG Disk 6 Part Three", "https://movie.ctgfun.com/disk6/TV%20Series%20Part%20Three/", "TV Series - CTG Disk 6", true),
            SourceRoot("TV Series - CTG Disk 8 Part Two", "https://movie.ctgfun.com/disk8/TV%20SERIES%20-%20PART%20TWO/", "TV Series - CTG Disk 8", true),
            SourceRoot("TV Series - CTG Disk 9", "https://movie.ctgfun.com/disk9/TV%20SERIES/", "TV Series - CTG Disk 9", true),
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
        val tvScansComplete = java.util.concurrent.atomic.AtomicBoolean(true)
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
                        val sourceStartedAt = System.nanoTime()
                        val directoriesBefore = sourceDirectoryCounts[root.label]?.get() ?: 0
                        val moviesBefore = sourceMovieCounts[root.label]?.get() ?: 0
                        Log.i("SyncWorker", "SOURCE_START label=${root.label} url=${root.url}")
                        try {
                            val timeoutMs = if (root.deepTraversal) 360_000L else 180_000L
                            val scanResult = withTimeoutOrNull(timeoutMs) {
                                if (root.tv) {
                                    crawlTvSource(root.url, root.category, 0, scraper, sourceKey = root.label)
                                } else {
                                    crawlMovieSource(root.url, root.category, 0, scraper, sourceKey = root.label, deepTraversal = root.deepTraversal)
                                    true
                                }
                            }
                            val elapsedMs = (System.nanoTime() - sourceStartedAt) / 1_000_000L
                            val directories = (sourceDirectoryCounts[root.label]?.get() ?: 0) - directoriesBefore
                            val movies = (sourceMovieCounts[root.label]?.get() ?: 0) - moviesBefore
                            if (root.tv && scanResult != true) tvScansComplete.set(false)
                            when (scanResult) {
                                null -> Log.w("SyncWorker", "SOURCE_TIMEOUT label=${root.label} elapsedMs=$elapsedMs timeoutMs=$timeoutMs directories=$directories indexedMovies=$movies")
                                false -> Log.i("SyncWorker", "SOURCE_PAUSED label=${root.label} elapsedMs=$elapsedMs directories=$directories indexedMovies=$movies reason=CHECKPOINT_PENDING")
                                true -> Log.i("SyncWorker", "SOURCE_FINISH label=${root.label} elapsedMs=$elapsedMs directories=$directories indexedMovies=$movies")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (root.tv) tvScansComplete.set(false)
                            val elapsedMs = (System.nanoTime() - sourceStartedAt) / 1_000_000L
                            Log.w("SyncWorker", "SOURCE_FAILED label=${root.label} elapsedMs=$elapsedMs reason=${e.javaClass.simpleName}: ${e.message}", e)
                        } finally {
                            val done = completed.incrementAndGet()
                            setProgress(workDataOf("progress_msg" to "Scanned $done of $total sources", "progress_pct" to (done * 100f / total)))
                        }
                    }
                }
            }.awaitAll()
        }
        return tvScansComplete.get()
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
        val normalizedUrl = DirectoryUrlNormalizer.key(url)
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
                val yearKey = DirectoryUrlNormalizer.key(year.url)
                if (!visitedMovieDirectories.add(yearKey)) continue
                val yearCount = sourceDirectoryCounts.computeIfAbsent(sourceKey) {
                    java.util.concurrent.atomic.AtomicInteger()
                }.incrementAndGet()
                if (yearCount > directoryLimit) continue
                val yearEntries = directorySemaphore.withPermit { scraper.scrapeDirectory(year.url) }
                val movieDirectories = yearEntries.filter {
                    it.isDirectory &&
                        !Regex("(?i)(tv\\s*series|web\\s*series|\\bseries\\b|season\\s*\\d|\\bnatok\\b|\\bserial\\b)")
                            .containsMatchIn(it.name) &&
                        !isStructuralMovieFolder(it.name) &&
                        !com.potflix.util.MediaFileRules.isIgnoredDirectory(it.name)
                }
                processMovieFolders(movieDirectories, resolvedCategory, year.name.filter(Char::isDigit), scraper, sourceKey)
                processMovieFiles(
                    yearEntries.filter { it.isVideo && !Regex("(?i)S\\d{1,2}E\\d{1,2}|Episode\\s*\\d+").containsMatchIn(it.name) },
                    resolvedCategory,
                    sourceKey
                )

                // Year directories can contain nested genre/language/letter folders.
                // Continue traversing those folders instead of stopping at the year level.
                val nestedStructuralFolders = yearEntries.filter { entry ->
                    entry.isDirectory &&
                        entry !in movieDirectories &&
                        !Regex("(?i)(tv\\s*series|web\\s*series|\\bseries\\b|season\\s*\\d|\\bnatok\\b|\\bserial\\b)")
                            .containsMatchIn(entry.name) &&
                        !com.potflix.util.MediaFileRules.isIgnoredDirectory(entry.name)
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
                !com.potflix.util.MediaFileRules.isIgnoredDirectory(entry.name) &&
                (
                    Regex(".*\\((19|20)\\d{2}\\).*").matches(entry.name) ||
                    Regex(".*\\b(19|20)\\d{2}\\b.*").matches(entry.name)
                )
        }
        if (movieFolders.isNotEmpty()) {
            processMovieFolders(movieFolders, resolvedCategory, "", scraper, sourceKey)
        }
        processMovieFiles(entries.filter { it.isVideo }, resolvedCategory, sourceKey)

        val seriesFolders = entries.filter { entry ->
            entry.isDirectory && !com.potflix.util.MediaFileRules.isIgnoredDirectory(entry.name) &&
                Regex("(?i)(tv\\s*series|web\\s*series|\\bseries\\b|season\\s*\\d|\\bnatok\\b|\\bserial\\b)")
                .containsMatchIn(entry.name)
        }
        val structuralFolders = entries.filter { entry ->
            entry.isDirectory &&
                entry !in movieFolders &&
                entry !in yearFolder &&
                entry !in seriesFolders &&
                !com.potflix.util.MediaFileRules.isIgnoredDirectory(entry.name)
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

    private suspend fun crawlTvSource(
        url: String,
        category: String,
        depth: Int,
        scraper: com.potflix.data.remote.DirectoryScraper,
        folderName: String = url.trimEnd('/').substringAfterLast('/').ifBlank { category },
        sourceKey: String = category
    ): Boolean {
        val checkpointId = java.security.MessageDigest.getInstance("SHA-256")
            .digest(sourceKey.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val checkpointFile = android.util.AtomicFile(
            java.io.File(applicationContext.filesDir, "tv_scan_$checkpointId.json")
        )
        val checkpointType = object : TypeToken<TvScanCheckpoint>() {}.type
        val checkpoint = runCatching {
            checkpointFile.openRead().bufferedReader(Charsets.UTF_8).use {
                Gson().fromJson<TvScanCheckpoint>(it, checkpointType)
            }
        }.getOrNull()?.takeIf { it.rootUrl == url }
            ?: TvScanCheckpoint(
                rootUrl = url,
                pending = mutableListOf(TvScanNode(url, folderName, depth)),
                visited = mutableSetOf()
            )

        fun saveCheckpoint() {
            if (checkpoint.pending.isEmpty()) {
                checkpointFile.delete()
            } else {
                val stream = checkpointFile.startWrite()
                try {
                    stream.write(Gson().toJson(checkpoint).toByteArray(Charsets.UTF_8))
                    checkpointFile.finishWrite(stream)
                } catch (e: Exception) {
                    checkpointFile.failWrite(stream)
                    throw e
                }
            }
        }

        val maxDepth = 12
        val maxDirectoriesThisRun = maxDirectoriesPerSource
        var processedThisRun = 0

        while (checkpoint.pending.isNotEmpty() && processedThisRun < maxDirectoriesThisRun) {
            val node = checkpoint.pending.first()
            val normalizedKey = "$category|${DirectoryUrlNormalizer.key(node.url)}"
            if (node.depth > maxDepth) {
                Log.w("SyncWorker", "TV_LIMIT_HIT reason=DEPTH_LIMIT depth=${node.depth} path=${node.url}")
                checkpoint.visited.add(normalizedKey)
                checkpoint.pending.removeAt(0)
                saveCheckpoint()
                continue
            }
            if (normalizedKey in checkpoint.visited) {
                checkpoint.pending.removeAt(0)
                saveCheckpoint()
                continue
            }

            val entries = scrapeTvDirectory(scraper, node.url, sourceKey)
            if (entries.isEmpty()) {
                node.emptyAttempts++
                if (node.emptyAttempts < 3) {
                    // Keep uncertain empty responses queued; a later WorkManager run retries them.
                    saveCheckpoint()
                    Log.w(
                        "SyncWorker",
                        "TV_SCAN_PAUSED reason=EMPTY_OR_FAILED source=$sourceKey attempt=${node.emptyAttempts}/3 pending=${checkpoint.pending.size} path=${node.url}"
                    )
                    break
                }
                Log.w("SyncWorker", "TV_DIR_SKIPPED reason=EMPTY_AFTER_RETRIES source=$sourceKey path=${node.url}")
                checkpoint.visited.add(normalizedKey)
                checkpoint.pending.removeAt(0)
                saveCheckpoint()
                processedThisRun++
                continue
            }

            val directories = entries.filter {
                it.isDirectory && !com.potflix.util.MediaFileRules.isIgnoredDirectory(it.name)
            }
            val hasSeasonFolders = directories.any {
                com.potflix.util.MediaFileRules.seasonNumber(it.name) != null
            }
            val hasDirectEpisodes = entries.any { it.isVideo }
            val hasEpisodeLikeFiles = entries.any {
                it.isVideo && com.potflix.util.MediaFileRules.episodeNumber(it.name) != null
            }
            val hasSeasonInsideQualityFolder = directories
                .filter { com.potflix.util.MediaFileRules.isQualityFolder(it.name) }
                .any { qualityFolder ->
                    val qualityEntries = scrapeTvDirectory(scraper, qualityFolder.url, sourceKey)
                    qualityEntries.any { child ->
                        child.isDirectory &&
                            com.potflix.util.MediaFileRules.seasonNumber(child.name) != null
                    } || qualityEntries.any { child ->
                        child.isVideo &&
                            com.potflix.util.MediaFileRules.episodeNumber(child.name) != null
                    }
                }

            val hasYear = Regex("(?i).*\\b(19|20)\\d{2}\\b.*").matches(node.folderName)
            val isWrapper = com.potflix.util.MediaFileRules.isTvWrapperFolder(node.folderName)
            val isShowCandidate = node.depth > 0 && !isWrapper &&
                !com.potflix.util.MediaFileRules.isIgnoredDirectory(node.folderName) &&
                (
                    hasSeasonFolders ||
                        hasEpisodeLikeFiles ||
                        hasSeasonInsideQualityFolder ||
                        (hasDirectEpisodes && !hasYear)
                )

            if (isShowCandidate) {
                processSeriesFolder(node.folderName, node.url, category, sourceKey)
                Log.i(
                    "SyncWorker",
                    "TV_SERIES_DISCOVERED source=$sourceKey title=${node.folderName} seasonsDirect=$hasSeasonFolders qualityWrapped=$hasSeasonInsideQualityFolder directVideos=$hasDirectEpisodes url=${node.url}"
                )
            } else if (node.depth < maxDepth) {
                val queued = checkpoint.pending
                    .drop(1)
                    .map { "$category|${DirectoryUrlNormalizer.key(it.url)}" }
                    .toHashSet()
                for (child in directories) {
                    val childKey = "$category|${DirectoryUrlNormalizer.key(child.url)}"
                    if (childKey !in checkpoint.visited && childKey !in queued) {
                        checkpoint.pending.add(TvScanNode(child.url, child.name, node.depth + 1))
                        queued.add(childKey)
                    }
                }
                if (directories.isNotEmpty()) {
                    Log.d(
                        "SyncWorker",
                        "TV_SCAN_QUEUED source=$sourceKey children=${directories.size} pending=${checkpoint.pending.size} path=${node.url}"
                    )
                }
            } else if (directories.isNotEmpty()) {
                Log.w("SyncWorker", "TV_LIMIT_HIT reason=DEPTH_LIMIT depth=${node.depth} remainingChildren=${directories.size} path=${node.url}")
            }

            checkpoint.visited.add(normalizedKey)
            checkpoint.pending.removeAt(0)
            saveCheckpoint()
            processedThisRun++
            sourceDirectoryCounts.computeIfAbsent(sourceKey) {
                java.util.concurrent.atomic.AtomicInteger()
            }.incrementAndGet()
        }

        if (checkpoint.pending.isNotEmpty()) {
            saveCheckpoint()
            Log.i(
                "SyncWorker",
                "TV_SCAN_PAUSED reason=RUN_BUDGET source=$sourceKey processed=$processedThisRun pending=${checkpoint.pending.size}"
            )
        } else {
            saveCheckpoint()
            Log.i("SyncWorker", "TV_SCAN_COMPLETE source=$sourceKey processed=$processedThisRun")
        }
        return checkpoint.pending.isEmpty()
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
                val movieId = movieDao.getOrInsertMovie(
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
                if (movieId > 0 && item.videos.isNotEmpty()) {
                    movieDao.insertVideosIfAbsent(
                        movieId,
                        item.videos.map { video ->
                            com.potflix.data.local.entity.VideoEntity(
                                movieId = movieId,
                                quality = video.quality,
                                url = video.url,
                                fileName = video.name
                            )
                        }
                    )
                }
                if (index % 10 == 0) {
                    setProgress(workDataOf("progress_msg" to "Importing $categoryName...", "progress_pct" to (basePct + (index * pctPerMovie))))
                }
            }
            return
        }

        val scraper = if (serverPreferences.activeServer.value.type == com.potflix.data.local.preferences.ServerType.ALIST) aListScraper else PotFlixScraper
        
        setProgress(workDataOf("progress_msg" to "Fetching $categoryName directory...", "progress_pct" to basePct))
        val rootEntries = directorySemaphore.withPermit { scraper.scrapeDirectory(baseUrl) }
        
        val pctPerYear = (maxPct - basePct) / Math.max(1, yearsToSync.size)
        
        // 1. Check if we have year folders like "(2024)"
        val yearFoldersFound = rootEntries.filter { it.isDirectory && yearsToSync.any { year -> it.name.contains("($year)") } }
        
        if (yearFoldersFound.isNotEmpty()) {
            for ((index, year) in yearsToSync.withIndex()) {
                val currentBasePct = basePct + (index * pctPerYear)
                setProgress(workDataOf("progress_msg" to "Syncing $categoryName ($year)...", "progress_pct" to currentBasePct))
                
                val yearFolder = rootEntries.find { it.isDirectory && it.name.contains("($year)") }
                if (yearFolder != null) {
                    val movieFolders = directorySemaphore.withPermit { scraper.scrapeDirectory(yearFolder.url) }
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
        categoryName: String,
        sourceKey: String = categoryName
    ) {
        data class ParsedFile(
            val entry: com.potflix.data.remote.ScrapedEntry,
            val parsed: com.potflix.data.remote.ScrapedEntry,
            val title: String,
            val year: String
        )

        val groupedFiles = files.distinctBy { DirectoryUrlNormalizer.key(it.url) }
            .mapNotNull { file ->
                val parsed = PotFlixScraper.parseMovieName(file.name, file.url, false)
                val title = parsed.title?.takeIf { it.isNotBlank() }
                    ?: file.name.substringBeforeLast(".").trim()
                val year = parsed.year?.toString()
                    ?: Regex("\\b(19|20)\\d{2}\\b").find(file.name)?.value
                    ?: ""
                if (title.isBlank()) null else ParsedFile(file, parsed, title, year)
            }
            .groupBy { it.title to it.year }

        for ((identity, movieFiles) in groupedFiles) {
            val title = identity.first
            val year = identity.second
            try {
                val existing = movieDao.getMovieIdByTitleAndYear(title, year)

                catalogMutex.withLock {
                    val movieId = existing ?: movieDao.getOrInsertMovie(
                        com.potflix.data.local.entity.MovieEntity(
                            title = title,
                            year = year,
                            posterUrl = null,
                            category = categoryName,
                            region = null,
                            tmdbId = null,
                            overview = null,
                            rating = null
                        )
                    )
                    if (movieId > 0) {
                        movieDao.insertVideosIfAbsent(
                            movieId,
                            movieFiles.map { candidate ->
                                com.potflix.data.local.entity.VideoEntity(
                                    movieId = movieId,
                                    quality = candidate.parsed.quality ?: "720p",
                                    url = candidate.entry.url,
                                    fileName = candidate.entry.name
                                )
                            }
                        )
                        sourceMovieCounts.computeIfAbsent(sourceKey) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("SyncWorker", "Failed to index direct media files for " + title, e)
            }
        }
    }

    private suspend fun processMovieFolders(
        folders: List<com.potflix.data.remote.ScrapedEntry>,
        categoryName: String,
        defaultYear: String,
        scraper: com.potflix.data.remote.DirectoryScraper,
        sourceKey: String = categoryName
    ) = coroutineScope {
        folders.filter { it.isDirectory }.map { mf ->
            async(Dispatchers.IO) {
                movieFolderSemaphore.withPermit {
                    if (com.potflix.util.MediaFileRules.isIgnoredDirectory(mf.name)) return@withPermit
                    val parsedTitle = (mf.title ?: mf.name).substringBeforeLast(" (").trim()
                        .ifBlank { mf.title ?: mf.name }
                    val parsedYear = mf.year?.toString()
                        ?: Regex("\\b(19|20)\\d{2}\\b").find(mf.name)?.value
                        ?: defaultYear
                    if (parsedTitle.isBlank() || parsedTitle.matches(Regex("(19|20)\\d{2}"))) return@withPermit
                    val folderStartedAt = System.nanoTime()
                    try {
                        val visitedMediaDirectories = HashSet<String>()
                        visitedMediaDirectories.add(DirectoryUrlNormalizer.key(mf.url))
                        suspend fun collectMedia(folderUrl: String, depth: Int): List<com.potflix.data.remote.ScrapedEntry> {
                            if (depth > 6 || !visitedMediaDirectories.add(DirectoryUrlNormalizer.key(folderUrl))) return emptyList()
                            val entries = directorySemaphore.withPermit { scraper.scrapeDirectory(folderUrl) }
                            val videos = entries.filter { it.isVideo }
                            if (depth >= 6) return videos
                            val nested = mutableListOf<com.potflix.data.remote.ScrapedEntry>()
                            for (child in entries.filter { it.isDirectory && !com.potflix.util.MediaFileRules.isIgnoredDirectory(it.name) }) nested.addAll(collectMedia(child.url, depth + 1))
                            return (videos + nested).distinctBy { it.url }
                        }
                        val contents = directorySemaphore.withPermit { scraper.scrapeDirectory(mf.url) }
                        val nestedVideos = mutableListOf<com.potflix.data.remote.ScrapedEntry>()
                        for (child in contents.filter { it.isDirectory }) nestedVideos.addAll(collectMedia(child.url, 1))
                        val allVideos = (contents.filter { it.isVideo } + nestedVideos).distinctBy { it.url }
                        if (allVideos.isEmpty()) return@withPermit
                        // Index local catalog first. TMDB metadata is loaded lazily by movie details.
                        val existing = movieDao.getMovieIdByTitleAndYear(parsedTitle, parsedYear)
                        catalogMutex.withLock {
                            val movieId = existing ?: movieDao.getOrInsertMovie(
                                com.potflix.data.local.entity.MovieEntity(
                                    title = parsedTitle, year = parsedYear,
                                    posterUrl = contents.find { it.isImage }?.url,
                                    category = categoryName, region = null,
                                    tmdbId = null, overview = null, rating = null,
                                    isImdbTop250 = false
                                )
                            )
                            if (movieId > 0) {
                                movieDao.insertVideosIfAbsent(movieId, allVideos.map { video ->
                                    com.potflix.data.local.entity.VideoEntity(
                                        movieId = movieId,
                                        quality = video.quality ?: mf.quality ?: "720p",
                                        url = video.url, fileName = video.name
                                    )
                                })
                                sourceMovieCounts.computeIfAbsent(sourceKey) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
                            }
                        }
                        val elapsedMs = (System.nanoTime() - folderStartedAt) / 1_000_000L
                        Log.v("SyncWorker", "MOVIE_FOLDER_INDEXED source=${sourceKey} title=${parsedTitle} year=${parsedYear} videos=${allVideos.size} elapsedMs=${elapsedMs}")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e("SyncWorker", "Failed to process movie source=${sourceKey} folder=${mf.url}", e)
                    }
                }
            }
        }.awaitAll()
    }

    private suspend fun syncTvSeries(categoryName: String, baseUrl: String) {
        val preCrawled = getPreCrawledData(categoryName)
        if (preCrawled != null && preCrawled.isNotEmpty()) {
            Log.d("SyncWorker", "Using pre-crawled database for TV Series: $categoryName")
            setProgress(workDataOf("progress_msg" to "Importing $categoryName...", "progress_pct" to 90f))

            for (item in preCrawled) {
                val movieId = movieDao.getOrInsertMovie(
                    com.potflix.data.local.entity.MovieEntity(
                        title = item.title,
                        year = item.year ?: "",
                        posterUrl = item.posterUrl,
                        category = item.category,
                        region = "English",
                        tmdbId = item.tmdbId,
                        overview = item.overview,
                        rating = item.rating?.takeIf { it > 0.0 }
                    )
                )
                if (movieId > 0 && item.videos.isNotEmpty()) {
                    movieDao.insertVideosIfAbsent(
                        movieId,
                        item.videos.map { video ->
                            com.potflix.data.local.entity.VideoEntity(
                                movieId = movieId,
                                quality = video.quality,
                                url = video.url,
                                fileName = video.name
                            )
                        }
                    )
                }
            }
            return
        }

        val scraper = if (serverPreferences.activeServer.value.type == com.potflix.data.local.preferences.ServerType.ALIST) aListScraper else PotFlixScraper
        
        // Use the same deep, season-aware traversal as automatic TV catalog sync.
        visitedTvDirectories.clear()
        crawlTvSource(baseUrl, categoryName, 0, scraper, sourceKey = categoryName)
    }

    private suspend fun processSeriesFolder(seriesTitleRaw: String, folderUrl: String, categoryName: String, sourceKey: String = categoryName) {
        val title = seriesTitleRaw.substringBefore("(").trim().ifBlank { seriesTitleRaw }
        val seriesYear = Regex("\\b(19|20)\\d{2}\\b").find(seriesTitleRaw)?.value ?: ""
        if (title.isBlank()) return
        try {
            val existing = movieDao.getMovieIdByTitleAndYear(title, seriesYear)
            catalogMutex.withLock {
                val movieId = existing ?: movieDao.getOrInsertMovie(
                    com.potflix.data.local.entity.MovieEntity(
                        title = title,
                        year = seriesYear,
                        posterUrl = null,
                        category = categoryName,
                        region = "English",
                        tmdbId = null,
                        overview = null,
                        rating = null
                    )
                )
                if (movieId > 0) {
                    movieDao.insertVideosIfAbsent(
                        movieId,
                        listOf(
                            com.potflix.data.local.entity.VideoEntity(
                                movieId = movieId,
                                quality = "Tv & Web Series",
                                url = folderUrl,
                                fileName = title
                            )
                        )
                    )
                    sourceMovieCounts.computeIfAbsent(sourceKey) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("SyncWorker", "Failed to process series " + title, e)
        }
    }
}
