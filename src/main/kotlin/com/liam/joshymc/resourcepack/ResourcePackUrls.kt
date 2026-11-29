package com.liam.joshymc.resourcepack

import java.util.UUID

/**
 * Where players download the JoshyMC resource pack from (issue #1613). Bukkit-free.
 *
 * The old code built `http://localhost:<port>/pack.zip` whenever `resource-pack.host` was blank,
 * so every client tried to download the pack from its *own* machine and no custom texture ever
 * loaded. The URL now comes from, in order:
 *
 *  1. `resource-pack.url`: a full public URL (pack hosted elsewhere, or behind a reverse proxy);
 *  2. `resource-pack.host`: the public IP/domain of this machine, with the pack server's port;
 *  3. `server-ip` from server.properties, when it is a real (non-loopback, non-wildcard) address;
 *  4. the address the player typed to connect (their handshake host, which Velocity forwards
 *     unchanged), with the pack server's port.
 *
 * Only when none of those exist does it fall back to localhost, and that is reported as a problem.
 */
object ResourcePackUrls {

    /**
     * One fixed id for the JoshyMC pack on every server (Survival and Lifesteal alike). The id used
     * to be derived from the URL, so two servers on different ports sent two *different* packs to a
     * player moving between them behind the proxy, and the client stacked both. With one id the
     * second request replaces the first, and the SHA-1 decides whether anything is re-downloaded.
     */
    val PACK_ID: UUID = UUID.nameUUIDFromBytes("joshymc:resourcepack".toByteArray(Charsets.UTF_8))

    const val PATH = "/pack.zip"

    enum class Source(val description: String) {
        CONFIG_URL("resource-pack.url"),
        CONFIG_HOST("resource-pack.host"),
        SERVER_IP("server-ip in server.properties"),
        PLAYER_ADDRESS("the address the player connected with"),
        LOCALHOST("localhost fallback (players outside this machine can't download it)"),
    }

    data class Resolved(val url: String, val source: Source) {
        /** True when the URL can only work for a client running on the server machine itself. */
        val localOnly: Boolean get() = source == Source.LOCALHOST
    }

    /**
     * @param configUrl `resource-pack.url` (blank = not set)
     * @param configHost `resource-pack.host` (blank = not set)
     * @param serverIp Bukkit's `server-ip`
     * @param port the port the embedded pack server actually listens on
     * @param playerHost the host name the player connected with, or null
     * @param hash the pack's SHA-1, added as `?v=` so caches between the client and us never serve an old pack
     */
    fun resolve(
        configUrl: String?,
        configHost: String?,
        serverIp: String?,
        port: Int,
        playerHost: String?,
        hash: String,
    ): Resolved {
        configUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { return Resolved(it, Source.CONFIG_URL) }
        val version = if (hash.isBlank()) "" else "?v=$hash"
        cleanHost(configHost)?.let { return Resolved(build(it, port, version), Source.CONFIG_HOST) }
        cleanHost(serverIp)?.takeUnless { isLocal(it) }?.let { return Resolved(build(it, port, version), Source.SERVER_IP) }
        cleanHost(playerHost)?.takeUnless { isLocal(it) }?.let { return Resolved(build(it, port, version), Source.PLAYER_ADDRESS) }
        return Resolved(build("localhost", port, version), Source.LOCALHOST)
    }

    /** Problem with a configured `resource-pack.url`, or null when it is usable. */
    fun urlProblem(url: String): String? {
        val uri = try { java.net.URI(url) } catch (e: Exception) { return "'$url' is not a valid URL (${e.message})" }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return "'$url' must start with http:// or https://"
        val host = uri.host ?: return "'$url' has no host name"
        if (isLocal(host)) return "'$url' points at $host, which players can't reach from their own computers"
        return null
    }

    /** Host as players can use it: trimmed, any scheme/port/path removed, IPv6 brackets dropped; null when blank. */
    fun cleanHost(raw: String?): String? {
        var host = raw?.trim() ?: return null
        host = host.substringAfter("://")
        host = host.substringBefore('/')
        if (host.startsWith("[")) {
            host = host.substringAfter('[').substringBefore(']')
        } else if (host.count { it == ':' } == 1) {
            host = host.substringBefore(':') // host:port
        }
        host = host.trimEnd('.')
        return host.takeIf { it.isNotEmpty() }
    }

    /** Loopback, wildcard and empty addresses: a client elsewhere can never download from these. */
    fun isLocal(host: String): Boolean {
        val h = host.trim().lowercase().removePrefix("[").removeSuffix("]")
        return h.isEmpty() || h == "localhost" || h.endsWith(".localhost") ||
            h == "0.0.0.0" || h == "::" || h == "::1" || h == "0:0:0:0:0:0:0:1" || h == "0:0:0:0:0:0:0:0" ||
            h.startsWith("127.")
    }

    private fun build(host: String, port: Int, version: String): String {
        val shown = if (host.contains(':')) "[$host]" else host
        return "http://$shown:$port$PATH$version"
    }
}
