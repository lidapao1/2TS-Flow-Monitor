package com.iosflow.monitor.network

import java.util.Locale

/**
 * Parses single or batch hostnames from user input or clipboard text, stripping schemes,
 * paths, ports, and inline comments while preserving order and deduplicating.
 */
object HostBatchParser {

    private val LINE_COMMENT_REGEX = Regex("""^\s*(?:#|//).*$""")
    private val INLINE_COMMENT_REGEX = Regex("""\s+(?:#|//).*$""")
    private val TOKEN_SPLIT_REGEX = Regex("""[\s,;，；：、（）()【】《》「」|{}\[\]"'=]+""")
    private val PORT_SUFFIX_REGEX = Regex(""":\d+$""")
    private val VALID_HOST_REGEX =
        Regex("""^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$""")

    fun parseHosts(raw: String, maxHosts: Int = 30): List<String> {
        if (raw.isBlank() || maxHosts <= 0) return emptyList()
        val seen = LinkedHashSet<String>()
        for (rawLine in raw.lineSequence()) {
            if (LINE_COMMENT_REGEX.matches(rawLine)) continue
            val noComment = INLINE_COMMENT_REGEX.replace(rawLine, "").trim()
            if (noComment.isEmpty()) continue
            for (chunk in TOKEN_SPLIT_REGEX.split(noComment)) {
                if (chunk.isBlank()) continue
                val subTokens = if (!chunk.contains("://") && chunk.contains(':') && !PORT_SUFFIX_REGEX.containsMatchIn(chunk)) {
                    chunk.split(':')
                } else {
                    listOf(chunk)
                }
                for (token in subTokens) {
                    val clean = normalizeSingleHost(token)
                    if (clean != null) {
                        seen.add(clean)
                        if (seen.size >= maxHosts) return seen.toList()
                    }
                }
            }
        }
        return seen.toList()
    }

    private fun normalizeSingleHost(rawToken: String): String? {
        var s = rawToken.trim().trim('"', '\'', '<', '>', '(', ')', '`')
        if (s.isEmpty()) return null
        if (s.contains("://")) {
            s = s.substringAfter("://")
        }
        if (s.contains("@")) {
            s = s.substringAfterLast("@")
        }
        s = s.substringBefore('/').substringBefore('?').substringBefore('#')
        s = PORT_SUFFIX_REGEX.replace(s, "")
        if (s.contains(':')) return null
        while (s.startsWith("+.") || s.startsWith("*.")) {
            s = s.substring(2)
        }
        s = s.trim('.').lowercase(Locale.ROOT)
        if (s.length !in 3..253 || !s.contains('.')) return null
        if (s.split('.').all { part -> part.isNotEmpty() && part.all { it.isDigit() } }) return null
        return if (VALID_HOST_REGEX.matches(s)) s else null
    }
}
