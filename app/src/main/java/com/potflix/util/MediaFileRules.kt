package com.potflix.util

/**
 * Shared media and TV-folder rules used by the directory scraper and catalog scanner.
 * Only actual video containers are catalogued as playable media.
 */
object MediaFileRules {
    private val videoExtensions = setOf(
        "mkv", "mp4", "avi", "wmv", "mov", "flv", "webm",
        "ts", "m2ts", "vob", "m4v"
    )

    fun isVideoUrl(url: String): Boolean {
        val path = url.substringBefore('#').substringBefore('?')
        val extension = path.substringAfterLast('.', "").lowercase()
        return extension in videoExtensions
    }

    private val qualityFolderPattern = Regex(
        "(?i)^(?:\\d{3,4}p|4k|uhd|hevc|x26[45]|web[ ._-]?(?:dl|rip)|blu[ ._-]?ray|brrip|hdtv|dual[ ._-]?audio)$"
    )

    fun isQualityFolder(name: String): Boolean =
        qualityFolderPattern.matches(name.trim().trimEnd('/'))

    fun isTvWrapperFolder(name: String): Boolean =
        seasonNumber(name) != null || isQualityFolder(name)

    fun seasonNumber(folderName: String): Int? {
        val name = folderName.trim()
        if (name.equals("specials", ignoreCase = true) ||
            name.equals("extras", ignoreCase = true)
        ) return 0

        val patterns = listOf(
            Regex("(?i)^(?:season|series|s)[\\s._-]*0*(\\d{1,2})(?:\\D.*)?$"),
            Regex("(?i)^0*(\\d{1,2})(?:st|nd|rd|th)?[\\s._-]+season(?:\\D.*)?$"),
            Regex("(?i)^0*(\\d{1,2})$")
        )
        return patterns.firstNotNullOfOrNull { pattern ->
            pattern.find(name)?.groupValues?.get(1)?.toIntOrNull()
        }
    }

    fun episodeNumber(fileName: String): Int? {
        val patterns = listOf(
            Regex("(?i)S\\d{1,2}[ ._-]*E(\\d{1,3})"),
            Regex("(?i)\\b\\d{1,2}x(\\d{1,3})\\b"),
            Regex("(?i)\\b(?:episode|ep)[ ._-]*(\\d{1,3})\\b"),
            Regex("(?i)\\bE(\\d{1,3})\\b")
        )
        return patterns.firstNotNullOfOrNull { pattern ->
            pattern.find(fileName)?.groupValues?.get(1)?.toIntOrNull()
        }
    }

    fun isIgnoredDirectory(name: String): Boolean {
        val normalized = name.trim().trimEnd('/').lowercase()
            .replace('_', ' ').replace('-', ' ').replace(Regex("\\s+"), " ")
        return normalized in setOf(
            "app", "apps", "android apps", "apk", "software", "softwares",
            "program", "programs", "pc software", "windows software",
            "game", "games", "pc games", "mobile games", "android games",
            "iso", "disk images", "utilities", "drivers", "tutorials",
            "ebooks", "books", "music", "songs", "live", "plex", "streamx"
        ) || Regex("(?i)^(?:software|games?|apps?)(?:\\s+(?:and|&)\\s+(?:software|games?|apps?))?$")
            .matches(normalized)
    }
}
