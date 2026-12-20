package org.openwhisperflow.app.core

object StreamingTranscriptDiff {
    private val whitespace = Regex("\\s+")

    fun diff(
        previous: StreamingTranscript,
        incomingText: String,
        nowMs: Long,
    ): StreamingTranscript {
        val normalized = incomingText.trim()
        if (normalized.isEmpty()) {
            return StreamingTranscript(nextTokenId = previous.nextTokenId)
        }

        val words = normalized.split(whitespace)
        val previousTokens = previous.tokens
        val commonPrefix = longestCommonPrefix(previousTokens, words)

        var nextId = previous.nextTokenId
        val updatedTokens = ArrayList<TranscriptToken>(words.size)
        for (index in 0 until commonPrefix) {
            val existing = previousTokens[index]
            updatedTokens.add(
                TranscriptToken(
                    index = index,
                    text = existing.text,
                    isStable = true,
                    enteredAtMs = existing.enteredAtMs,
                    id = existing.id,
                ),
            )
        }
        for (index in commonPrefix until words.size) {
            updatedTokens.add(
                TranscriptToken(
                    index = index,
                    text = words[index],
                    isStable = false,
                    enteredAtMs = nowMs,
                    id = nextId++,
                ),
            )
        }

        return StreamingTranscript(
            tokens = updatedTokens,
            rawText = words.joinToString(" "),
            nextTokenId = nextId,
        )
    }

    fun diffWindowed(
        previous: StreamingTranscript,
        committedText: String,
        partialTail: String,
        nowMs: Long,
    ): StreamingTranscript {
        val committedWords = tokenize(committedText)
        val tailWords = tokenize(partialTail)
        val allWords = ArrayList<String>(committedWords.size + tailWords.size)
        allWords.addAll(committedWords)
        allWords.addAll(tailWords)

        if (allWords.isEmpty()) {
            return StreamingTranscript(nextTokenId = previous.nextTokenId)
        }

        val previousTokens = previous.tokens
        val commonPrefix = longestCommonPrefix(previousTokens, allWords)

        var nextId = previous.nextTokenId
        val updatedTokens = ArrayList<TranscriptToken>(allWords.size)
        for (index in allWords.indices) {
            val isCommitted = index < committedWords.size
            if (index < commonPrefix) {
                val existing = previousTokens[index]
                updatedTokens.add(
                    TranscriptToken(
                        index = index,
                        text = existing.text,
                        isStable = isCommitted || existing.isStable,
                        enteredAtMs = existing.enteredAtMs,
                        id = existing.id,
                    ),
                )
            } else {
                updatedTokens.add(
                    TranscriptToken(
                        index = index,
                        text = allWords[index],
                        isStable = isCommitted,
                        enteredAtMs = nowMs,
                        id = nextId++,
                    ),
                )
            }
        }

        return StreamingTranscript(
            tokens = updatedTokens,
            rawText = allWords.joinToString(" "),
            nextTokenId = nextId,
        )
    }

    private fun tokenize(text: String): List<String> {
        val normalized = text.trim()
        return if (normalized.isEmpty()) emptyList() else normalized.split(whitespace)
    }

    private fun longestCommonPrefix(
        previousTokens: List<TranscriptToken>,
        words: List<String>,
    ): Int {
        val maxPrefix = minOf(previousTokens.size, words.size)
        var index = 0
        while (index < maxPrefix && previousTokens[index].text == words[index]) {
            index++
        }
        return index
    }
}
