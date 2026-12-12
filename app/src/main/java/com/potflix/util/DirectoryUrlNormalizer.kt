package com.potflix.util

import java.net.URI

/** Stable directory identity; request URLs themselves are never rewritten. */
object DirectoryUrlNormalizer {
    fun key(rawUrl: String): String {
        val fallback = rawUrl.trim().trimEnd('/')
        return runCatching {
            val uri = URI(rawUrl.trim()).normalize()
            val scheme = uri.scheme?.lowercase() ?: return@runCatching fallback
            val host = uri.host?.lowercase()?.removePrefix("www.") ?: return@runCatching fallback
            val port = when {
                uri.port == -1 -> ""
                scheme == "http" && uri.port == 80 -> ""
                scheme == "https" && uri.port == 443 -> ""
                else -> ":${uri.port}"
            }
            var path = uri.rawPath.orEmpty().replace(Regex("/{2,}"), "/")
            if (path.isBlank()) path = "/"
            if (path.length > 1) path = path.trimEnd('/')
            val query = uri.rawQuery?.let { "?$it" }.orEmpty()
            "$scheme://$host$port$path$query"
        }.getOrDefault(fallback)
    }
}
