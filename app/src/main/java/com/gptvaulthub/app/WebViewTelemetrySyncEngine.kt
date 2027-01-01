package com.gptvaulthub.app

import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

data class LiveAccountTelemetry(
    val accountId: Long,
    val exactModelName: String,
    val effortLevel: String,
    val contextTokens: Int,
    val sessionUsedTokens: Int,
    val isConfirmedLimited: Boolean,
    val serverResetEpochMs: Long,
    val lastUpdatedMs: Long
)

object WebViewTelemetrySyncEngine {

    private const val HOUR_MS = 3_600_000L
    private const val MAX_RESET_AHEAD_MS = 8L * 24L * HOUR_MS

    private val liveMap = ConcurrentHashMap<Long, LiveAccountTelemetry>()

    private const val TRIGGER =
        "(?:try again|retry|resets?|available again|wait|coba lagi|tersedia lagi|direset|diatur ulang)"
    private const val UNIT = "(?:days?|hari|hours?|hrs?|h|jam|minutes?|mins?|m|menit)\\b"
    private const val DURATION = "((?:(?:\\d{1,3}|an?)\\s*" + UNIT + "[\\s,]*(?:(?:and|dan)\\s+)?)+)"

    private val relativeRegex = Regex(
        "\\b" + TRIGGER + "\\s*(?:(?:in|after|dalam|setelah)\\s+)?" + DURATION,
        RegexOption.IGNORE_CASE
    )
    private val trailingLagiRegex = Regex("\\b" + DURATION + "lagi\\b", RegexOption.IGNORE_CASE)
    private val durationPartRegex = Regex("(\\d{1,3}|\\ban?\\b)\\s*(" + UNIT + ")", RegexOption.IGNORE_CASE)
    private val clockRegex = Regex(
        "\\b" + TRIGGER + "\\s*(?:(?:at|after|on|pada|setelah|pukul|jam|tomorrow|besok)\\s+)*" +
            "(\\d{1,2})(?:[:.](\\d{2}))?(?:\\s*([ap])\\.?m\\b\\.?)?(\\s+(?:tomorrow|besok))?",
        RegexOption.IGNORE_CASE
    )
    private val limitBannerRegex = Regex(
        "reached (?:your|the)[^.\\n]{0,40}limit|usage cap|usage limit|limit reached|too many requests" +
            "|batas[^.\\n]{0,30}tercapai|mencapai batas",
        RegexOption.IGNORE_CASE
    )

    fun updateSnapshot(snapshot: LiveAccountTelemetry) {
        val now = System.currentTimeMillis()
        val stamped = if (snapshot.lastUpdatedMs > 0L) snapshot else snapshot.copy(lastUpdatedMs = now)
        val safe = if (stamped.isConfirmedLimited && stamped.serverResetEpochMs <= 0L) {
            stamped.copy(serverResetEpochMs = now + 3L * HOUR_MS)
        } else {
            stamped
        }
        liveMap.merge(safe.accountId, safe) { old, new ->
            if (new.lastUpdatedMs >= old.lastUpdatedMs) new else old
        }
    }

    fun getSnapshot(accountId: Long): LiveAccountTelemetry? {
        val current = liveMap[accountId] ?: return null
        val now = System.currentTimeMillis()
        if (!current.isConfirmedLimited || current.serverResetEpochMs > now) return current
        val healed = current.copy(
            isConfirmedLimited = false,
            serverResetEpochMs = 0L,
            sessionUsedTokens = 0,
            lastUpdatedMs = now
        )
        liveMap[accountId] = healed
        return healed
    }

    fun clearAccount(accountId: Long) {
        liveMap.remove(accountId)
    }

    /** Mengembalikan status limit efektif; false berarti akun sudah boleh dipakai lagi. */
    fun sanitizeAccountLimitState(
        accountId: Long,
        isLimitedInDb: Boolean,
        resetTsInDb: Long,
        usedTokensInDb: Int
    ): Boolean {
        val now = System.currentTimeMillis()
        val live = getSnapshot(accountId)
        if (live != null && live.isConfirmedLimited) return true
        if (!isLimitedInDb) return false
        if (resetTsInDb <= now || resetTsInDb > now + MAX_RESET_AHEAD_MS) return false
        return usedTokensInDb != 0
    }

    fun looksLimited(pageText: String): Boolean = limitBannerRegex.containsMatchIn(pageText)

    fun parseLimitResetEpochMs(pageText: String, defaultWindowHours: Int = 3): Long {
        val now = System.currentTimeMillis()
        val fallback = now + defaultWindowHours.coerceAtLeast(1) * HOUR_MS
        val text = pageText.replace('\u00A0', ' ').replace('\u202F', ' ')

        val relative = relativeRegex.find(text) ?: trailingLagiRegex.find(text)
        if (relative != null) {
            val delta = durationMs(relative.groupValues[1])
            if (delta in 1L..MAX_RESET_AHEAD_MS) return now + delta
        }

        for (match in clockRegex.findAll(text)) {
            val minuteText = match.groupValues[2]
            val meridiem = match.groupValues[3].lowercase()
            if (minuteText.isEmpty() && meridiem.isEmpty()) continue
            var hour = match.groupValues[1].toInt()
            val minute = if (minuteText.isEmpty()) 0 else minuteText.toInt()
            if (meridiem.isNotEmpty()) {
                if (hour !in 1..12) continue
                hour = hour % 12 + if (meridiem == "p") 12 else 0
            }
            if (hour > 23 || minute > 59) continue
            val target = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val saysTomorrow = match.value.contains("tomorrow", true) || match.value.contains("besok", true)
            if (saysTomorrow || target.timeInMillis <= now) target.add(Calendar.DAY_OF_MONTH, 1)
            return target.timeInMillis
        }
        return fallback
    }

    private fun durationMs(phrase: String): Long {
        var total = 0L
        for (part in durationPartRegex.findAll(phrase)) {
            val amount = part.groupValues[1].toLongOrNull() ?: 1L
            val unit = part.groupValues[2].lowercase()
            val unitMs = when {
                unit.startsWith("d") || unit == "hari" -> 24L * HOUR_MS
                unit.startsWith("h") || unit == "jam" -> HOUR_MS
                else -> 60_000L
            }
            total += amount * unitMs
        }
        return total
    }
}
