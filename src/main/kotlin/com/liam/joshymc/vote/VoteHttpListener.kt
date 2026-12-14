package com.liam.joshymc.vote

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.logging.Logger

/**
 * Issue #1628: the optional HTTP vote callback (`GET|POST /vote`), Bukkit-free so the
 * regression checks can bind it on a loopback port and send real requests.
 *
 * Only constructed after [VoteSecurity.httpListener] returned Start, so [secretKey] is always a
 * secure key. Every request is authenticated (constant time) **before** anything else is read
 * into the vote; failures are rate limited per address; request size is bounded; handlers run on
 * a small bounded pool (never the dispatcher thread), and each one gets [requestDeadlineMillis]
 * to finish (request line, headers and body included), after which its connection is closed, so
 * slow or stalled clients can't hold the workers; the same vote inside [replayWindowMillis] is
 * answered but not processed again. The key is never logged.
 *
 * The key may be sent as the `X-Vote-Key` header (preferred: it stays out of URLs and access
 * logs), as a `key` form field in a POST body, or as the `key` query parameter (what older vote
 * sites support).
 */
class VoteHttpListener(
    private val bindAddress: String?,
    private val port: Int,
    private val secretKey: String,
    private val logger: Logger,
    private val replayWindowMillis: Long = DEFAULT_REPLAY_WINDOW_MILLIS,
    private val requestDeadlineMillis: Long = DEFAULT_REQUEST_DEADLINE_MILLIS,
    private val limiter: VoteFailureLimiter = VoteFailureLimiter(),
    private val onVote: (username: String, service: String) -> Unit,
) {
    private var server: HttpServer? = null
    private var executor: ThreadPoolExecutor? = null
    private var watchdog: ScheduledThreadPoolExecutor? = null
    private val replayGuard = VoteReplayGuard(replayWindowMillis)

    /** Binds and starts; returns the bound address. Throws when the port can't be bound. */
    fun start(): InetSocketAddress {
        val address = if (bindAddress.isNullOrBlank()) InetSocketAddress(port) else InetSocketAddress(bindAddress, port)
        val http = HttpServer.create(address, 16)
        http.createContext(PATH) { exchange -> handle(exchange) }
        // core == max: a ThreadPoolExecutor only grows past its core size once the queue is full,
        // so a core of 1 would really mean one worker. Idle workers still time out.
        val pool = ThreadPoolExecutor(
            MAX_WORKERS, MAX_WORKERS, 30, TimeUnit.SECONDS, ArrayBlockingQueue(MAX_QUEUED),
            { r -> Thread(r, "JoshyMC-Vote-HTTP").also { it.isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy(),
        )
        pool.allowCoreThreadTimeOut(true)
        val timer = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "JoshyMC-Vote-HTTP-Deadline").also { it.isDaemon = true } }
        timer.removeOnCancelPolicy = true
        http.executor = Executor { task -> pool.execute(withDeadline(task, timer)) }
        http.start()
        server = http
        executor = pool
        watchdog = timer
        return http.address
    }

    fun stop() {
        server?.stop(0)
        server = null
        executor?.shutdownNow()
        executor = null
        watchdog?.shutdownNow()
        watchdog = null
    }

    /**
     * Runs one exchange (the JDK server reads the request line and headers inside it) with a
     * deadline. Past it the worker is interrupted, which closes the connection's channel and
     * unblocks the read. The lock makes sure an interrupt can't land after the task ended and
     * leak into the next request on the same worker.
     */
    private fun withDeadline(task: Runnable, timer: ScheduledThreadPoolExecutor): Runnable = Runnable {
        val worker = Thread.currentThread()
        val lock = Any()
        var running = true
        val timeout = timer.schedule({ synchronized(lock) { if (running) worker.interrupt() } }, requestDeadlineMillis, TimeUnit.MILLISECONDS)
        try {
            task.run()
        } finally {
            synchronized(lock) { running = false }
            timeout.cancel(false)
            Thread.interrupted()
        }
    }

    private fun handle(exchange: HttpExchange) {
        try {
            val remote = exchange.remoteAddress?.address?.hostAddress ?: "unknown"
            val method = exchange.requestMethod.uppercase()
            if (method != "GET" && method != "POST") return respond(exchange, 405, "Method not allowed")
            if (exchange.requestURI.rawPath != PATH) return respond(exchange, 404, "Not found")
            if (limiter.isBlocked(remote)) return respond(exchange, 429, "Too many failed requests")

            val rawQuery = exchange.requestURI.rawQuery.orEmpty()
            if (rawQuery.length > MAX_QUERY_LENGTH) return respond(exchange, 414, "Request too large")

            val headers = exchange.requestHeaders
            if (headers.getFirst("Transfer-Encoding") != null) return respond(exchange, 411, "Length required")
            val declaredLength = headers.getFirst("Content-Length")?.trim()?.toLongOrNull() ?: 0L
            if (declaredLength < 0 || declaredLength > MAX_BODY_BYTES) return respond(exchange, 413, "Request too large")
            val body = if (declaredLength > 0) readBounded(exchange, declaredLength.toInt()) ?: return respond(exchange, 413, "Request too large") else ""

            val params = HashMap<String, String>()
            params.putAll(parseForm(rawQuery))
            val contentType = headers.getFirst("Content-Type").orEmpty().lowercase()
            if (method == "POST" && contentType.startsWith("application/x-www-form-urlencoded")) params.putAll(parseForm(body))

            // Authenticate before anything else in the request is used.
            val providedKey = headers.getFirst(KEY_HEADER) ?: params["key"]
            if (!VoteSecurity.secretsMatch(secretKey, providedKey)) {
                if (limiter.recordFailure(remote)) logger.warning("[Vote] Rejected an HTTP vote with a missing or wrong key from $remote.")
                return respond(exchange, 403, "Forbidden")
            }

            val username = params["username"]
            if (!VoteSecurity.validUsername(username)) return respond(exchange, 400, "Invalid username")
            val service = VoteSecurity.cleanService(params["service"])

            if (!replayGuard.firstSeen("http|${username!!.lowercase()}|${service.lowercase()}")) {
                return respond(exchange, 200, "Vote already registered")
            }
            onVote(username, service)
            respond(exchange, 200, "Vote registered")
        } catch (e: Exception) {
            logger.warning("[Vote] Error handling an HTTP vote request: ${e.javaClass.simpleName}")
            try { respond(exchange, 500, "Internal error") } catch (_: Exception) {}
        } finally {
            exchange.close()
        }
    }

    /** Reads exactly [length] bytes, or null if the body is larger than declared or the limit. */
    private fun readBounded(exchange: HttpExchange, length: Int): String? {
        val input = exchange.requestBody
        val buffer = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(buffer, read, length - read)
            if (n == -1) break
            read += n
        }
        if (input.read() != -1) return null
        return String(buffer, 0, read, Charsets.UTF_8)
    }

    private fun respond(exchange: HttpExchange, status: Int, message: String) {
        val bytes = message.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
        try {
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        } catch (_: IOException) {
        }
    }

    companion object {
        const val PATH = "/vote"
        const val KEY_HEADER = "X-Vote-Key"
        const val MAX_QUERY_LENGTH = 2048
        const val MAX_BODY_BYTES = 4096
        const val MAX_WORKERS = 4
        const val MAX_QUEUED = 64
        const val DEFAULT_REPLAY_WINDOW_MILLIS = 10 * 60_000L
        const val DEFAULT_REQUEST_DEADLINE_MILLIS = 10_000L

        fun parseForm(raw: String): Map<String, String> {
            if (raw.isBlank()) return emptyMap()
            val out = HashMap<String, String>()
            for (pair in raw.split("&")) {
                val parts = pair.split("=", limit = 2)
                if (parts.size != 2) continue
                val name = try { URLDecoder.decode(parts[0], Charsets.UTF_8) } catch (_: IllegalArgumentException) { continue }
                val value = try { URLDecoder.decode(parts[1], Charsets.UTF_8) } catch (_: IllegalArgumentException) { continue }
                out.putIfAbsent(name, value)
            }
            return out
        }
    }
}
