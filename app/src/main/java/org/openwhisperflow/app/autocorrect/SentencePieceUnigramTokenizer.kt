package org.openwhisperflow.app.autocorrect

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class SentencePieceUnigramTokenizer(
    private val pieces: List<String>,
    private val scores: DoubleArray,
    val unkId: Int,
    override val eosId: Int,
    override val padId: Int,
    private val specialTokenIds: Set<Int>,
    private val addedTokens: Map<String, Int>,
    private val metaspace: Char = DEFAULT_METASPACE,
    private val addPrefixSpace: Boolean = true,
) : TextTokenizer {
    private class TrieNode {
        var tokenId: Int = -1
        var children: HashMap<Char, TrieNode>? = null
    }

    private val root = TrieNode()
    private val maxPieceLen: Int
    private val unkScore: Double
    private val sortedAddedTokens: List<Pair<String, Int>>

    init {
        require(pieces.size == scores.size) { "pieces and scores size mismatch" }
        var longest = 0
        var minScore = 0.0
        for (i in pieces.indices) {
            val s = scores[i]
            if (s < minScore) minScore = s
            if (i in specialTokenIds) continue
            val piece = pieces[i]
            if (piece.isEmpty()) continue
            if (piece.length > longest) longest = piece.length
            var node = root
            for (c in piece) {
                val map = node.children ?: HashMap<Char, TrieNode>().also { node.children = it }
                node = map.getOrPut(c) { TrieNode() }
            }
            if (node.tokenId == -1) {
                node.tokenId = i
            }
        }
        maxPieceLen = longest
        unkScore = minScore - UNK_PENALTY
        sortedAddedTokens = addedTokens.entries
            .filter { it.key.isNotEmpty() }
            .sortedByDescending { it.key.length }
            .map { it.key to it.value }
    }

    override val vocabSize: Int get() = pieces.size

    override fun encode(text: String, addEos: Boolean): LongArray {
        if (text.isEmpty()) {
            return if (addEos && eosId >= 0) longArrayOf(eosId.toLong()) else LongArray(0)
        }

        val out = ArrayList<Long>(text.length / 2 + 4)
        var cursor = 0
        val length = text.length
        while (cursor < length) {
            val match = findAddedToken(text, cursor)
            if (match != null) {
                out.add(match.second.toLong())
                cursor += match.first.length
                continue
            }

            val nextSpecial = findNextAddedTokenStart(text, cursor)
            val segment = text.substring(cursor, nextSpecial)
            encodeSegment(segment, out, isStart = cursor == 0)
            cursor = nextSpecial
        }

        if (addEos && eosId >= 0) {
            out.add(eosId.toLong())
        }
        return out.toLongArray()
    }

    override fun decode(ids: LongArray, skipSpecialTokens: Boolean): String {
        if (ids.isEmpty()) return ""
        val sb = StringBuilder(ids.size * 4)
        for (rawId in ids) {
            val id = rawId.toInt()
            if (id < 0 || id >= pieces.size) continue
            if (skipSpecialTokens && (id in specialTokenIds || id == padId || id == eosId)) continue
            sb.append(pieces[id])
        }
        val replaced = sb.toString().replace(metaspace, ' ')
        return if (addPrefixSpace && replaced.startsWith(' ')) {
            replaced.substring(1)
        } else {
            replaced
        }
    }

    private fun findAddedToken(text: String, start: Int): Pair<String, Int>? {
        for (entry in sortedAddedTokens) {
            if (text.startsWith(entry.first, startIndex = start)) {
                return entry
            }
        }
        return null
    }

    private fun findNextAddedTokenStart(text: String, start: Int): Int {
        var earliest = text.length
        for (entry in sortedAddedTokens) {
            val idx = text.indexOf(entry.first, startIndex = start)
            if (idx in start until earliest) {
                earliest = idx
            }
        }
        return earliest
    }

    private fun encodeSegment(segment: String, out: MutableList<Long>, isStart: Boolean) {
        val normalized = normalizeSegment(segment, isStart)
        if (normalized.isEmpty()) return

        val n = normalized.length
        val bestScore = DoubleArray(n + 1) { Double.NEGATIVE_INFINITY }
        val prevIndex = IntArray(n + 1) { -1 }
        val bestToken = IntArray(n + 1) { unkId }
        bestScore[0] = 0.0

        for (i in 0 until n) {
            val baseScore = bestScore[i]
            if (baseScore == Double.NEGATIVE_INFINITY) continue

            var node: TrieNode? = root
            var j = i
            var matchedSingle = false
            val stepCount = Character.charCount(Character.codePointAt(normalized, i))

            while (j < n && (j - i) < maxPieceLen) {
                val children = node?.children ?: break
                node = children[normalized[j]] ?: break
                j++
                val tokenId = node.tokenId
                if (tokenId >= 0) {
                    if (j == i + stepCount) {
                        matchedSingle = true
                    }
                    val candidate = baseScore + scores[tokenId]
                    if (candidate > bestScore[j]) {
                        bestScore[j] = candidate
                        prevIndex[j] = i
                        bestToken[j] = tokenId
                    }
                }
            }

            if (!matchedSingle) {
                val end = (i + stepCount).coerceAtMost(n)
                val candidate = baseScore + unkScore
                if (candidate > bestScore[end]) {
                    bestScore[end] = candidate
                    prevIndex[end] = i
                    bestToken[end] = unkId
                }
            }
        }

        val reversed = ArrayList<Int>(n / 2 + 2)
        var pos = n
        while (pos > 0) {
            val prev = prevIndex[pos]
            if (prev < 0) break
            reversed.add(bestToken[pos])
            pos = prev
        }

        var prevWasUnk = false
        for (k in reversed.size - 1 downTo 0) {
            val tokenId = reversed[k]
            if (tokenId == unkId && prevWasUnk) {
                continue
            }
            out.add(tokenId.toLong())
            prevWasUnk = (tokenId == unkId)
        }
    }

    private fun normalizeSegment(raw: String, isStart: Boolean): String {
        val sb = StringBuilder(raw.length + 1)
        var lastWasSpace = false
        for (c in raw) {
            val isSpace = c == ' ' || c == '\t' || c == '\r' || c == '\n'
            if (isSpace) {
                if (!lastWasSpace) {
                    sb.append(metaspace)
                    lastWasSpace = true
                }
            } else {
                sb.append(c)
                lastWasSpace = false
            }
        }
        if (sb.isEmpty()) return ""
        if (addPrefixSpace && isStart && sb[0] != metaspace) {
            sb.insert(0, metaspace)
        }
        return sb.toString()
    }

    companion object {
        const val DEFAULT_METASPACE: Char = '\u2581'
        private const val UNK_PENALTY: Double = 10.0

        private val json = Json { ignoreUnknownKeys = true }

        fun fromFile(file: File): SentencePieceUnigramTokenizer = fromJson(file.readText(Charsets.UTF_8))

        fun fromJson(rawJson: String): SentencePieceUnigramTokenizer {
            val rootObj = json.parseToJsonElement(rawJson).jsonObject
            val modelObj = rootObj["model"]?.jsonObject
                ?: error("tokenizer.json missing model object")
            val modelType = modelObj["type"]?.jsonPrimitive?.content
            require(modelType == "Unigram") { "Unsupported tokenizer model type: $modelType" }

            val unkId = modelObj["unk_id"]?.jsonPrimitive?.intOrNull ?: 2
            val vocabArray = modelObj["vocab"]?.jsonArray
                ?: error("tokenizer.json missing model.vocab")

            val pieces = ArrayList<String>(vocabArray.size)
            val scores = DoubleArray(vocabArray.size)
            for (i in vocabArray.indices) {
                val entry: JsonArray = vocabArray[i].jsonArray
                pieces.add(entry[0].jsonPrimitive.content)
                scores[i] = entry[1].jsonPrimitive.doubleOrNull ?: 0.0
            }

            val specialIds = HashSet<Int>()
            val addedTokens = LinkedHashMap<String, Int>()
            var eosId = pieces.indexOf("</s>").takeIf { it >= 0 } ?: 1
            var padId = pieces.indexOf("<pad>").takeIf { it >= 0 } ?: 0

            rootObj["added_tokens"]?.jsonArray?.forEach { element ->
                val obj = element.jsonObject
                val id = obj["id"]?.jsonPrimitive?.intOrNull ?: return@forEach
                val content = obj["content"]?.jsonPrimitive?.content ?: return@forEach
                val special = obj["special"]?.jsonPrimitive?.booleanOrNull ?: false
                if (special) {
                    specialIds.add(id)
                }
                if (content == "</s>") {
                    eosId = id
                } else if (content == "<pad>") {
                    padId = id
                }
                if (content != "<pad>" && content != "</s>" && content != "<unk>") {
                    addedTokens[content] = id
                } else {
                    specialIds.add(id)
                }
            }

            specialIds.add(padId)
            specialIds.add(eosId)
            specialIds.add(unkId)

            var metaspace = DEFAULT_METASPACE
            var addPrefixSpace = true
            val preTok: JsonObject? = rootObj["pre_tokenizer"]?.jsonObject
            if (preTok != null && preTok["type"]?.jsonPrimitive?.content == "Metaspace") {
                preTok["replacement"]?.jsonPrimitive?.content?.firstOrNull()?.let { metaspace = it }
                preTok["add_prefix_space"]?.jsonPrimitive?.booleanOrNull?.let { addPrefixSpace = it }
            }

            return SentencePieceUnigramTokenizer(
                pieces = pieces,
                scores = scores,
                unkId = unkId,
                eosId = eosId,
                padId = padId,
                specialTokenIds = specialIds,
                addedTokens = addedTokens,
                metaspace = metaspace,
                addPrefixSpace = addPrefixSpace,
            )
        }
    }
}
