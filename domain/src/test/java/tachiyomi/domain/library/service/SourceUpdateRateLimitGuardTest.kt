package tachiyomi.domain.library.service

import io.kotest.matchers.longs.shouldBeBetween
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.random.Random

class SourceUpdateRateLimitGuardTest {

    @Test
    fun `adds zero delay when unconfigured and source has not rate-limited`() {
        val guard = SourceUpdateRateLimitGuard(
            baseDelayRangeMs = 0L..0L,
            random = Random(42),
        )

        guard.nextInterRequestDelayMs(0) shouldBe 0L
        guard.nextInterRequestDelayMs(1) shouldBe 0L
        guard.nextInterRequestDelayMs(50) shouldBe 0L
        guard.rateLimitTriggered shouldBe false
        guard.isCircuitBroken shouldBe false
    }

    @Test
    fun `respects configured base jitter range after first manga`() {
        val guard = SourceUpdateRateLimitGuard(
            baseDelayRangeMs = 500L..1_500L,
            random = Random(42),
        )

        guard.nextInterRequestDelayMs(0) shouldBe 0L
        repeat(20) { idx ->
            guard.nextInterRequestDelayMs(idx + 1).shouldBeBetween(500L, 1_500L)
        }
    }

    @Test
    fun `retries once with exponential backoff and activates cooldown spacing after rate limit`() {
        val guard = SourceUpdateRateLimitGuard(
            baseDelayRangeMs = 0L..0L,
            cooldownDelayRangeMs = 1_500L..3_000L,
            initialBackoffMs = 5_000L,
            maxRetriesPerManga = 1,
            maxConsecutiveRateLimitFailures = 5,
            random = Random(7),
        )

        val firstDecision = guard.onRateLimitError(attempt = 0)
            .shouldBeInstanceOf<SourceUpdateRateLimitGuard.RateLimitDecision.RetryAfter>()
        firstDecision.delayMs.shouldBeBetween(5_000L, 6_500L)
        guard.rateLimitTriggered shouldBe true

        // Subsequent manga in the same source now use gentle cooldown spacing
        guard.nextInterRequestDelayMs(1).shouldBeBetween(1_500L, 3_000L)

        // Second rate-limit error backs off further (10s + jitter)
        val secondDecision = guard.onRateLimitError(attempt = 0)
            .shouldBeInstanceOf<SourceUpdateRateLimitGuard.RateLimitDecision.RetryAfter>()
        secondDecision.delayMs.shouldBeBetween(10_000L, 11_500L)
    }

    @Test
    fun `circuit breaker trips after consecutive rate-limit failures and resets on success or non-rate-limit error`() {
        val guard = SourceUpdateRateLimitGuard(
            maxRetriesPerManga = 1,
            maxConsecutiveRateLimitFailures = 3,
            random = Random(1),
        )

        // 2 failures, then a success -> resets counter
        guard.onRateLimitError(attempt = 1) shouldBe SourceUpdateRateLimitGuard.RateLimitDecision.GiveUp(circuitBroken = false)
        guard.onRateLimitError(attempt = 1) shouldBe SourceUpdateRateLimitGuard.RateLimitDecision.GiveUp(circuitBroken = false)
        guard.consecutiveRateLimitFailures shouldBe 2
        guard.onSuccess()
        guard.consecutiveRateLimitFailures shouldBe 0
        guard.isCircuitBroken shouldBe false

        // Non-rate-limit error also resets consecutive rate-limit streak
        guard.onRateLimitError(attempt = 1)
        guard.onNonRateLimitError()
        guard.consecutiveRateLimitFailures shouldBe 0

        // 3 consecutive give-ups trip the circuit breaker
        guard.onRateLimitError(attempt = 1) shouldBe SourceUpdateRateLimitGuard.RateLimitDecision.GiveUp(circuitBroken = false)
        guard.onRateLimitError(attempt = 1) shouldBe SourceUpdateRateLimitGuard.RateLimitDecision.GiveUp(circuitBroken = false)
        guard.onRateLimitError(attempt = 1) shouldBe SourceUpdateRateLimitGuard.RateLimitDecision.GiveUp(circuitBroken = true)
        guard.isCircuitBroken shouldBe true
    }

    @Test
    fun `detects 429 503 rate-limit and cloudflare errors while ignoring 404 and normal errors`() {
        SourceUpdateRateLimitGuard.isRateLimitError(IOException("HTTP error 429")) shouldBe true
        SourceUpdateRateLimitGuard.isRateLimitError(IOException("429 Too Many Requests")) shouldBe true
        SourceUpdateRateLimitGuard.isRateLimitError(IOException("HTTP error 503")) shouldBe true
        SourceUpdateRateLimitGuard.isRateLimitError(IOException("Failed to bypass Cloudflare")) shouldBe true
        SourceUpdateRateLimitGuard.isRateLimitError(
            RuntimeException("Outer", IOException("Rate limit exceeded")),
        ) shouldBe true

        SourceUpdateRateLimitGuard.isRateLimitError(IOException("HTTP error 404")) shouldBe false
        SourceUpdateRateLimitGuard.isRateLimitError(IOException("Connection timed out")) shouldBe false
        SourceUpdateRateLimitGuard.isRateLimitError(IllegalStateException("No chapters found")) shouldBe false
    }
}
