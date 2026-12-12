package com.potflix.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class BdixEndpoint(
    val name: String,
    val url: String,
    val source: String,
    val latencyMs: Long? = null,
    val isReachable: Boolean = false,
    val hasMediaContent: Boolean = false,
    val contentStatus: String = "Not checked",
    val priority: Int = 99
)

@Singleton
class BdixServerManager @Inject constructor() {
    private val sourceClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val client = OkHttpClient.Builder()
        .connectTimeout(1800, TimeUnit.MILLISECONDS)
        .readTimeout(2500, TimeUnit.MILLISECONDS)
        .callTimeout(3500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    suspend fun scanAll(onProgress: (List<BdixEndpoint>, Int) -> Unit = { _, _ -> }): List<BdixEndpoint> =
        withContext(Dispatchers.IO) {
            val listRequest = Request.Builder()
                .url("$RAW_BASE/server_list.json")
                .header("User-Agent", "PotFlix-Android")
                .build()

            val sourceFiles = sourceClient.newCall(listRequest).execute().use { response ->
                if (!response.isSuccessful) error("BDIX source list returned HTTP ${response.code}")
                val array = JSONArray(response.body?.string().orEmpty())
                (0 until array.length()).map { array.getJSONObject(it).getString("url").trim() }.distinct()
            }

            val endpoints = coroutineScope {
                sourceFiles.map { source ->
                    async(Dispatchers.IO) {
                        runCatching {
                            val request = Request.Builder()
                                .url("$RAW_BASE/$source")
                                .header("User-Agent", "PotFlix-Android")
                                .build()
                            sourceClient.newCall(request).execute().use { response ->
                                if (!response.isSuccessful) emptyList()
                                else URL_REGEX.findAll(response.body?.string().orEmpty()).mapNotNull { match ->
                                    val url = match.value.trimEnd(',', ')', ']', '.', ';')
                                    val parsed = runCatching { java.net.URI(url) }.getOrNull()
                                        ?: return@mapNotNull null
                                    if (parsed.scheme !in listOf("http", "https") || parsed.host.isNullOrBlank()) {
                                        return@mapNotNull null
                                    }
                                    val normalized = canonicalizeUrl(url)
                                    val host = parsed.host.removePrefix("www.").lowercase()
                                    if (EXCLUDED_HOSTS.any { host == it || host.endsWith(".$it") }) {
                                        return@mapNotNull null
                                    }
                                    BdixEndpoint(
                                        name = parsed.host.removePrefix("www."),
                                        url = normalized,
                                        source = source,
                                        priority = priorityFor(host)
                                    )
                                }.toList()
                            }
                        }.getOrElse { error ->
                            android.util.Log.w("BdixServerManager", "Could not load BDIX source $source", error)
                            emptyList()
                        }
                    }
                }.awaitAll().flatten().distinctBy { canonicalizeUrl(it.url) }
            }

            val sortedCandidates = endpoints.sortedWith(
                compareBy<BdixEndpoint> { it.priority }.thenBy { it.name.lowercase() }
            )
            val results = java.util.Collections.synchronizedList(mutableListOf<BdixEndpoint>())
            val semaphore = Semaphore(36)

            coroutineScope {
                sortedCandidates.map { endpoint ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            val result = probe(endpoint)
                            synchronized(results) {
                                results.add(result)
                                onProgress(results.toList().sortedWith(resultOrder), sortedCandidates.size)
                            }
                        }
                    }
                }.awaitAll()
            }

            results.toList().sortedWith(resultOrder)
        }

    private fun probe(endpoint: BdixEndpoint): BdixEndpoint {
        val started = System.nanoTime()
        return try {
            val head = Request.Builder().url(endpoint.url).head()
                .header("User-Agent", "PotFlix-Android")
                .build()
            val status = client.newCall(head).execute().use { response ->
                if (response.code == 403 || response.code == 405 || response.code == 501) {
                    val get = Request.Builder().url(endpoint.url)
                        .header("Range", "bytes=0-0")
                        .header("User-Agent", "PotFlix-Android")
                        .build()
                    client.newCall(get).execute().use { it.code }
                } else response.code
            }
            val elapsed = (System.nanoTime() - started) / 1_000_000
            val reachable = status in 200..399 || status == 401 || status == 403
            if (!reachable || status >= 500) {
                endpoint.copy(
                    latencyMs = elapsed,
                    isReachable = false,
                    contentStatus = if (status >= 500) "Gateway/server error (HTTP $status)" else "No HTTP content response (HTTP $status)"
                )
            } else {
                val content = checkMediaListing(endpoint.url)
                endpoint.copy(
                    latencyMs = elapsed,
                    isReachable = true,
                    hasMediaContent = content.first,
                    contentStatus = content.second
                )
            }
        } catch (e: Exception) {
            endpoint.copy(
                latencyMs = null,
                isReachable = false,
                contentStatus = "Connection failed"
            )
        }
    }

    private fun checkMediaListing(url: String): Pair<Boolean, String> {
        return try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 PotFlix-Android")
                .header("Range", "bytes=0-524287")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val message = if (response.code >= 500) "Gateway error (HTTP ${response.code})"
                        else "No media listing (HTTP ${response.code})"
                    return false to message
                }
                val body = response.body ?: return false to "Empty server response"
                val input = body.byteStream()
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var remaining = MAX_LISTING_BYTES
                while (remaining > 0) {
                    val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    remaining -= read
                }
                val page = output.toString(Charsets.UTF_8.name())
                val links = HREF_REGEX.findAll(page).map { it.groupValues[1].lowercase() }.toList()
                val found = links.any { link ->
                    MEDIA_FILE_REGEX.containsMatchIn(link) ||
                        (link.endsWith("/") && MEDIA_FOLDER_REGEX.containsMatchIn(link))
                } || (page.startsWith("{") &&
                    (MEDIA_FILE_REGEX.containsMatchIn(page) || MEDIA_FOLDER_REGEX.containsMatchIn(page)))
                found to if (found) "Movie/series listing found" else "Online, but no media listing found"
            }
        } catch (_: Exception) {
            false to "Media listing request failed"
        }
    }

    companion object {
        private const val RAW_BASE =
            "https://raw.githubusercontent.com/TelepathyVijay/bdix-ftp-server/main"
        private const val MAX_LISTING_BYTES = 512 * 1024
        private val URL_REGEX = Regex("https?://[^\\s\\\"'<>]+", RegexOption.IGNORE_CASE)
        private val HREF_REGEX = Regex("(?i)href\\s*=\\s*[\"']([^\"']+)[\"']")
        private val MEDIA_FILE_REGEX = Regex("(?i)\\.(mkv|mp4|avi|mov|m4v|webm|ts|mpg|mpeg)(?:[?#]|$)")
        private val MEDIA_FOLDER_REGEX = Regex("(?i)(movie|movies|film|films|series|tv.?shows|web.?series|drama|video|\\b(19|20)\\d{2}\\b)")
        private val EXCLUDED_HOSTS = listOf(
            "facebook.com", "instagram.com", "tiktok.com", "youtube.com",
            "blogspot.com", "wordpress.com", "wixsite.com", "yolasite.com", "webs.com"
        )
        private val priorities = listOf(
            listOf("iccftp", "icc-ftp", "icc"),
            listOf("dhakaflix", "dhaka-flix", "dhakamovie"),
            listOf("discoverydflix", "discovery-dflix", "dflix"),
            listOf("showtime"),
            listOf("samonline", "sam-online", "samftp", "sambd"),
            listOf("ftpbd"),
            listOf("movieboxbd", "movie-box-bd"),
            listOf("ctgmovies", "ctg-movies"),
            listOf("ctgfun", "ctg-fun")
        )

        private fun canonicalizeUrl(rawUrl: String): String {
            return runCatching {
                val uri = java.net.URI(rawUrl.trim()).normalize()
                val scheme = uri.scheme.lowercase()
                val host = uri.host.removePrefix("www.").lowercase()
                val port = when {
                    uri.port == -1 -> ""
                    scheme == "http" && uri.port == 80 -> ""
                    scheme == "https" && uri.port == 443 -> ""
                    else -> ":${uri.port}"
                }
                var path = uri.rawPath.orEmpty().replace(Regex("/{2,}"), "/")
                if (path.isBlank()) path = "/"
                if (!path.endsWith("/")) path += "/"
                val query = uri.rawQuery?.let { "?$it" }.orEmpty()
                "$scheme://$host$port$path$query"
            }.getOrElse { rawUrl.trim().trimEnd('/') + "/" }
        }

        private fun priorityFor(host: String): Int =
            priorities.indexOfFirst { aliases -> aliases.any { host.contains(it.replace(" ", "")) } }
                .let { if (it < 0) 99 else it }

        private val resultOrder = compareBy<BdixEndpoint> { !it.hasMediaContent }
            .thenBy { it.priority }
            .thenBy { !it.isReachable }
            .thenBy { it.latencyMs ?: Long.MAX_VALUE }
    }
}
