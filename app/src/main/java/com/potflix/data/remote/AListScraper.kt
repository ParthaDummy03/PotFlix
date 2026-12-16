package com.potflix.data.remote

import java.io.IOException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

class AListScraper(
    private val client: OkHttpClient,
    private val baseUrl: String
) : DirectoryScraper {

    override suspend fun scrapeDirectory(url: String): List<ScrapedEntry> = withContext(Dispatchers.IO) {
        val javaUrl = URL(url)
        // URLDecoder treats '+' as a space; protect literal plus signs in URL paths.
        val path = URLDecoder.decode(
            (javaUrl.path ?: "/").replace("+", "%2B"),
            StandardCharsets.UTF_8.name()
        ).ifEmpty { "/" }

        val cleanBase = baseUrl.replace(Regex("/d/?$"), "/").trimEnd('/')
        val cleanPath = if (path.startsWith("/d/")) path.substring(2) else path
        val encodedPath = cleanPath.split("/")
            .filter { it.isNotEmpty() }
            .joinToString("/") {
                URLEncoder.encode(it, StandardCharsets.UTF_8.name()).replace("+", "%20")
            }

        val entries = mutableListOf<ScrapedEntry>()
        val pageSize = 1000
        var page = 1
        while (true) {
            val jsonBody = JSONObject().apply {
                put("path", cleanPath)
                put("password", "")
                put("page", page)
                put("per_page", pageSize)
            }.toString()

            val request = Request.Builder()
                .url("$cleanBase/api/fs/list")
                .post(jsonBody.toRequestBody("application/json".toMediaTypeOrNull()))
                .build()

            val responseBody = client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("AList returned HTTP ${response.code} for $url")
                }
                response.body?.string()
                    ?: throw IOException("AList returned an empty response body for $url")
            }

            val root = try {
                JSONObject(responseBody)
            } catch (e: Exception) {
                throw IOException("AList returned invalid JSON for $url", e)
            }
            if (root.optInt("code", -1) != 200) {
                throw IOException("AList API error code=${root.optInt("code", -1)} for $url")
            }
            val data = root.optJSONObject("data")
                ?: throw IOException("AList response is missing data for $url")
            val content = data.optJSONArray("content")
                ?: return@withContext entries

            for (i in 0 until content.length()) {
                val item = content.optJSONObject(i) ?: continue
                val name = item.optString("name").takeIf { it.isNotBlank() } ?: continue
                val isDir = item.optBoolean("is_dir", false)
                val encodedName = URLEncoder.encode(name, StandardCharsets.UTF_8.name()).replace("+", "%20")
                val pathPrefix = encodedPath.takeIf { it.isNotEmpty() }?.let { "$it/" } ?: ""
                val itemUrl = "${baseUrl.trimEnd('/')}/$pathPrefix$encodedName"
                entries.add(PotFlixScraper.parseMovieName(name, itemUrl, isDir))
            }

            if (content.length() < pageSize) break
            page++
        }
        entries
    }
}
