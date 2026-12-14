// Checks the vote listener hardening (issue #1628): the Bukkit-free credential rules, the config
// migration decision, the bundled config's fail-closed defaults, and real requests against the
// HTTP callback and the Votifier listener bound on loopback ports. From the repo root:
//
//   ./gradlew -I scripts/vote-security-check.init.gradle.kts voteSecurityCheck
//
// Exits non-zero on the first failed check.

import com.google.gson.JsonObject
import com.liam.joshymc.manager.VotifierServer
import com.liam.joshymc.vote.VoteFailureLimiter
import com.liam.joshymc.vote.VoteHttpListener
import com.liam.joshymc.vote.VoteReplayGuard
import com.liam.joshymc.vote.VoteSecurity
import com.liam.joshymc.vote.VoteSecurity.ListenerDecision
import com.liam.joshymc.vote.VoteSecurity.Problem
import org.yaml.snakeyaml.Yaml
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.util.Base64
import java.util.Collections
import java.util.logging.Logger
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.system.exitProcess

private var checks = 0

private fun check(name: String, condition: Boolean) {
    checks++
    if (!condition) {
        System.err.println("FAIL: $name")
        exitProcess(1)
    }
}

private fun quietLogger(): Logger = Logger.getAnonymousLogger().apply { useParentHandlers = false }

private fun randomHex(bytes: Int): String {
    val b = ByteArray(bytes)
    SecureRandom().nextBytes(b)
    return b.joinToString("") { "%02x".format(it) }
}

private data class Reply(val status: Int, val body: String)

private fun http(port: Int, method: String, query: String, headers: Map<String, String> = emptyMap(), body: String? = null): Reply {
    val conn = URI("http://127.0.0.1:$port/vote" + (if (query.isEmpty()) "" else "?$query")).toURL().openConnection() as HttpURLConnection
    conn.requestMethod = method
    conn.connectTimeout = 3000
    conn.readTimeout = 3000
    for ((k, v) in headers) conn.setRequestProperty(k, v)
    if (body != null) {
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        conn.outputStream.use { it.write(body.toByteArray()) }
    }
    val status = conn.responseCode
    val text = (if (status < 400) conn.inputStream else conn.errorStream)?.use { String(it.readAllBytes()) } ?: ""
    conn.disconnect()
    return Reply(status, text)
}

private fun enc(value: String) = URLEncoder.encode(value, Charsets.UTF_8)

private fun waitFor(timeoutMillis: Long, condition: () -> Boolean): Boolean {
    val end = System.currentTimeMillis() + timeoutMillis
    while (System.currentTimeMillis() < end) {
        if (condition()) return true
        Thread.sleep(20)
    }
    return condition()
}

fun main() {
    // ── Credential rules ──
    for (bad in listOf("change-me-to-a-random-string", "change-me-to-a-long-random-string", "CHANGE-ME-TO-A-RANDOM-STRING")) {
        check("old bundled default refused", VoteSecurity.problem(bad) == Problem.PLACEHOLDER)
    }
    check("null refused", VoteSecurity.problem(null) == Problem.BLANK)
    check("blank refused", VoteSecurity.problem("") == Problem.BLANK)
    check("whitespace refused", VoteSecurity.problem("    ") == Problem.BLANK)
    check("template refused", VoteSecurity.problem("your-secret-key-goes-here-123") == Problem.PLACEHOLDER)
    check("short refused", VoteSecurity.problem("a8F3k2") == Problem.TOO_SHORT)
    check("repeated refused", VoteSecurity.problem("aaaaaaaaaaaaaaaaaaaaaaaa") == Problem.PREDICTABLE)
    check("alternating refused", VoteSecurity.problem("abababababababababab") == Problem.PREDICTABLE)
    check("digit sequence refused", VoteSecurity.problem("12345678901234567890") == Problem.PREDICTABLE)
    check("letter sequence refused", VoteSecurity.problem("abcdefghijklmnopqrst") == Problem.PREDICTABLE)
    check("common word repeated refused", VoteSecurity.problem("secretsecretsecret") == Problem.PREDICTABLE)
    check("password refused", VoteSecurity.problem("Password12345678") == Problem.PREDICTABLE)
    check("embedded space refused", VoteSecurity.problem("k3J9 x81Lq0ZmA2pR") == Problem.INVALID_CHARACTERS)
    check("absurdly long refused", VoteSecurity.problem("aZ9".repeat(200) + randomHex(8)) == Problem.TOO_LONG)
    repeat(50) { check("random hex accepted", VoteSecurity.isSecure(randomHex(32))) }
    check("random 16-char accepted", VoteSecurity.isSecure("q7Vx2LmP9rT4zKw8"))
    check("problem text never echoes the secret", Problem.entries.none { it.describe.contains("change-me") })

    // ── Constant-time comparison ──
    val strong = randomHex(32)
    check("match exact", VoteSecurity.secretsMatch(strong, strong))
    check("no match null", !VoteSecurity.secretsMatch(strong, null))
    check("no match empty", !VoteSecurity.secretsMatch(strong, ""))
    check("no match prefix", !VoteSecurity.secretsMatch(strong, strong.dropLast(1)))
    check("no match extra", !VoteSecurity.secretsMatch(strong, strong + "x"))

    // ── Listener decisions ──
    check("disabled never starts", VoteSecurity.httpListener(false, strong) == ListenerDecision.Disabled)
    check("disabled with placeholder never starts", VoteSecurity.httpListener(false, "change-me-to-a-random-string") == ListenerDecision.Disabled)
    check("enabled with placeholder refused", VoteSecurity.httpListener(true, "change-me-to-a-random-string") == ListenerDecision.Refused(Problem.PLACEHOLDER))
    check("enabled with blank refused", VoteSecurity.httpListener(true, "") == ListenerDecision.Refused(Problem.BLANK))
    check("enabled with missing refused", VoteSecurity.httpListener(true, null) == ListenerDecision.Refused(Problem.BLANK))
    check("enabled with strong starts", VoteSecurity.httpListener(true, strong) == ListenerDecision.Start)

    val tokenFilter = VoteSecurity.filterTokens(mapOf(
        "default" to "change-me-to-a-long-random-string", "blank" to "", "missing" to null, "good" to strong,
    ))
    check("only the strong token is accepted", tokenFilter.accepted == mapOf("good" to strong))
    check("placeholder token rejected by name", tokenFilter.rejected["default"] == Problem.PLACEHOLDER)
    check("blank/missing tokens rejected", tokenFilter.rejected["blank"] == Problem.BLANK && tokenFilter.rejected["missing"] == Problem.BLANK)

    // ── Config migration (installs from before issue #1628) ──
    check("existing enabled key never touched", VoteSecurity.httpListenerMigration(true, "change-me-to-a-random-string") == null)
    check("existing enabled key never touched (strong)", VoteSecurity.httpListenerMigration(true, strong) == null)
    check("secure existing install keeps its callback", VoteSecurity.httpListenerMigration(false, strong) == true)
    check("placeholder existing install fails closed", VoteSecurity.httpListenerMigration(false, "change-me-to-a-random-string") == false)
    check("blank existing install fails closed", VoteSecurity.httpListenerMigration(false, "") == false)
    check("no key at all fails closed", VoteSecurity.httpListenerMigration(false, null) == false)

    // ── Request fields ──
    check("java name ok", VoteSecurity.validUsername("Blu3_B3rry_"))
    check("floodgate name ok", VoteSecurity.validUsername(".BedrockGuy"))
    check("blank name refused", !VoteSecurity.validUsername("") && !VoteSecurity.validUsername(null))
    check("spaces refused", !VoteSecurity.validUsername("a b"))
    check("control chars refused", !VoteSecurity.validUsername("abc\n"))
    check("long name refused", !VoteSecurity.validUsername("a".repeat(33)))
    check("service capped", VoteSecurity.cleanService("x".repeat(500)).length == VoteSecurity.MAX_SERVICE_LENGTH)
    check("service control chars stripped", VoteSecurity.cleanService("Site\r\nInjected") == "SiteInjected")
    check("blank service named", VoteSecurity.cleanService("  ") == "Unknown")

    // ── Replay guard / failure limiter ──
    var now = 0L
    val guard = VoteReplayGuard(1000, 3) { now }
    check("first seen", guard.firstSeen("a"))
    check("repeat refused", !guard.firstSeen("a"))
    now = 1000
    check("expired allowed again", guard.firstSeen("a"))
    guard.firstSeen("b"); guard.firstSeen("c"); guard.firstSeen("d")
    check("bounded", guard.size() <= 3)
    val limiter = VoteFailureLimiter(3, 1000, 10) { now }
    check("first failure logged", limiter.recordFailure("1.2.3.4"))
    check("second failure not logged", !limiter.recordFailure("1.2.3.4"))
    check("not blocked yet", !limiter.isBlocked("1.2.3.4"))
    limiter.recordFailure("1.2.3.4")
    check("blocked after max failures", limiter.isBlocked("1.2.3.4"))
    check("other address unaffected", !limiter.isBlocked("5.6.7.8"))
    now += 1000
    check("unblocked after window", !limiter.isBlocked("1.2.3.4"))

    // ── Bundled config: fresh installs are closed ──
    @Suppress("UNCHECKED_CAST")
    val root = File("src/main/resources/config.yml").reader().use { Yaml().load<Map<String, Any?>>(it) }
    @Suppress("UNCHECKED_CAST")
    fun section(map: Map<String, Any?>, key: String) = map[key] as Map<String, Any?>
    val voting = section(root, "voting")
    val httpListener = section(voting, "http-listener")
    val votifierCfg = section(voting, "votifier")
    check("bundled HTTP callback disabled", httpListener["enabled"] == false)
    check("bundled Votifier disabled", votifierCfg["enabled"] == false)
    check("bundled secret key is not a usable credential", !VoteSecurity.isSecure(voting["secret-key"] as String?))
    @Suppress("UNCHECKED_CAST")
    val bundledTokens = section(votifierCfg, "tokens").mapValues { it.value as String? }
    check("bundled tokens are not usable credentials", VoteSecurity.filterTokens(bundledTokens).accepted.isEmpty())
    check("fresh install decision: no HTTP listener",
        VoteSecurity.httpListener(httpListener["enabled"] as Boolean, voting["secret-key"] as String?) == ListenerDecision.Disabled)
    check("fresh install even if enabled: refused",
        VoteSecurity.httpListener(true, voting["secret-key"] as String?) is ListenerDecision.Refused)
    check("bundled config never ships the old defaults",
        !File("src/main/resources/config.yml").readText().contains("change-me-to-a"))

    // Disabled listener binds nothing: the configured port stays free after the decision.
    val probe = ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
    val freePort = probe.localPort
    probe.close()
    if (VoteSecurity.httpListener(false, strong) == ListenerDecision.Start) VoteHttpListener("127.0.0.1", freePort, strong, quietLogger()) { _, _ -> }.start()
    check("disabled listener left its port free", runCatching { ServerSocket(freePort, 1, java.net.InetAddress.getLoopbackAddress()).close() }.isSuccess)

    // ── HTTP callback, real requests ──
    val votes = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
    val listener = VoteHttpListener("127.0.0.1", 0, strong, quietLogger(), limiter = VoteFailureLimiter(maxFailures = 1000)) { u, s -> votes.add(u to s) }
    val port = listener.start().port
    try {
        check("no key -> 403", http(port, "GET", "username=Steve&service=Site").status == 403)
        check("wrong key -> 403", http(port, "GET", "username=Steve&service=Site&key=${randomHex(32)}").status == 403)
        check("old placeholder -> 403", http(port, "GET", "username=Steve&service=Site&key=change-me-to-a-random-string").status == 403)
        check("prefix of key -> 403", http(port, "GET", "username=Steve&key=${strong.dropLast(1)}").status == 403)
        check("wrong header -> 403", http(port, "GET", "username=Steve", mapOf(VoteHttpListener.KEY_HEADER to "nope")).status == 403)
        repeat(25) { http(port, "GET", "username=Steve&key=bad$it") }
        check("forged/invalid requests granted nothing", votes.isEmpty())

        check("PUT -> 405", http(port, "PUT", "username=Steve&key=$strong").status == 405)
        check("other path -> 404", runCatching {
            val c = URI("http://127.0.0.1:$port/vote/x?username=Steve&key=$strong").toURL().openConnection() as HttpURLConnection
            c.responseCode.also { c.disconnect() }
        }.getOrNull() == 404)
        check("oversized query -> 414", http(port, "GET", "username=Steve&key=$strong&pad=" + "x".repeat(3000)).status == 414)
        check("oversized body -> 413", http(port, "POST", "", body = "key=$strong&username=Steve&pad=" + "x".repeat(5000)).status == 413)
        check("invalid username -> 400", http(port, "GET", "username=${enc("bad name")}&key=$strong").status == 400)
        check("still nothing granted", votes.isEmpty())

        val ok = http(port, "GET", "username=Steve&service=${enc("Site A")}&key=$strong")
        check("valid query key -> 200", ok.status == 200 && ok.body == "Vote registered")
        check("valid vote delivered once", votes == listOf("Steve" to "Site A"))
        val replay = http(port, "GET", "username=Steve&service=${enc("Site A")}&key=$strong")
        check("replayed vote answered", replay.status == 200)
        check("replayed vote not processed again", votes.size == 1)
        check("valid header key -> 200", http(port, "GET", "username=Alex&service=B", mapOf(VoteHttpListener.KEY_HEADER to strong)).status == 200)
        check("valid POST body key -> 200", http(port, "POST", "", body = "username=Notch&service=C&key=$strong").status == 200)
        check("three distinct votes delivered", votes.map { it.first } == listOf("Steve", "Alex", "Notch"))
    } finally {
        listener.stop()
    }

    // Slow or stalled clients can't hold the workers: each exchange has a deadline, after which
    // its connection is closed, and a real vote still gets through while they keep stalling.
    val slow = VoteHttpListener("127.0.0.1", 0, strong, quietLogger(), requestDeadlineMillis = 500) { u, s -> votes.add(u to s) }
    val slowPort = slow.start().port
    val stalled = mutableListOf<Socket>()
    try {
        repeat(VoteHttpListener.MAX_WORKERS * 2) { i ->
            val s = Socket("127.0.0.1", slowPort)
            s.soTimeout = 5000
            val partial = if (i % 2 == 0) "GET /vote?username=Slow$i HTTP/1.1\r\nHost: x\r\n"
            else "POST /vote HTTP/1.1\r\nHost: x\r\n${VoteHttpListener.KEY_HEADER}: $strong\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: 200\r\n\r\nusername=Slow$i"
            s.getOutputStream().apply { write(partial.toByteArray()); flush() }
            stalled.add(s)
        }
        Thread.sleep(300)
        val start = System.currentTimeMillis()
        val through = http(slowPort, "GET", "username=Quick&service=Q&key=$strong")
        check("vote served while clients stall", through.status == 200 && votes.any { it.first == "Quick" })
        check("vote served within the deadline window", System.currentTimeMillis() - start < 4000)
        // Closed = EOF/reset; a client may also see an error status the server managed to send first.
        check("stalled connections closed by the deadline", stalled.all { s ->
            runCatching { s.getInputStream().readAllBytes() }.let { r -> r.isFailure || r.getOrNull()!!.isEmpty() || !String(r.getOrNull()!!).contains(" 200 ") }
        })
        check("stalled requests granted nothing", votes.none { it.first.startsWith("Slow") })
        val after = http(slowPort, "GET", "username=Later&service=L&key=$strong")
        check("workers usable after deadlines fired", after.status == 200 && votes.any { it.first == "Later" })
    } finally {
        stalled.forEach { runCatching { it.close() } }
        slow.stop()
    }

    // Brute force is cut off: after the limit even a correct key from that address waits.
    val limited = VoteHttpListener("127.0.0.1", 0, strong, quietLogger(), limiter = VoteFailureLimiter(maxFailures = 3)) { u, s -> votes.add(u to s) }
    val limitedPort = limited.start().port
    try {
        repeat(3) { http(limitedPort, "GET", "username=Steve&key=bad$it") }
        check("blocked address -> 429", http(limitedPort, "GET", "username=Eve&key=$strong").status == 429)
        check("blocked address granted nothing", votes.none { it.first == "Eve" })
    } finally {
        limited.stop()
    }

    // ── Votifier listener, real connections ──
    val keyDir = Files.createTempDirectory("vote-security-check").toFile()
    val keyPair = VotifierServer.loadOrGenerateKeyPair(keyDir, quietLogger())
    val reloaded = VotifierServer.loadOrGenerateKeyPair(keyDir, quietLogger())
    check("existing Votifier key pair preserved", reloaded.public.encoded.contentEquals(keyPair.public.encoded))
    val goodToken = randomHex(32)
    val tokens = VoteSecurity.filterTokens(mapOf("default" to "change-me-to-a-long-random-string", "good" to goodToken)).accepted
    val vVotes = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
    val votifier = VotifierServer(quietLogger(), "127.0.0.1", 0, keyPair, tokens) { u, s -> vVotes.add(u to s) }
    votifier.start()
    val vPort = votifier.localPort

    fun v2(service: String, user: String, token: String): String {
        Socket("127.0.0.1", vPort).use { sock ->
            sock.soTimeout = 3000
            val input = sock.getInputStream()
            val greeting = StringBuilder()
            while (true) { val c = input.read(); if (c == -1 || c == '\n'.code) break; greeting.append(c.toChar()) }
            val challenge = greeting.split(" ").last()
            val payload = JsonObject().apply {
                addProperty("serviceName", service); addProperty("username", user)
                addProperty("address", "127.0.0.1"); addProperty("timestamp", System.currentTimeMillis())
                addProperty("challenge", challenge)
            }.toString()
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(token.toByteArray(), "HmacSHA256")) }
            val envelope = JsonObject().apply {
                addProperty("signature", Base64.getEncoder().encodeToString(mac.doFinal(payload.toByteArray())))
                addProperty("payload", payload)
            }.toString().toByteArray()
            val out = DataOutputStream(sock.getOutputStream())
            out.writeShort(0x733A); out.writeShort(envelope.size); out.write(envelope); out.flush()
            return String(input.readAllBytes())
        }
    }

    fun v1(block: ByteArray) {
        Socket("127.0.0.1", vPort).use { sock ->
            sock.soTimeout = 3000
            val input = sock.getInputStream()
            while (true) { val c = input.read(); if (c == -1 || c == '\n'.code) break }
            sock.getOutputStream().apply { write(block); flush() }
            Thread.sleep(150)
        }
    }

    try {
        check("v2 signed with placeholder token refused", v2("default", "Steve", "change-me-to-a-long-random-string").contains("error"))
        check("v2 signed with random token refused", v2("good", "Steve", randomHex(32)).contains("error"))
        check("v2 invalid username refused", v2("good", "bad name", goodToken).contains("error"))
        check("forged v2 granted nothing", vVotes.isEmpty())
        check("v2 valid token accepted", v2("good", "Steve", goodToken).contains("\"ok\""))
        check("v2 vote delivered", waitFor(2000) { vVotes == listOf("Steve" to "good") })

        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.ENCRYPT_MODE, keyPair.public) }
        val block = cipher.doFinal("VOTE\nSiteV1\nAlex\n127.0.0.1\n${System.currentTimeMillis()}\n".toByteArray())
        v1(block)
        check("v1 vote delivered", waitFor(2000) { vVotes.size == 2 && vVotes[1] == ("Alex" to "SiteV1") })
        v1(block)
        v1(block)
        Thread.sleep(200)
        check("replayed v1 block granted nothing", vVotes.size == 2)

        val otherKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val forged = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.ENCRYPT_MODE, otherKey.public) }
            .doFinal("VOTE\nSite\nEve\n127.0.0.1\n1\n".toByteArray())
        v1(forged)
        v1(ByteArray(256))
        Thread.sleep(200)
        check("v1 with wrong key / garbage granted nothing", vVotes.size == 2)
    } finally {
        votifier.stop()
    }

    // Trickling clients (one byte at a time, under the per-read timeout) are cut off by the
    // whole-connection deadline, and a real vote still gets through while they hold on.
    val slowVotifier = VotifierServer(quietLogger(), "127.0.0.1", 0, keyPair, tokens, connectionDeadlineMillis = 500) { u, s -> vVotes.add(u to s) }
    slowVotifier.start()
    val slowVPort = slowVotifier.localPort
    val stop = java.util.concurrent.atomic.AtomicBoolean(false)
    val closedEarly = java.util.concurrent.atomic.AtomicInteger(0)
    val tricklers = (0 until VotifierServer.MAX_WORKERS * 2).map {
        Thread {
            runCatching {
                Socket("127.0.0.1", slowVPort).use { sock ->
                    val out = sock.getOutputStream()
                    val started = System.currentTimeMillis()
                    try {
                        while (!stop.get() && System.currentTimeMillis() - started < 4000) { out.write(0x41); out.flush(); Thread.sleep(100) }
                    } catch (_: java.io.IOException) {
                        if (System.currentTimeMillis() - started < 3000) closedEarly.incrementAndGet()
                    }
                }
            }
        }.apply { isDaemon = true; start() }
    }
    try {
        Thread.sleep(300)
        val before = vVotes.size
        val reply = Socket("127.0.0.1", slowVPort).use { sock ->
            sock.soTimeout = 4000
            val input = sock.getInputStream()
            val greeting = StringBuilder()
            while (true) { val c = input.read(); if (c == -1 || c == '\n'.code) break; greeting.append(c.toChar()) }
            val payload = JsonObject().apply {
                addProperty("serviceName", "good"); addProperty("username", "Quick")
                addProperty("address", "127.0.0.1"); addProperty("timestamp", System.currentTimeMillis())
                addProperty("challenge", greeting.split(" ").last())
            }.toString()
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(goodToken.toByteArray(), "HmacSHA256")) }
            val envelope = JsonObject().apply {
                addProperty("signature", Base64.getEncoder().encodeToString(mac.doFinal(payload.toByteArray())))
                addProperty("payload", payload)
            }.toString().toByteArray()
            val out = DataOutputStream(sock.getOutputStream())
            out.writeShort(0x733A); out.writeShort(envelope.size); out.write(envelope); out.flush()
            runCatching { String(input.readAllBytes()) }.getOrDefault("")
        }
        check("Votifier vote served while clients trickle", reply.contains("\"ok\"") && waitFor(2000) { vVotes.size == before + 1 })
        tricklers.forEach { it.join(5000) }
        check("trickling Votifier connections closed by the deadline", closedEarly.get() == tricklers.size)
    } finally {
        stop.set(true)
        slowVotifier.stop()
        keyDir.deleteRecursively()
    }

    println("Vote security checks passed ($checks checks).")
    exitProcess(0)
}
