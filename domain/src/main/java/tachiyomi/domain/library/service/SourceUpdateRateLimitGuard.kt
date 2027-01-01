package tachiyomi.domain.library.service

import kotlin.random.Random

// KMK -->
/**
 * Per-source adaptive pacing, retry backoff, and circuit breaker for library updates.
 *
 * - Adds zero overhead when [baseDelayRangeMs] is `0..0` and the source does not rate-limit.
 * - On a rate-limit / anti-bot throttle error (HTTP 429, 503, Cloudflare bypass failure), backs off
 *   exponentially with jitter, retries the manga once, and enables a gentle per-source cooldown
 *   spacing for remaining manga in that source.
 * - Trips a per-source circuit breaker after [maxConsecutiveRateLimitFailures] consecutive
 *   rate-limit failures so one throttling source does not get the user's IP banned while other
 *   sources continue updating normally.
 */
class SourceUpdateRateLimitGuard(
    private val baseDelayRangeMs: LongRange = 0L..0L,
    private val cooldownDelayRangeMs: LongRange = DEFAULT_COOLDOWN_DELAY_MS,
    private val initialBackoffMs: Long = DEFAULT_INITIAL_BACKOFF_MS,
    private val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
    private val maxRetriesPerManga: Int = DEFAULT_MAX_RETRIES_PER_MANGA,
    private val maxConsecutiveRateLimitFailures: Int = DEFAULT_MAX_CONSECUTIVE_FAILURES,
    private val random: Random = Random.Default,
) {
    var rateLimitTriggered: Boolean = false
        private set

    var isCircuitBroken: Boolean = false
        private set

    var consecutiveRateLimitFailures: Int = 0
        private set

    private var backoffLevel: Int = 0

    sealed interface RateLimitDecision {
        data class RetryAfter(val delayMs: Long) : RateLimitDecision
        data class GiveUp(val circuitBroken: Boolean) : RateLimitDecision
    }

    /**
     * Returns how long to wait before fetching the [mangaIndex]-th manga in this source.
     * Never delays the first manga (`mangaIndex == 0`).
     */
    fun nextInterRequestDelayMs(mangaIndex: Int): Long {
        if (mangaIndex <= 0) return 0L

        val minMs = if (rateLimitTriggered) {
            maxOf(baseDelayRangeMs.first, cooldownDelayRangeMs.first)
        } else {
            baseDelayRangeMs.first
        }
        val maxMs = if (rateLimitTriggered) {
            maxOf(baseDelayRangeMs.last, cooldownDelayRangeMs.last)
        } else {
            baseDelayRangeMs.last
        }

        if (maxMs <= 0L) return 0L
        return if (maxMs <= minMs) minMs else random.nextLong(minMs, maxMs + 1L)
    }

    fun onSuccess() {
        consecutiveRateLimitFailures = 0
        if (backoffLevel > 0) {
            backoffLevel--
        }
    }

    fun onNonRateLimitError() {
        consecutiveRateLimitFailures = 0
    }

    fun onRateLimitError(attempt: Int): RateLimitDecision {
        rateLimitTriggered = true
        if (attempt < maxRetriesPerManga) {
            val baseBackoff = (initialBackoffMs shl backoffLevel.coerceAtMost(MAX_BACKOFF_SHIFT))
                .coerceAtMost(maxBackoffMs)
            val jitter = random.nextLong(0L, BACKOFF_JITTER_MAX_MS + 1L)
            backoffLevel = (backoffLevel + 1).coerceAtMost(MAX_BACKOFF_SHIFT)
            return RateLimitDecision.RetryAfter(baseBackoff + jitter)
        }

        consecutiveRateLimitFailures++
        if (consecutiveRateLimitFailures >= maxConsecutiveRateLimitFailures) {
            isCircuitBroken = true
        }
        return RateLimitDecision.GiveUp(circuitBroken = isCircuitBroken)
    }

    companion object {
        val DEFAULT_COOLDOWN_DELAY_MS: LongRange = 1_500L..3_000L
        const val DEFAULT_INITIAL_BACKOFF_MS: Long = 5_000L
        const val DEFAULT_MAX_BACKOFF_MS: Long = 40_000L
        const val DEFAULT_MAX_RETRIES_PER_MANGA: Int = 1
        const val DEFAULT_MAX_CONSECUTIVE_FAILURES: Int = 5
        private const val MAX_BACKOFF_SHIFT: Int = 3
        private const val BACKOFF_JITTER_MAX_MS: Long = 1_500L

        private val RATE_LIMIT_HTTP_CODE_REGEX = Regex("\\b(429|503)\\b")

        fun isRateLimitError(throwable: Throwable): Boolean {
            var current: Throwable? = throwable
            var depth = 0
            while (current != null && depth < 6) {
                val className = current::class.java.simpleName.lowercase()
                if ("cloudflare" in className || "ratelimit" in className) {
                    return true
                }
                val msg = current.message?.lowercase().orEmpty()
                if (msg.isNotEmpty()) {
                    if (
                        "too many requests" in msg ||
                        "rate limit" in msg ||
                        "ratelimit" in msg ||
                        "cloudflare" in msg ||
                        "cf-mitigated" in msg ||
                        "http error 429" in msg ||
                        "http error 503" in msg ||
                        "service unavailable" in msg ||
                        ("http" in msg && RATE_LIMIT_HTTP_CODE_REGEX.containsMatchIn(msg))
                    ) {
                        return true
                    }
                }
                val next = current.cause
                if (next === current) break
                current = next
                depth++
            }
            return false
        }
    }
}
// KMK <--
