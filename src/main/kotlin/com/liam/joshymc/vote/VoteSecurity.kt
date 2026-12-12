package com.liam.joshymc.vote

import java.security.MessageDigest

/**
 * Issue #1628: the security rules for inbound votes, Bukkit-free so the regression checks
 * (`scripts/VoteSecurityCheck.kt`) can run them without a server.
 *
 * A vote grants money, claim blocks and items, so a listener only ever starts with a credential
 * nobody else can know. The old bundled defaults (`change-me-to-a-random-string` for the HTTP
 * key, `change-me-to-a-long-random-string` for the Votifier v2 token) are public in the JAR and
 * on GitHub, so they are refused like a blank value. Nothing here ever returns or logs a secret.
 */
object VoteSecurity {

    /** Shortest accepted HTTP key / Votifier token. */
    const val MIN_SECRET_LENGTH = 16

    /** Longest accepted secret; anything longer is a paste mistake, not a key. */
    const val MAX_SECRET_LENGTH = 512

    /** Fewest different characters a secret must contain ("aaaa…", "abab…" are refused). */
    const val MIN_DISTINCT_CHARS = 8

    /** Every value JoshyMC ever shipped as a default, plus the obvious template words. */
    private val KNOWN_PLACEHOLDERS = setOf(
        "change-me-to-a-random-string",
        "change-me-to-a-long-random-string",
    )

    private val PLACEHOLDER_MARKERS = listOf(
        "change-me", "changeme", "change_me", "placeholder", "your-secret", "your_secret",
        "yoursecret", "your-key", "your_key", "your-token", "your_token", "replace-me",
        "replace_me", "replaceme", "example", "insert-", "<", ">",
    )

    private val WEAK_WORDS = setOf(
        "secret", "password", "default", "token", "key", "vote", "votes", "voting", "votifier",
        "joshymc", "minecraft", "admin", "letmein", "qwerty",
    )

    enum class Problem(val describe: String) {
        BLANK("is empty"),
        PLACEHOLDER("is a placeholder / publicly known default"),
        TOO_SHORT("is shorter than $MIN_SECRET_LENGTH characters"),
        TOO_LONG("is longer than $MAX_SECRET_LENGTH characters"),
        INVALID_CHARACTERS("contains spaces or control characters"),
        PREDICTABLE("is too predictable (repeated characters, a sequence or a common word)"),
    }

    /** Null when [secret] is acceptable, otherwise why it isn't. Never echoes the value. */
    fun problem(secret: String?): Problem? {
        if (secret == null || secret.isBlank()) return Problem.BLANK
        val lower = secret.lowercase()
        if (lower in KNOWN_PLACEHOLDERS || PLACEHOLDER_MARKERS.any { lower.contains(it) }) return Problem.PLACEHOLDER
        if (secret.any { it.isWhitespace() || it.isISOControl() }) return Problem.INVALID_CHARACTERS
        if (secret.length > MAX_SECRET_LENGTH) return Problem.TOO_LONG
        if (secret.length < MIN_SECRET_LENGTH) return Problem.TOO_SHORT
        if (secret.toSet().size < MIN_DISTINCT_CHARS) return Problem.PREDICTABLE
        if (isSequenceLike(secret)) return Problem.PREDICTABLE
        val stripped = lower.filter { it.isLetter() }
        if (stripped.isNotEmpty() && WEAK_WORDS.any { word -> stripped.replace(word, "").isEmpty() }) return Problem.PREDICTABLE
        return null
    }

    fun isSecure(secret: String?): Boolean = problem(secret) == null

    /** "1234567890abcdef", "abcdefghijklmnop", "zyxwvu…": most neighbours differ by 0 or 1. */
    private fun isSequenceLike(secret: String): Boolean {
        if (secret.length < 2) return true
        var steady = 0
        for (i in 1 until secret.length) {
            val diff = secret[i] - secret[i - 1]
            if (diff in -1..1 || (secret[i - 1] == '9' && secret[i] == '0') || (secret[i - 1] == '0' && secret[i] == '9')) steady++
        }
        return steady * 10 >= (secret.length - 1) * 8
    }

    /**
     * Constant-time comparison of a configured secret with what a client sent. Both sides are
     * hashed first so neither the content nor the length of the secret leaks through timing.
     */
    fun secretsMatch(expected: String, provided: String?): Boolean {
        if (provided == null) return false
        val sha = MessageDigest.getInstance("SHA-256")
        val a = sha.digest(expected.toByteArray(Charsets.UTF_8))
        val b = MessageDigest.getInstance("SHA-256").digest(provided.toByteArray(Charsets.UTF_8))
        return MessageDigest.isEqual(a, b)
    }

    // ── Listener decisions ──────────────────────────────────────────

    sealed interface ListenerDecision {
        /** Bind the listener. */
        data object Start : ListenerDecision
        /** The admin hasn't enabled it: no port is bound, nothing to warn about. */
        data object Disabled : ListenerDecision
        /** Enabled, but the credential is unusable: fail closed, no port is bound. */
        data class Refused(val problem: Problem) : ListenerDecision
    }

    /** Whether the HTTP vote callback may bind its port. */
    fun httpListener(enabled: Boolean, secretKey: String?): ListenerDecision {
        if (!enabled) return ListenerDecision.Disabled
        val problem = problem(secretKey) ?: return ListenerDecision.Start
        return ListenerDecision.Refused(problem)
    }

    data class TokenFilter(
        /** Usable v2 tokens by service name. */
        val accepted: Map<String, String>,
        /** Refused tokens by service name (never the value). */
        val rejected: Map<String, Problem>,
    )

    /** Splits configured Votifier v2 tokens into usable ones and refused ones. */
    fun filterTokens(tokens: Map<String, String?>): TokenFilter {
        val accepted = LinkedHashMap<String, String>()
        val rejected = LinkedHashMap<String, Problem>()
        for ((name, value) in tokens) {
            val problem = problem(value)
            if (problem == null) accepted[name] = value!! else rejected[name] = problem
        }
        return TokenFilter(accepted, rejected)
    }

    /**
     * Config migration for installs from before issue #1628 (no `voting.http-listener.enabled`
     * key yet). Returns the value to write, or null when the key already exists (never touched).
     * An install whose existing key is secure keeps its working HTTP callback; one still on a
     * blank/placeholder/weak key gets `false` (fail closed) and a warning.
     */
    fun httpListenerMigration(hasEnabledKey: Boolean, existingSecretKey: String?): Boolean? {
        if (hasEnabledKey) return null
        return isSecure(existingSecretKey)
    }

    // ── Request fields ───────────────────────────────────────────────

    /** Java names (3-16, letters/digits/_) plus Floodgate/Bedrock prefixes; bounded length. */
    private val USERNAME = Regex("^[A-Za-z0-9_.*\\-]{1,32}$")

    const val MAX_SERVICE_LENGTH = 64

    fun validUsername(name: String?): Boolean = name != null && USERNAME.matches(name)

    /** Strips control characters and caps the vote site name, which is stored and logged. */
    fun cleanService(service: String?): String {
        val cleaned = service.orEmpty().filter { !it.isISOControl() }.trim().take(MAX_SERVICE_LENGTH)
        return cleaned.ifBlank { "Unknown" }
    }
}

/**
 * Remembers vote fingerprints for [ttlMillis] so the same vote delivered twice (a replayed
 * Votifier v1 block, an HTTP callback retried or replayed) is processed once. Bounded:
 * the oldest entries are dropped past [maxEntries]. Thread-safe.
 */
class VoteReplayGuard(
    private val ttlMillis: Long,
    private val maxEntries: Int = 10_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val seen = LinkedHashMap<String, Long>()

    /** True the first time [fingerprint] is seen inside the window, false for a repeat. */
    @Synchronized
    fun firstSeen(fingerprint: String): Boolean {
        val now = clock()
        val iterator = seen.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now - entry.value >= ttlMillis) iterator.remove() else break
        }
        if (seen.containsKey(fingerprint)) return false
        seen[fingerprint] = now
        while (seen.size > maxEntries) seen.remove(seen.keys.first())
        return true
    }

    @Synchronized
    fun size(): Int = seen.size
}

/**
 * Counts failed authentications per remote address. After [maxFailures] inside [windowMillis]
 * the address is refused (HTTP 429) until the window passes, so a key can't be guessed by
 * brute force and invalid floods stay cheap. Bounded to [maxTracked] addresses. Thread-safe.
 */
class VoteFailureLimiter(
    private val maxFailures: Int = 10,
    private val windowMillis: Long = 10 * 60_000L,
    private val maxTracked: Int = 4_096,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Window(var startedAt: Long, var failures: Int)

    private val windows = LinkedHashMap<String, Window>()

    @Synchronized
    fun isBlocked(address: String): Boolean {
        val window = windows[address] ?: return false
        if (clock() - window.startedAt >= windowMillis) {
            windows.remove(address)
            return false
        }
        return window.failures >= maxFailures
    }

    /** Records a failure; returns true when it is the first one of a new window (worth logging). */
    @Synchronized
    fun recordFailure(address: String): Boolean {
        val now = clock()
        val window = windows[address]
        if (window == null || now - window.startedAt >= windowMillis) {
            windows.remove(address)
            windows[address] = Window(now, 1)
            while (windows.size > maxTracked) windows.remove(windows.keys.first())
            return true
        }
        window.failures++
        return false
    }
}
