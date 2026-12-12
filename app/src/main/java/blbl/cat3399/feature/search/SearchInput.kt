package blbl.cat3399.feature.search

/** A pasted link, supported or otherwise, must never become a search term. */
internal sealed interface SearchInput {
    data class Keyword(val text: String) : SearchInput
    data class Media(val target: SharedMedia) : SearchInput
    data object UnsupportedLink : SearchInput

    companion object {
        fun backspace(value: String): String {
            if (value.isEmpty()) return value
            // Keep a supplementary character, emoji modifier or joined emoji intact.
            var index = value.length
            do {
                var cp: Int
                do {
                    cp = value.codePointBefore(index)
                    index -= Character.charCount(cp)
                } while (index > 0 && (cp in 0x1f3fb..0x1f3ff || cp in 0xfe00..0xfe0f ||
                        Character.getType(cp) == Character.NON_SPACING_MARK.toInt()))
                if (index <= 1 || value[index - 1] != '\u200d') break
                index--
            } while (index > 0)
            return value.substring(0, index)
        }

        private val domainWithPath = Regex(
            """(?:^|[\s（(【])(?:[a-z0-9-]+\.)+[a-z]{2,63}(?::\d+)?[/?#]""",
            RegexOption.IGNORE_CASE,
        )

        fun looksLikeLink(text: String): Boolean =
            "://" in text || text.startsWith("//") || text.startsWith("www.", ignoreCase = true) ||
                text.contains("b23.tv/", ignoreCase = true) || text.contains("bilibili.com/", ignoreCase = true) ||
                domainWithPath.containsMatchIn(text)

        fun suppressSuggestions(text: String): Boolean =
            looksLikeLink(text) || ((text.startsWith("BV", true) || text.startsWith("av", true)) && SharedMedia.parse(text) != null)
    }
}

/** Recognizer results can arrive at STARTED, before it is safe to navigate. */
internal class VoiceSearchInput {
    var requestedProfile: String? = null
        private set
    private var pending: String? = null

    fun begin(profile: String?) {
        requestedProfile = profile
        pending = null
    }

    fun receive(text: String?) {
        if (requestedProfile == null) return
        pending = text?.trim()?.takeIf(String::isNotEmpty)
        if (pending == null) cancel()
    }

    fun take(profile: String, resumed: Boolean, hidden: Boolean): String? {
        if (hidden || profile != requestedProfile) cancel()
        val text = pending ?: return null
        if (!resumed) return null
        cancel()
        return text
    }

    fun cancel() = begin(null)
}
