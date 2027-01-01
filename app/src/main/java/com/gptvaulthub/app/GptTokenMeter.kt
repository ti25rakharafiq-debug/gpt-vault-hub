package com.gptvaulthub.app

import org.json.JSONObject
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt

data class DetectedGptTelemetry(
    val modelName: String,
    val effortLevel: String,
    val threadContextTokens: Int,
    val lastAssistantTokens: Int,
    val thinkingSeconds: Int,
    val hasThinkingBlock: Boolean
)

data class TokenBreakdown(
    val totalTokens: Int,
    val indonesianTokens: Int,
    val englishTokens: Int,
    val codeTokens: Int,
    val numberTokens: Int,
    val emojiSymbolTokens: Int,
    val estimatedReasoningTokens: Int,
    val detectedLangProfile: String,
    val charsPerToken: Double,
    val tokenizerMode: String,
    val sampleChunks: List<String>
)

data class AccountTokenSnapshot(
    val usedWeightedTokens: Int,
    val budgetWeightedTokens: Int,
    val remainingWeightedTokens: Int,
    val usagePercent: Int,
    val detectedModel: String,
    val detectedEffort: String,
    val threadContextTokens: Int,
    val windowHours: Int,
    val isLimited: Boolean
)

object GptTokenMeter {

    const val MODE_O200K = "o200k_base"
    const val MODE_CL100K = "cl100k_base"
    const val DEFAULT_THREE_HOUR_BUDGET = 60_000

    private const val MAX_CHUNKS = 36
    private const val EMOJI_BASE = "[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}]"

    private val pieceRegex = Regex(
        EMOJI_BASE + "(?:[\\x{FE0F}\\x{1F3FB}-\\x{1F3FF}]|\\x{200D}" + EMOJI_BASE + ")*" +
            "|\\p{L}[\\p{L}\\p{M}]*|\\p{Nd}+|[ \\t]+|(?:\\r?\\n)+" +
            "|\\(\\)|\\{\\}|\\[\\]|->|=>|==|!=|<=|>=|&&|\\|\\||::|//|\\+=|-=|\\?\\.|\\?:|[\\s\\S]"
    )
    private val inlineCodeRegex = Regex("`[^`\\n]+`")
    private val codeLineRegex = Regex(
        "[{};]\\s*$|^\\s*[})\\]]+[,;]?\\s*$|^\\s*(import|package)\\s+[\\w.*]+;?\\s*$" +
            "|^\\s*((private|public|internal)\\s+)?(val|var|const|let)\\s+\\w+\\s*[:=]" +
            "|^\\s*((private|public|override|suspend)\\s+)*(fun|def|function)\\s+[\\w.]+\\s*\\("
    )
    private val camelRegex = Regex("\\p{Lu}+(?!\\p{Ll})|\\p{Lu}?[\\p{Ll}\\p{M}]+|\\p{L}+")

    private val indonesianWords: Set<String> = (
        "yang dan dengan untuk tidak bisa dalam ini itu dari kami saya anda akan juga pada kalau buat mau " +
            "sudah belum di ke atau ada adalah karena jika maka agar supaya tapi tetapi namun seperti oleh " +
            "kita mereka dia kamu aku apa siapa bagaimana kenapa mengapa kapan mana lebih sangat hanya saja " +
            "masih lagi telah sedang harus dapat boleh perlu jadi menjadi sebagai secara antara setiap semua " +
            "banyak beberapa baru lama besar kecil baik benar salah tolong silakan terima kasih selamat pagi " +
            "siang malam hari bulan tahun orang rumah kerja sekolah makanan minuman sekarang nanti besok " +
            "kemarin bukan jangan sama lain satu dua tiga pertama terakhir hasil data cara file contoh"
        ).split(" ").toSet()

    private val englishWords: Set<String> = (
        "the and with for a an of to in is are was were be been being it this that these those you your we " +
            "our they their he she his her i my me on at by from as or if but not no yes can could will would " +
            "should may might must do does did done have has had what which who when where why how all any " +
            "some more most other than then there here just only also into over after before about because " +
            "please thanks hello make use get new one two first last time work like need want know"
        ).split(" ").toSet()

    private val prefixes = listOf(
        "memper", "diper", "keber", "keter", "meng", "meny", "peng", "peny",
        "mem", "men", "pem", "pen", "ber", "ter", "per", "me", "pe", "di", "ke", "se"
    )
    private val clitics = listOf("nya", "lah", "kah", "pun")
    private val strongIndonesianRegex = Regex(
        "^(meng|meny|peng|peny)[a-z]{3,}$|^[a-z]{4,}nya$|" +
            "^(memper|diper|keber|mem|men|pem|pen|ber|ter|per|di|ke|se)[a-z]{3,}(kan|an|lah|kah)$"
    )

    private enum class Bucket { WORD_ID, WORD_EN, CODE, NUMBER, SYMBOL, PUNCT }

    private class Tally(val o200k: Boolean, val indonesianLeaning: Boolean) {
        val counts = IntArray(Bucket.values().size)
        val chunks = ArrayList<String>(MAX_CHUNKS)

        fun add(bucket: Bucket, tokens: Int, parts: List<String> = emptyList()) {
            counts[bucket.ordinal] += tokens
            for (part in parts) {
                if (chunks.size >= MAX_CHUNKS) return
                chunks.add(part)
            }
        }

        fun of(bucket: Bucket): Int = counts[bucket.ordinal]
    }

    fun estimateBpeTokens(rawText: String, mode: String = MODE_O200K): Int =
        analyzeText(rawText, mode).totalTokens

    fun analyzeText(
        rawText: String,
        mode: String = MODE_O200K,
        effortLevel: String = "Sedang"
    ): TokenBreakdown {
        val safeMode = if (mode == MODE_CL100K) MODE_CL100K else MODE_O200K
        val text = rawText.trim()
        if (text.isEmpty()) {
            return TokenBreakdown(0, 0, 0, 0, 0, 0, 0, "Kosong", 0.0, safeMode, emptyList())
        }

        var idHits = 0
        var enHits = 0
        for (match in pieceRegex.findAll(text)) {
            val word = match.value.lowercase(Locale.ROOT)
            if (word in indonesianWords || strongIndonesianRegex.matches(word)) idHits++
            else if (word in englishWords) enHits++
        }
        val tally = Tally(safeMode == MODE_O200K, idHits > enHits)

        text.split("```").forEachIndexed { index, segment ->
            if (index % 2 == 1) scan(segment, true, tally) else scanProse(segment, tally)
        }

        val idWords = tally.of(Bucket.WORD_ID)
        val enWords = tally.of(Bucket.WORD_EN)
        val punct = tally.of(Bucket.PUNCT)
        val indonesian = idWords + if (tally.indonesianLeaning) punct else 0
        val english = enWords + if (tally.indonesianLeaning) 0 else punct
        val code = tally.of(Bucket.CODE)
        val number = tally.of(Bucket.NUMBER)
        val symbol = tally.of(Bucket.SYMBOL)
        val total = (indonesian + english + code + number + symbol).coerceAtLeast(1)

        val words = idWords + enWords
        val idShare = if (words > 0) idWords.toDouble() / words else 0.5
        val profile = when {
            code * 2 >= total -> "Dominan Kode"
            idShare >= 0.65 -> "Dominan Indonesia"
            idShare <= 0.35 -> "Dominan Inggris"
            else -> "Campuran ID/EN"
        }
        val reasoning = when (effortLevel.lowercase(Locale.ROOT)) {
            "ekstrem" -> maxOf(1400, total * 2)
            "tinggi" -> maxOf(650, total)
            else -> 0
        }
        return TokenBreakdown(
            totalTokens = total,
            indonesianTokens = indonesian,
            englishTokens = english,
            codeTokens = code,
            numberTokens = number,
            emojiSymbolTokens = symbol,
            estimatedReasoningTokens = reasoning,
            detectedLangProfile = profile,
            charsPerToken = (text.length * 100.0 / total).roundToInt() / 100.0,
            tokenizerMode = safeMode,
            sampleChunks = tally.chunks.toList()
        )
    }

    /** Memisahkan inline code dan baris yang tampak seperti kode di luar fence. */
    private fun scanProse(segment: String, tally: Tally) {
        val lines = segment.split("\n")
        lines.forEachIndexed { index, line ->
            val withBreak = if (index < lines.lastIndex) line + "\n" else line
            if (codeLineRegex.containsMatchIn(line)) {
                scan(withBreak, true, tally)
            } else {
                var cursor = 0
                for (match in inlineCodeRegex.findAll(withBreak)) {
                    scan(withBreak.substring(cursor, match.range.first), false, tally)
                    scan(match.value, true, tally)
                    cursor = match.range.last + 1
                }
                scan(withBreak.substring(cursor), false, tally)
            }
        }
    }

    private fun scan(segment: String, isCode: Boolean, tally: Tally) {
        for (match in pieceRegex.findAll(segment)) {
            val piece = match.value
            val first = piece.codePointAt(0)
            when {
                first == ' '.code || first == '\t'.code -> {
                    // Satu spasi menempel pada token berikutnya (gratis).
                    if (piece.length > 1) {
                        val cost = if (tally.o200k) (piece.length + 15) / 16 else (piece.length + 3) / 4
                        tally.add(if (isCode) Bucket.CODE else Bucket.PUNCT, cost)
                    }
                }
                first == '\n'.code || first == '\r'.code ->
                    tally.add(if (isCode) Bucket.CODE else Bucket.PUNCT, 1)
                Character.isDigit(first) -> {
                    val parts = piece.chunked(3)
                    tally.add(if (isCode) Bucket.CODE else Bucket.NUMBER, parts.size, parts)
                }
                Character.isLetter(first) -> addWord(piece, isCode, tally)
                first > 127 -> {
                    val isEmoji = first >= 0x2600 && (first <= 0x27BF || first >= 0x1F000)
                    val cost = if (isEmoji) {
                        val joined = piece.codePointCount(0, piece.length) > 1
                        (if (tally.o200k) 2 else 3) + (if (joined) 1 else 0)
                    } else {
                        1
                    }
                    tally.add(if (isCode) Bucket.CODE else Bucket.SYMBOL, cost, listOf(piece))
                }
                else -> tally.add(if (isCode) Bucket.CODE else Bucket.PUNCT, 1, listOf(piece))
            }
        }
    }

    private fun addWord(word: String, isCode: Boolean, tally: Tally) {
        if (word.any { it.code >= 0x250 }) {
            val cost = if (tally.o200k) ceil(word.length * 0.7).toInt() else word.length
            tally.add(if (isCode) Bucket.CODE else Bucket.SYMBOL, cost.coerceAtLeast(1), listOf(word))
            return
        }
        if (isCode) {
            val size = if (tally.o200k) 7 else 5
            val parts = camelRegex.findAll(word).flatMap { evenSplit(it.value, size).asSequence() }.toList()
            tally.add(Bucket.CODE, parts.size, parts)
            return
        }
        val lower = word.lowercase(Locale.ROOT)
        val indonesian = when {
            lower in indonesianWords || strongIndonesianRegex.matches(lower) -> true
            lower in englishWords -> false
            else -> tally.indonesianLeaning
        }
        val parts = if (indonesian) splitIndonesian(word, tally.o200k) else splitEnglish(word, tally.o200k)
        tally.add(if (indonesian) Bucket.WORD_ID else Bucket.WORD_EN, parts.size, parts)
    }

    private fun evenSplit(word: String, size: Int): List<String> =
        if (word.length <= size) listOf(word) else word.chunked(size)

    private fun splitEnglish(word: String, o200k: Boolean): List<String> {
        if (word.lowercase(Locale.ROOT) in englishWords) return listOf(word)
        val single = if (o200k) 8 else 7
        if (word.length <= single) return listOf(word)
        val size = if (o200k) 7 else 5
        val count = (word.length + size - 1) / size
        return word.chunked((word.length + count - 1) / count)
    }

    private fun splitIndonesian(word: String, o200k: Boolean): List<String> {
        val lower = word.lowercase(Locale.ROOT)
        if (lower in indonesianWords) {
            return if (o200k || word.length <= 4) listOf(word) else evenSplit(word, (word.length + 1) / 2)
        }
        val plainLimit = if (o200k) 7 else 5
        if (word.length <= plainLimit) return listOf(word)

        var start = 0
        var end = word.length
        val head = ArrayList<String>()
        val tail = ArrayList<String>()
        val prefix = prefixes.firstOrNull { lower.startsWith(it) && lower.length - it.length >= 4 }
        if (prefix != null) {
            head.add(word.substring(0, prefix.length))
            start = prefix.length
        }
        val clitic = clitics.firstOrNull { lower.endsWith(it) && end - start - it.length >= 4 }
        if (clitic != null) {
            tail.add(word.substring(end - clitic.length, end))
            end -= clitic.length
        }
        val suffix = listOf("kan", "an").firstOrNull {
            lower.substring(start, end).endsWith(it) && end - start - it.length >= 4
        }
        if (suffix != null) {
            tail.add(0, word.substring(end - suffix.length, end))
            end -= suffix.length
        }

        val root = ArrayList(evenSplit(word.substring(start, end), if (o200k) 8 else 5))
        // Sisa akar pendek menyatu dengan sufiks, mis. "tasi" + "kan".
        if (o200k && root.size > 1 && tail.isNotEmpty() && root.last().length + tail[0].length <= 7) {
            root[root.lastIndex] = root.last() + tail.removeAt(0)
        }
        val parts = ArrayList<String>(head)
        parts.addAll(root)
        parts.addAll(tail)
        val maxParts = if (o200k) 4 else 6
        while (parts.size > maxParts) {
            val last = parts.removeAt(parts.lastIndex)
            parts[parts.lastIndex] = parts.last() + last
        }
        return parts
    }

    fun normalizeModelLabel(rawModel: String): String {
        val s = rawModel.lowercase(Locale.ROOT).replace('_', '-').trim()
        val gpt5 = Regex("gpt[- ]?5").containsMatchIn(s)
        val pro = Regex("\\bpro\\b").containsMatchIn(s)
        val mini = Regex("\\bmini\\b").containsMatchIn(s)
        return when {
            s.contains("deep research") || s.contains("deep-research") -> "Deep Research"
            Regex("\\bo4[- ]?mini\\b").containsMatchIn(s) -> "o4-mini"
            Regex("\\bo3\\b").containsMatchIn(s) -> when {
                pro -> "o3-pro"
                mini -> "mini"
                else -> "o3"
            }
            Regex("\\bnano\\b").containsMatchIn(s) -> "nano"
            mini -> when {
                s.contains("4o") -> "GPT-4o mini"
                s.contains("4.1") -> "GPT-4.1 mini"
                gpt5 -> "GPT-5 mini"
                else -> "mini"
            }
            pro -> "GPT-5 Pro"
            s.contains("thinking") -> if (gpt5) "GPT-5 Thinking" else "Thinking"
            s.contains("4.5") -> "GPT-4.5"
            s.contains("4.1") -> "GPT-4.1"
            s.contains("4o") -> "GPT-4o"
            gpt5 -> "GPT-5"
            Regex("gpt[- ]?3\\.5").containsMatchIn(s) -> "GPT-3.5"
            Regex("gpt[- ]?4\\b").containsMatchIn(s) -> "GPT-4"
            else -> "GPT-4o"
        }
    }

    fun normalizeEffortLabel(rawEffort: String, hasThinkingBlock: Boolean, thinkingSeconds: Int): String {
        val s = rawEffort.lowercase(Locale.ROOT)
        fun has(pattern: String): Boolean = Regex("\\b($pattern)\\b").containsMatchIn(s)
        return when {
            thinkingSeconds >= 20 || has("ekstrem|extreme|extended|max|deep research|pro thinking") -> "Ekstrem"
            hasThinkingBlock || thinkingSeconds > 0 || has("tinggi|high|thinking|reasoning|berpikir") -> "Tinggi"
            has("ringan|rendah|low|light|instant|fast|cepat|mini") -> "Ringan"
            else -> "Sedang"
        }
    }

    fun modelWeight(modelName: String): Double {
        return when (normalizeModelLabel(modelName)) {
            "Deep Research", "GPT-5 Pro" -> 2.80
            "o3", "o3-pro" -> 2.40
            "GPT-5 Thinking", "Thinking" -> 1.75
            "GPT-5", "GPT-4.5" -> 1.35
            "o4-mini" -> 0.95
            "GPT-4o mini", "GPT-4.1 mini", "GPT-5 mini", "mini", "nano" -> 0.35
            else -> 1.00
        }
    }

    fun effortMultiplier(effortLevel: String): Double {
        return when (effortLevel.lowercase(Locale.ROOT)) {
            "ekstrem" -> 2.30
            "tinggi" -> 1.55
            "ringan" -> 0.80
            else -> 1.00
        }
    }

    fun parseTelemetryJson(
        jsonStr: String,
        fallbackModel: String = "GPT-4o",
        fallbackEffort: String = "Sedang",
        mode: String = MODE_O200K
    ): DetectedGptTelemetry {
        val obj = runCatching { JSONObject(jsonStr) }.getOrNull()
            ?: return DetectedGptTelemetry(fallbackModel, fallbackEffort, 0, 0, 0, false)
        val rawModel = obj.optString("model", "").trim()
        val rawEffort = obj.optString("effort", "").trim()
        val hasThinking = obj.optBoolean("hasThinking", false)
        val seconds = obj.optInt("thinkingSeconds", 0).coerceAtLeast(0)
        val context = estimateBpeTokens(obj.optString("allUserText", ""), mode) +
            estimateBpeTokens(obj.optString("allAssistantText", ""), mode)
        return DetectedGptTelemetry(
            modelName = if (rawModel.isNotEmpty()) normalizeModelLabel(rawModel) else fallbackModel,
            effortLevel = if (rawEffort.isNotEmpty() || hasThinking || seconds > 0) {
                normalizeEffortLabel(rawEffort, hasThinking, seconds)
            } else {
                fallbackEffort
            },
            threadContextTokens = context,
            lastAssistantTokens = estimateBpeTokens(obj.optString("lastAssistantText", ""), mode),
            thinkingSeconds = seconds,
            hasThinkingBlock = hasThinking
        )
    }

    fun computeWeightedTurnCost(
        promptTokens: Int,
        priorThreadContextTokens: Int,
        estimatedOutputTokens: Int,
        modelName: String,
        effortLevel: String,
        thinkingSeconds: Int = 0
    ): Int {
        val seconds = thinkingSeconds.coerceIn(0, 3600)
        val hidden = when (effortLevel.lowercase(Locale.ROOT)) {
            "ekstrem" -> maxOf(1400, seconds * 160)
            "tinggi" -> maxOf(650, seconds * 110)
            else -> 0
        }
        val units = priorThreadContextTokens.coerceAtLeast(0) * 0.30 +
            promptTokens.coerceAtLeast(0) +
            estimatedOutputTokens.coerceAtLeast(0) +
            hidden
        return (units * modelWeight(modelName) * effortMultiplier(effortLevel)).roundToInt().coerceAtLeast(1)
    }

    fun snapshot(account: Account): AccountTokenSnapshot {
        val now = System.currentTimeMillis()
        val budget = if (account.tokensBudget > 0) account.tokensBudget else DEFAULT_THREE_HOUR_BUDGET
        val limited = WebViewTelemetrySyncEngine.sanitizeAccountLimitState(
            accountId = account.id,
            isLimitedInDb = account.isLimited,
            resetTsInDb = account.resetTs,
            usedTokensInDb = account.tokensUsed
        )
        val live = WebViewTelemetrySyncEngine.getSnapshot(account.id)
        val windowPassed = account.resetTs in 1L..now
        val healed = account.isLimited && !limited
        val dbUsed = when {
            windowPassed -> 0
            healed && account.tokensUsed >= budget -> 0
            else -> account.tokensUsed
        }
        val liveUsed = if (live != null && (!windowPassed || live.lastUpdatedMs > account.resetTs)) {
            live.sessionUsedTokens
        } else {
            0
        }
        val used = if (limited) budget else maxOf(dbUsed, liveUsed).coerceIn(0, budget)
        return AccountTokenSnapshot(
            usedWeightedTokens = used,
            budgetWeightedTokens = budget,
            remainingWeightedTokens = budget - used,
            usagePercent = ((used * 100.0) / budget).roundToInt().coerceIn(0, 100),
            detectedModel = live?.exactModelName?.takeIf { it.isNotBlank() }
                ?: account.detectedModel.ifBlank { "GPT-4o" },
            detectedEffort = live?.effortLevel?.takeIf { it.isNotBlank() }
                ?: account.detectedEffort.ifBlank { "Sedang" },
            threadContextTokens = live?.contextTokens?.takeIf { it > 0 }
                ?: account.threadContextTokens.coerceAtLeast(0),
            windowHours = account.windowHours.coerceAtLeast(1),
            isLimited = limited || used >= budget
        )
    }

    fun formatCompactTokens(tokens: Int): String {
        return when {
            tokens >= 1_000_000 -> String.format(Locale.US, "%.1fM", tokens / 1_000_000.0)
            tokens >= 1_000 -> String.format(Locale.US, "%.1fk", tokens / 1000.0)
            else -> tokens.toString()
        }
    }
}
