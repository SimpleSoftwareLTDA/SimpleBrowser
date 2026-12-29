package com.simplesoftware.browser.adblock

import com.simplesoftware.browser.adblock.engine.ByteList
import com.simplesoftware.browser.adblock.engine.FilterFlags
import com.simplesoftware.browser.adblock.engine.Hashing
import com.simplesoftware.browser.adblock.engine.IndexTable
import com.simplesoftware.browser.adblock.engine.IntIntMap
import com.simplesoftware.browser.adblock.engine.IntList
import com.simplesoftware.browser.adblock.engine.LongList
import com.simplesoftware.browser.adblock.engine.RegexLiterals
import com.simplesoftware.browser.adblock.engine.Tables
import com.simplesoftware.browser.adblock.engine.CosmeticCompiler
import com.simplesoftware.browser.adblock.parser.CosmeticFilter
import com.simplesoftware.browser.adblock.parser.DomainList
import com.simplesoftware.browser.adblock.parser.FilterParser
import com.simplesoftware.browser.adblock.parser.NetworkFilter
import com.simplesoftware.browser.adblock.parser.ParseStats
import com.simplesoftware.browser.adblock.psl.PublicSuffixList
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.util.Arrays

/**
 * Compiles filter lists into a [FilterEngine]. The filters are kept in flat arrays as they come (no object
 * per filter), each with the tokens it could be found by; [build] gives each filter its rarest token and
 * builds the indexes.
 *
 * Element hiding filters go into a [CosmeticIndex][com.simplesoftware.browser.adblock.engine.CosmeticIndex].
 *
 * @param keepTexts keep the lines of the filters in the engine ([FilterEngine.filterText]), for tests and debugging
 */
class FilterCompiler(private val keepTexts: Boolean = false) {

    private val flags = IntList()
    /**
     * Packed per filter: bits 0..22 pool offset, bits 23..30 length (0..254, 255 = sparse overflow),
     * bit 31 = HAS_DOMAINS.
     */
    private val patternMeta = IntList()
    private val longPatternIds = IntList(16)
    private val longPatternOffsets = IntList(16)
    private val longPatternLengths = IntList(16)
    private val domainRefIds = IntList(16)
    private val domainRefValues = IntList(16)
    private val pool = ByteList()
    /** The candidate tokens of filter i are `tokens[tokenStarts[i] until tokenStarts[i + 1]]` */
    private var tokenStarts: IntList? = IntList()
    private var tokens: IntList? = IntList()
    /** Where each candidate token starts in its pattern ([FilterFlags.TOKEN_OFFSET_UNKNOWN] after a `*`) */
    private var tokenOffsets: IntList? = IntList()
    /** In how many filters each token is a candidate */
    private var tokenCounts: IntIntMap? = IntIntMap()
    private val domainHashes = LongList()
    private val domainLists = IntList()
    private var domainListIds: HashMap<DomainList, Int>? = HashMap()
    private var pageBlockingFilters = 0
    /** For each regex filter (in the order of ids): the offset and length of its required literal in the pool */
    private val regexLiteralRefs = IntList(64)
    private val texts = if (keepTexts) ArrayList<String>() else null
    private val cosmetics = CosmeticCompiler(::domainList)

    val filterCount: Int get() = flags.size

    /** Parses and adds the filters of a list, line by line */
    fun addList(lines: Sequence<String>): ParseStats {
        val parser = FilterParser()
        return parser.parseList(lines) {
            when (it) {
                is NetworkFilter -> add(it)
                is CosmeticFilter -> cosmetics.add(it)
            }
        }
    }

    fun add(filter: NetworkFilter) {
        var f = filter.types
        when (filter.thirdParty) {
            true -> f = f or FilterFlags.THIRD_PARTY
            false -> f = f or FilterFlags.FIRST_PARTY
            null -> {}
        }
        if (filter.important) f = f or FilterFlags.IMPORTANT
        if (filter.matchCase) f = f or FilterFlags.MATCH_CASE
        if (filter.anchorHost) f = f or FilterFlags.ANCHOR_HOST
        if (filter.anchorStart) f = f or FilterFlags.ANCHOR_START
        if (filter.anchorEnd) f = f or FilterFlags.ANCHOR_END
        if (filter.isRegex) f = f or FilterFlags.REGEX
        if (filter.isException) f = f or FilterFlags.EXCEPTION
        if (filter.elemHide) f = f or FilterFlags.ELEMHIDE
        if (filter.genericHide) f = f or FilterFlags.GENERICHIDE
        if (filter.isHostOnly) f = f or FilterFlags.HOST_ONLY
        if (!filter.isException && filter.types and ResourceType.DOCUMENT != 0) pageBlockingFilters++
        val pattern = if (filter.isRegex) filter.pattern else encodeNonAscii(filter.pattern, filter.matchCase)
        if (!filter.isRegex && pattern.contains('*')) f = f or FilterFlags.WILDCARD
        //a filter indexed by a token gets its offset in build()
        f = f or (FilterFlags.TOKEN_OFFSET_UNKNOWN shl FilterFlags.TOKEN_OFFSET_SHIFT)
        val id = flags.size
        flags.add(f)

        val bytes = pattern.toByteArray(Charsets.UTF_8)
        val offset = pool.size
        val length = bytes.size
        pool.addAll(bytes)
        if (filter.isRegex) {
            //checked before the regular expression, which is slow on Android (ICU through JNI)
            val literal = RegexLiterals.required(pattern)?.let { if (filter.matchCase) it else it.lowercase() }
            regexLiteralRefs.add(pool.size)
            val literalBytes = literal?.toByteArray(Charsets.UTF_8)
            if (literalBytes != null) {
                pool.addAll(literalBytes)
                regexLiteralRefs.add(literalBytes.size)
            } else {
                regexLiteralRefs.add(0)
            }
        }
        val domainRef = filter.domains?.let(::domainList) ?: -1
        val hasDomains = domainRef >= 0
        if (hasDomains) {
            domainRefIds.add(id)
            domainRefValues.add(domainRef)
        }
        if (FilterEngine.isLongPattern(offset, length)) {
            longPatternIds.add(id)
            longPatternOffsets.add(offset)
            longPatternLengths.add(length)
        }
        patternMeta.add(FilterEngine.packPatternMeta(offset, length, hasDomains))

        val tokenStarts = checkNotNull(tokenStarts) { "FilterCompiler already built" }
        val tokens = checkNotNull(tokens) { "FilterCompiler already built" }
        tokenStarts.add(tokens.size)
        if (!filter.isHostOnly && !filter.isRegex) {
            val tokenPattern = if (filter.matchCase) Hashing.asciiLowercase(pattern) else pattern
            addTokens(tokenPattern, filter.anchorStart || filter.anchorHost, filter.anchorEnd)
        }
        texts?.add(filter.text)
    }

    /**
     * The tokens of the [pattern] a matching url surely has as whole tokens: runs of token characters that
     * neither `*` nor an unanchored end of the pattern touches
     */
    private fun addTokens(pattern: String, anchoredStart: Boolean, anchoredEnd: Boolean) {
        val tokens = checkNotNull(tokens) { "FilterCompiler already built" }
        val tokenOffsets = checkNotNull(tokenOffsets) { "FilterCompiler already built" }
        val tokenCounts = checkNotNull(tokenCounts) { "FilterCompiler already built" }
        var i = 0
        var added = 0
        var afterStar = false
        while (i < pattern.length && added < MAX_TOKENS_PER_FILTER) {
            if (!Hashing.isTokenChar(pattern[i])) {
                if (pattern[i] == '*') afterStar = true
                i++
                continue
            }
            var j = i
            while (j < pattern.length && Hashing.isTokenChar(pattern[j])) j++
            val before = if (i == 0) anchoredStart else pattern[i - 1] != '*'
            val after = if (j == pattern.length) anchoredEnd else pattern[j] != '*'
            if (before && after && j - i >= MIN_TOKEN_LENGTH) {
                val hash = Hashing.token(pattern, i, j)
                tokens.add(hash)
                tokenOffsets.add(if (afterStar || i >= FilterFlags.TOKEN_OFFSET_UNKNOWN) FilterFlags.TOKEN_OFFSET_UNKNOWN else i)
                tokenCounts.increment(hash)
                added++
            }
            i = j
        }
    }

    /** The offset of the [domains] in the domain lists, the same for equal lists */
    private fun domainList(domains: DomainList): Int {
        val domainListIds = checkNotNull(domainListIds) { "FilterCompiler already built" }
        return domainListIds.getOrPut(domains) {
            val offset = domainLists.size
            val includeStart = appendDomainHashes(domains.include)
            domainLists.add(includeStart)
            domainLists.add(domainHashes.size - includeStart)
            val excludeStart = appendDomainHashes(domains.exclude)
            domainLists.add(excludeStart)
            domainLists.add(domainHashes.size - excludeStart)
            offset
        }
    }

    private fun appendDomainHashes(domains: List<String>): Int {
        val start = domainHashes.size
        val count = domains.size
        if (count == 0) return start
        if (count == 1) {
            domainHashes.add(Hashing.domain(domains[0]))
            return start
        }
        val hashes = LongArray(count) { Hashing.domain(domains[it]) }
        hashes.sort()
        var prev = hashes[0]
        domainHashes.add(prev)
        for (i in 1 until count) {
            val hash = hashes[i]
            if (hash != prev) {
                domainHashes.add(hash)
                prev = hash
            }
        }
        return start
    }

    /** Builds the engine; the compiler should not be used after it */
    fun build(psl: PublicSuffixList, fingerprint: Long = 0): FilterEngine {
        val tokenStarts = checkNotNull(tokenStarts) { "FilterCompiler already built" }
        val tokens = checkNotNull(tokens) { "FilterCompiler already built" }
        val tokenOffsets = checkNotNull(tokenOffsets) { "FilterCompiler already built" }
        val tokenCounts = checkNotNull(tokenCounts) { "FilterCompiler already built" }
        // Build cosmetics before snapshotting domainLists/domainHashes, because CosmeticCompiler resolves
        // exclusion domain lists lazily for surviving entries only.
        val builtCosmetics = cosmetics.build()
        domainListIds = null
        tokenStarts.add(tokens.size)
        val n = flags.size
        val poolBytes = pool.toArray()
        val flagArray = flags.toArray()
        val metaArray = patternMeta.toArray()
        val longIds = longPatternIds.toArray()
        val longOffsets = longPatternOffsets.toArray()
        val longLengths = longPatternLengths.toArray()

        //the members of each table, keyed by host, by token or by nothing
        val hostKeyed = arrayOfNulls<HashMap<Int, IntList>>(Tables.COUNT).also {
            for (t in it.indices) it[t] = HashMap()
        }
        val tokenKeyed = arrayOfNulls<HashMap<Int, IntList>>(Tables.COUNT).also {
            for (t in it.indices) it[t] = HashMap()
        }
        val unkeyed = arrayOfNulls<IntList>(Tables.COUNT).also {
            for (t in it.indices) it[t] = IntList(256)
        }
        fun addToTable(table: Int, kind: Int, id: Int, hostHash: Int, token: Int) {
            when (kind) {
                KEY_HOST -> hostKeyed[table]!!.getOrPut(hostHash) { IntList(2) }.add(id)
                KEY_TOKEN -> tokenKeyed[table]!!.getOrPut(token) { IntList(2) }.add(id)
                else -> unkeyed[table]!!.add(id)
            }
        }
        val regexIds = IntList(256)
        for (id in 0 until n) {
            val f = flagArray[id]
            if (f and FilterFlags.REGEX != 0) regexIds.add(id)
            var hostHash = 0
            var token = 0
            val kind = if (f and FilterFlags.HOST_ONLY != 0) {
                val meta = metaArray[id]
                val inlineLen = (meta ushr FilterEngine.PATTERN_LENGTH_SHIFT) and FilterEngine.PATTERN_LENGTH_MASK
                val off: Int
                val len: Int
                if (inlineLen != FilterEngine.LONG_PATTERN_LENGTH) {
                    off = meta and FilterEngine.PATTERN_OFFSET_MASK
                    len = inlineLen
                } else {
                    val longSlot = longIds.binarySearch(id)
                    off = longOffsets[longSlot]
                    len = longLengths[longSlot]
                }
                hostHash = Hashing.host(poolBytes, off, off + len)
                KEY_HOST
            } else {
                val best = bestToken(id, tokenStarts, tokens, tokenCounts)
                if (best < 0) KEY_NONE else {
                    token = tokens[best]
                    flagArray[id] = flagArray[id] and (FilterFlags.TOKEN_OFFSET_UNKNOWN shl FilterFlags.TOKEN_OFFSET_SHIFT).inv() or
                            (tokenOffsets[best] shl FilterFlags.TOKEN_OFFSET_SHIFT)
                    KEY_TOKEN
                }
            }
            if (f and FilterFlags.EXCEPTION == 0) {
                addToTable(Tables.BLOCK, kind, id, hostHash, token)
                if (f and FilterFlags.IMPORTANT != 0) addToTable(Tables.IMPORTANT, kind, id, hostHash, token)
            } else {
                if (f and PAGE_EXCEPTION_FLAGS != 0) addToTable(Tables.PAGE, kind, id, hostHash, token)
                if (f and NON_DOCUMENT_TYPES != 0) addToTable(Tables.ALLOW, kind, id, hostHash, token)
            }
        }
        //release token selection structures before allocating final IndexTables
        this.tokenCounts = null
        this.tokenStarts = null
        this.tokens = null
        this.tokenOffsets = null
        val tables = Array(Tables.COUNT) { t ->
            val hosts = hostKeyed[t]!!
            val toks = tokenKeyed[t]!!
            val un = unkeyed[t]!!
            val built = IndexTable.build(hosts, toks, un.toArray())
            hostKeyed[t] = null
            tokenKeyed[t] = null
            unkeyed[t] = null
            built
        }
        return FilterEngine(
            flags = IntBuffer.wrap(flagArray),
            patternMeta = IntBuffer.wrap(metaArray),
            longPatternIds = IntBuffer.wrap(longIds),
            longPatternOffsets = IntBuffer.wrap(longOffsets),
            longPatternLengths = IntBuffer.wrap(longLengths),
            domainRefIds = IntBuffer.wrap(domainRefIds.toArray()),
            domainRefValues = IntBuffer.wrap(domainRefValues.toArray()),
            pool = ByteBuffer.wrap(poolBytes).order(ByteOrder.LITTLE_ENDIAN),
            domainLists = IntBuffer.wrap(domainLists.toArray()),
            domainHashes = LongBuffer.wrap(domainHashes.toArray()),
            regexIds = IntBuffer.wrap(regexIds.toArray()),
            regexLiterals = IntBuffer.wrap(regexLiteralRefs.toArray()),
            tables = tables, psl = psl,
            pageBlockingFilters = pageBlockingFilters,
            cosmetics = builtCosmetics, fingerprint = fingerprint,
            createdAt = System.currentTimeMillis(), texts = texts?.toTypedArray(),
        )
    }

    /** The index in [tokens] of the candidate of the filter that is in the fewest filters; -1 if none */
    private fun bestToken(id: Int, tokenStarts: IntList, tokens: IntList, tokenCounts: IntIntMap): Int {
        var best = -1
        var bestScore = Int.MAX_VALUE
        for (i in tokenStarts[id] until tokenStarts[id + 1]) {
            val hash = tokens[i]
            val score = tokenCounts.get(hash) + (if (Arrays.binarySearch(COMMON_URL_TOKENS, hash) >= 0) COMMON_TOKEN_PENALTY else 0)
            if (score < bestScore) {
                bestScore = score
                best = i
            }
        }
        return best
    }

    companion object {
        /**
         * Raise it whenever the compiler gives other arrays for the same lists (the parser too): apps mix it
         * into the fingerprint of their lists, so an engine file of an older compiler is built again.
         */
        const val VERSION = 7

        private const val KEY_NONE = 0
        private const val KEY_HOST = 1
        private const val KEY_TOKEN = 2
        private const val MAX_TOKENS_PER_FILTER = 8
        private const val MIN_TOKEN_LENGTH = 2
        private const val COMMON_TOKEN_PENALTY = 1_000_000
        private const val PAGE_EXCEPTION_FLAGS = ResourceType.DOCUMENT or FilterFlags.ELEMHIDE or FilterFlags.GENERICHIDE
        private const val NON_DOCUMENT_TYPES = FilterFlags.TYPES and ResourceType.DOCUMENT.inv()

        /** Tokens of nearly every url: a filter found by one of them would be checked for most requests */
        private val COMMON_URL_TOKENS: IntArray = arrayOf("http", "https", "www", "com", "net", "org", "js", "css", "html", "htm", "php",
            "jpg", "jpeg", "png", "gif", "webp", "svg", "json", "min", "static", "cdn", "img", "images", "api", "v1", "v2")
            .let { names -> IntArray(names.size) { Hashing.token(names[it], 0, names[it].length) }.also { it.sort() } }

        /** Non-ASCII characters as urls have them: percent-encoded UTF-8 (lowercase hex unless [upperHex]) */
        private fun encodeNonAscii(pattern: String, upperHex: Boolean): String {
            if (pattern.all { it.code < 0x80 }) return pattern
            val sb = StringBuilder()
            val digits = if (upperHex) "0123456789ABCDEF" else "0123456789abcdef"
            var i = 0
            while (i < pattern.length) {
                val codePoint = pattern.codePointAt(i)
                val chars = Character.charCount(codePoint)
                if (codePoint < 0x80) {
                    sb.append(codePoint.toChar())
                } else {
                    for (b in pattern.substring(i, i + chars).toByteArray(Charsets.UTF_8)) {
                        val v = b.toInt() and 0xFF
                        sb.append('%').append(digits[v shr 4]).append(digits[v and 0xF])
                    }
                }
                i += chars
            }
            return sb.toString()
        }
    }
}
