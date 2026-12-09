package com.localspanish.accelerator.domain.text

object SentenceChunker {
    private val terminalPunctuation = setOf('.', '!', '?')

    /**
     * Splits natural spoken Spanish into sentence chunks while preserving punctuation.
     * Handles `¿`, `¡`, `?`, `!`, `.`, repeated terminal punctuation, and whitespace.
     */
    fun splitSentenceChunks(text: String): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()

        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0

        while (i < trimmed.length) {
            val c = trimmed[i]
            current.append(c)
            i++

            if (c in terminalPunctuation) {
                // Consume repeated terminal punctuation (e.g. `?!`, `...`) into this chunk.
                while (i < trimmed.length && (trimmed[i] in terminalPunctuation || trimmed[i] == ' ')) {
                    if (trimmed[i] == ' ') {
                        // Only consume space if more terminal punctuation follows it.
                        var lookahead = i + 1
                        while (lookahead < trimmed.length && trimmed[lookahead].isWhitespace()) lookahead++
                        if (lookahead < trimmed.length && trimmed[lookahead] in terminalPunctuation) {
                            i = lookahead
                            continue
                        }
                        break
                    }
                    current.append(trimmed[i])
                    i++
                }

                val chunk = current.toString().trim()
                if (chunk.isNotEmpty()) chunks.add(chunk)
                current.clear()
                while (i < trimmed.length && trimmed[i].isWhitespace()) i++
            }
        }

        val tail = current.toString().trim()
        if (tail.isNotEmpty()) chunks.add(tail)
        return chunks.filter { it.isNotBlank() }
    }
}
