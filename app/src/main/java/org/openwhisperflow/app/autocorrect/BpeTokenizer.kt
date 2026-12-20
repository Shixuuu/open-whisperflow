package org.openwhisperflow.app.autocorrect

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

interface TextTokenizer {
    val eosId: Int
    val padId: Int
    val vocabSize: Int

    fun encode(text: String, addEos: Boolean = true): LongArray

    fun decode(ids: LongArray, skipSpecialTokens: Boolean = true): String
}

class BpeTokenizer(
    private val vocab: Map<String, Int>,
    private val idToToken: Array<String?>,
    private val mergeRanks: Map<String, Int>,
    override val eosId: Int,
    override val padId: Int,
    val bosId: Int = -1,
    val unkId: Int = -1,
    private val specialTokenIds: Set<Int> = emptySet(),
    private val addedTokens: Map<String, Int> = emptyMap(),
    private val splitPattern: Pattern? = DEFAULT_SPLIT_PATTERN,
    private val useByteLevel: Boolean = true,
) : TextTokenizer {

    override val vocabSize: Int get() = idToToken.size

    private val sortedAddedTokens: List<Pair<String, Int>> = addedTokens.entries
        .filter { it.key.isNotEmpty() }
        .sortedByDescending { it.key.length }
        .map { it.key to it.value }

    private val bpeCache = ConcurrentHashMap<String, List<String>>()

    override fun encode(text: String, addEos: Boolean): LongArray {
        if (text.isEmpty()) {
            return if (addEos && eosId >= 0) longArrayOf(eosId.toLong()) else LongArray(0)
        }

        val out = ArrayList<Long>(text.length / 2 + 8)
        var cursor = 0
        val len = text.length
        while (cursor < len) {
            val match = findAddedToken(text, cursor)
            if (match != null) {
                out.add(match.second.toLong())
                cursor += match.first.length
                continue
            }
            val nextSpecial = findNextAddedTokenStart(text, cursor)
            val segment = text.substring(cursor, nextSpecial)
            encodeSegment(segment, out)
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
        val byteBuf = ByteAccumulator()

        fun flushBytes() {
            if (byteBuf.size > 0) {
                sb.append(byteBuf.toUtf8String())
                byteBuf.clear()
            }
        }

        for (rawId in ids) {
            val id = rawId.toInt()
            if (id < 0 || id >= idToToken.size) continue
            if (skipSpecialTokens && (id in specialTokenIds || id == eosId || id == padId || id == bosId)) {
                continue
            }
            val token = idToToken[id] ?: continue
            if (id in specialTokenIds || !useByteLevel) {
                flushBytes()
                sb.append(token)
            } else {
                for (ch in token) {
                    val b = UNICODE_TO_BYTE[ch]
                    if (b != null) {
                        byteBuf.append(b)
                    } else {
                        flushBytes()
                        sb.append(ch)
                    }
                }
            }
        }
        flushBytes()
        return sb.toString()
    }

    private fun encodeSegment(segment: String, out: MutableList<Long>) {
        if (segment.isEmpty()) return
        val pattern = splitPattern
        if (pattern == null) {
            encodeChunk(segment, out)
            return
        }
        val matcher = pattern.matcher(segment)
        var lastEnd = 0
        while (matcher.find()) {
            if (matcher.start() > lastEnd) {
                encodeChunk(segment.substring(lastEnd, matcher.start()), out)
            }
            encodeChunk(matcher.group(), out)
            lastEnd = matcher.end()
        }
        if (lastEnd < segment.length) {
            encodeChunk(segment.substring(lastEnd), out)
        }
    }

    private fun encodeChunk(chunk: String, out: MutableList<Long>) {
        if (chunk.isEmpty()) return
        val mapped = if (useByteLevel) bytesToUnicodeString(chunk) else chunk
        val tokens = applyBpe(mapped)
        for (tok in tokens) {
            val id = vocab[tok]
            if (id != null) {
                out.add(id.toLong())
            } else if (unkId >= 0) {
                out.add(unkId.toLong())
            }
        }
    }

    private fun applyBpe(word: String): List<String> {
        bpeCache[word]?.let { return it }
        if (word.length <= 1) {
            return listOf(word)
        }

        val symbols = ArrayList<String>(word.length)
        var i = 0
        while (i < word.length) {
            val cp = word.codePointAt(i)
            val charCount = Character.charCount(cp)
            symbols.add(word.substring(i, i + charCount))
            i += charCount
        }

        while (symbols.size >= 2) {
            var bestRank = Int.MAX_VALUE
            var bestIdx = -1
            for (idx in 0 until symbols.size - 1) {
                val rank = mergeRanks[pairKey(symbols[idx], symbols[idx + 1])]
                if (rank != null && rank < bestRank) {
                    bestRank = rank
                    bestIdx = idx
                }
            }
            if (bestIdx < 0) break
            val merged = symbols[bestIdx] + symbols[bestIdx + 1]
            symbols[bestIdx] = merged
            symbols.removeAt(bestIdx + 1)
        }

        if (bpeCache.size < MAX_CACHE_SIZE) {
            bpeCache[word] = symbols
        }
        return symbols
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

    private class ByteAccumulator {
        private var buf = ByteArray(64)
        var size: Int = 0
            private set

        fun append(b: Byte) {
            if (size == buf.size) {
                buf = buf.copyOf(buf.size * 2)
            }
            buf[size++] = b
        }

        fun toUtf8String(): String = String(buf, 0, size, Charsets.UTF_8)

        fun clear() {
            size = 0
        }
    }

    companion object {
        private const val MAX_CACHE_SIZE = 4096
        private const val PAIR_SEPARATOR = '\u0000'
        private const val DEFAULT_SPLIT_REGEX =
            "(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?\\p{L}+|\\p{N}{1,3}| ?[^\\s\\p{L}\\p{N}]+[\\r\\n]*|\\s*[\\r\\n]+|\\s+(?!\\S)|\\s+"

        val DEFAULT_SPLIT_PATTERN: Pattern = Pattern.compile(DEFAULT_SPLIT_REGEX)

        private val json = Json { ignoreUnknownKeys = true }

        private val BYTE_TO_UNICODE: CharArray
        private val UNICODE_TO_BYTE: HashMap<Char, Byte>

        init {
            val b2u = CharArray(256)
            val used = BooleanArray(256)
            val initialRanges = listOf(
                '!'.code..'~'.code,
                0xA1..0xAC,
                0xAE..0xFF,
            )
            for (range in initialRanges) {
                for (b in range) {
                    used[b] = true
                    b2u[b] = b.toChar()
                }
            }
            var extra = 0
            for (b in 0..255) {
                if (!used[b]) {
                    b2u[b] = (256 + extra).toChar()
                    extra++
                }
            }
            BYTE_TO_UNICODE = b2u
            UNICODE_TO_BYTE = HashMap(512)
            for (b in 0..255) {
                UNICODE_TO_BYTE[b2u[b]] = b.toByte()
            }
        }

        private fun pairKey(a: String, b: String): String = "$a$PAIR_SEPARATOR$b"

        private fun bytesToUnicodeString(text: String): String {
            val bytes = text.toByteArray(Charsets.UTF_8)
            val chars = CharArray(bytes.size)
            for (i in bytes.indices) {
                chars[i] = BYTE_TO_UNICODE[bytes[i].toInt() and 0xFF]
            }
            return String(chars)
        }

        fun fromFile(file: File): BpeTokenizer = fromJson(file.readText(Charsets.UTF_8))

        fun fromJson(rawJson: String): BpeTokenizer {
            val rootObj = json.parseToJsonElement(rawJson).jsonObject
            val modelObj = rootObj["model"]?.jsonObject
                ?: error("tokenizer.json missing model object")
            val modelType = modelObj["type"]?.jsonPrimitive?.content
            require(modelType == "BPE") { "Unsupported tokenizer model type: $modelType" }

            val vocabObj = modelObj["vocab"]?.jsonObject
                ?: error("tokenizer.json missing model.vocab object")
            val vocab = HashMap<String, Int>(vocabObj.size * 2)
            var maxId = -1
            for ((token, elem) in vocabObj) {
                val id = elem.jsonPrimitive.intOrNull ?: continue
                vocab[token] = id
                if (id > maxId) maxId = id
            }

            val addedTokens = LinkedHashMap<String, Int>()
            val specialIds = HashSet<Int>()
            var eosId = -1
            var padId = -1
            var bosId = -1
            var unkId = -1

            rootObj["added_tokens"]?.jsonArray?.forEach { element ->
                val obj = element.jsonObject
                val id = obj["id"]?.jsonPrimitive?.intOrNull ?: return@forEach
                val content = obj["content"]?.jsonPrimitive?.content ?: return@forEach
                val isSpecial = obj["special"]?.jsonPrimitive?.booleanOrNull ?: false
                if (id > maxId) maxId = id
                addedTokens[content] = id
                if (isSpecial) specialIds.add(id)
                when (content) {
                    "<|im_end|>", "</s>", "<|endoftext|>" -> if (eosId < 0 || content == "<|im_end|>") eosId = id
                    "<|pad|>", "<pad>" -> padId = id
                    "<|startoftext|>", "<s>", "<|bos|>" -> bosId = id
                    "<unk>", "<|unk|>" -> unkId = id
                }
            }

            if (eosId < 0) eosId = vocab["<|im_end|>"] ?: vocab["</s>"] ?: vocab["<|endoftext|>"] ?: -1
            if (padId < 0) padId = vocab["<|pad|>"] ?: vocab["<pad>"] ?: 0
            if (bosId < 0) bosId = vocab["<|startoftext|>"] ?: vocab["<s>"] ?: -1
            if (unkId < 0) unkId = vocab["<unk>"] ?: -1

            if (eosId >= 0) specialIds.add(eosId)
            if (padId >= 0) specialIds.add(padId)
            if (bosId >= 0) specialIds.add(bosId)
            if (unkId >= 0) specialIds.add(unkId)

            val idToToken = arrayOfNulls<String>((maxId + 1).coerceAtLeast(0))
            for ((token, id) in vocab) {
                if (id in idToToken.indices) idToToken[id] = token
            }
            for ((content, id) in addedTokens) {
                if (id in idToToken.indices) idToToken[id] = content
            }

            val mergesArr = modelObj["merges"]?.jsonArray
            val mergeRanks = HashMap<String, Int>((mergesArr?.size ?: 0) * 2)
            mergesArr?.forEachIndexed { idx, entry ->
                when (entry) {
                    is JsonArray -> if (entry.size >= 2) {
                        val a = entry[0].jsonPrimitive.content
                        val b = entry[1].jsonPrimitive.content
                        mergeRanks[pairKey(a, b)] = idx
                    }
                    is JsonPrimitive -> {
                        val parts = entry.content.split(' ', limit = 2)
                        if (parts.size == 2) {
                            mergeRanks[pairKey(parts[0], parts[1])] = idx
                        }
                    }
                    else -> Unit
                }
            }

            val (splitPattern, useByteLevel) = parsePreTokenizer(rootObj["pre_tokenizer"] as? JsonObject)

            return BpeTokenizer(
                vocab = vocab,
                idToToken = idToToken,
                mergeRanks = mergeRanks,
                eosId = eosId,
                padId = padId,
                bosId = bosId,
                unkId = unkId,
                specialTokenIds = specialIds,
                addedTokens = addedTokens,
                splitPattern = splitPattern,
                useByteLevel = useByteLevel,
            )
        }

        private fun parsePreTokenizer(preTok: JsonObject?): Pair<Pattern?, Boolean> {
            if (preTok == null) return DEFAULT_SPLIT_PATTERN to true
            val type = preTok["type"]?.jsonPrimitive?.content
            return when (type) {
                "Sequence" -> {
                    val items = preTok["pretokenizers"]?.jsonArray
                    var regex: String? = null
                    var byteLevel = false
                    items?.forEach { item ->
                        val obj = item.jsonObject
                        when (obj["type"]?.jsonPrimitive?.content) {
                            "Split" -> {
                                regex = obj["pattern"]?.jsonObject?.get("Regex")?.jsonPrimitive?.content
                            }
                            "ByteLevel" -> {
                                byteLevel = true
                            }
                        }
                    }
                    val compiled = regex?.let { r -> runCatching { Pattern.compile(r) }.getOrNull() }
                        ?: DEFAULT_SPLIT_PATTERN
                    compiled to byteLevel
                }
                "ByteLevel" -> {
                    val useRegex = preTok["use_regex"]?.jsonPrimitive?.booleanOrNull ?: true
                    (if (useRegex) DEFAULT_SPLIT_PATTERN else null) to true
                }
                "Split" -> {
                    val regex = preTok["pattern"]?.jsonObject?.get("Regex")?.jsonPrimitive?.content
                    val compiled = regex?.let { r -> runCatching { Pattern.compile(r) }.getOrNull() }
                        ?: DEFAULT_SPLIT_PATTERN
                    compiled to false
                }
                else -> DEFAULT_SPLIT_PATTERN to true
            }
        }
    }
}
