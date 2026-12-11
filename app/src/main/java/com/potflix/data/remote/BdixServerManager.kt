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
    val isReachable: Boolean = false
)

@Singleton
class BdixServerManager @Inject constructor() {
    private val sourceClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val client = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(2500, TimeUnit.MILLISECONDS)
        .callTimeout(4000, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    suspend fun scanAll(): List<BdixEndpoint> = withContext(Dispatchers.IO) {
        val listRequest = Request.Builder()
            .url("$RAW_BASE/server_list.json")
            .header("User-Agent", "PotFlix-Android")
            .build()

        val sourceFiles = sourceClient.newCall(listRequest).execute().use { response ->
            if (!response.isSuccessful) error("BDIX source list returned HTTP ${response.code}")
            val array = JSONArray(response.body?.string().orEmpty())
            (0 until array.length()).map { array.getJSONObject(it).getString("url") }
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
                            if (!response.isSuccessful) {
                                emptyList<BdixEndpoint>()
                            } else {
                                URL_REGEX.findAll(response.body?.string().orEmpty()).mapNotNull { match ->
                                    val url = match.value.trimEnd(',', ')', ']', '.', ';')
                                    val parsed = runCatching { java.net.URI(url) }.getOrNull()
                                        ?: return@mapNotNull null
                                    if (parsed.scheme !in listOf("http", "https") || parsed.host.isNullOrBlank()) {
                                        return@mapNotNull null
                                    }
                                    val normalized = if (parsed.rawQuery == null && parsed.rawFragment == null) {
                                        url.trimEnd('/') + "/"
                                    } else url
                                    BdixEndpoint(
                                        name = parsed.host.removePrefix("www."),
                                        url = normalized,
                                        source = source
                                    )
                                }.toList()
                            }
                        }
                    }.getOrElse { error ->
                        android.util.Log.w("BdixServerManager", "Could not load BDIX source $source", error)
                        emptyList()
                    }
                }
            }.awaitAll().flatten().distinctBy { it.url }
        }

        val semaphore = Semaphore(24)
        coroutineScope {
            endpoints.map { endpoint ->
                async(Dispatchers.IO) {
                    semaphore.withPermit { probe(endpoint) }
                }
            }.awaitAll()
        }.sortedWith(compareBy<BdixEndpoint> { !it.isReachable }.thenBy { it.latencyMs ?: Long.MAX_VALUE })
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
            endpoint.copy(latencyMs = elapsed, isReachable = status in 200..499)
        } catch (_: Exception) {
            endpoint.copy(latencyMs = null, isReachable = false)
        }
    }

    companion object {
        private const val RAW_BASE =
            "https://raw.githubusercontent.com/TelepathyVijay/bdix-ftp-server/main"
        private val URL_REGEX = Regex("https?://[^\\s\\\"'<>]+", RegexOption.IGNORE_CASE)
    }
}
