package com.liam.joshymc.manager

import com.liam.joshymc.Joshymc
import com.liam.joshymc.resourcepack.ResourcePackContents
import com.liam.joshymc.resourcepack.ResourcePackDiagnostics
import com.liam.joshymc.resourcepack.ResourcePackPort
import com.liam.joshymc.resourcepack.ResourcePackUrls
import com.sun.net.httpserver.HttpServer
import net.kyori.adventure.resource.ResourcePackInfo
import net.kyori.adventure.resource.ResourcePackRequest
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextColor
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerResourcePackStatusEvent
import java.io.File
import java.net.BindException
import java.net.InetSocketAddress
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Generates (from the JAR), hosts and sends the required JoshyMC resource pack.
 *
 * Issue #1613: the pack URL defaulted to `http://localhost:8163/pack.zip`, so no player outside the
 * server machine could ever download it, and a second server on the same machine (Survival +
 * Lifesteal) failed to bind the port and threw out of `onEnable`. URLs now come from
 * [ResourcePackUrls], the port falls back to the next free one, the pack is self-checked at startup
 * ([ResourcePackContents]) and every failed client response is explained in the console.
 */
class ResourcePackManager(private val plugin: Joshymc) : Listener {

    private var packHash: String = ""
    private var packBytes: ByteArray = ByteArray(0)
    private var httpServer: HttpServer? = null
    private var httpExecutor: ExecutorService? = null
    private var boundPort: Int? = null
    private var configUrl: String = ""
    private var registered = false

    /** Players the pack was sent to: what they were told to download, for the status diagnostics. */
    private data class Sent(val url: String, val source: ResourcePackUrls.Source, val ip: String?, val at: Long)
    private val sent = ConcurrentHashMap<UUID, Sent>()
    /** Remote IP -> last time the embedded server answered it (bounded). */
    private val lastRequestByIp = ConcurrentHashMap<String, Long>()
    private val downloads = AtomicLong()
    private var warnedLocalhost = false
    private var warnedNotServing = false

    /** Id of the pack JoshyMC sends (null until started); crate models only show once it loaded (issue #1389). */
    var packId: UUID? = null
        private set

    fun start() {
        if (!registered) {
            plugin.server.pluginManager.registerEvents(this, plugin)
            registered = true
        }
        warnedLocalhost = false
        warnedNotServing = false

        val packFile = try {
            extractPack()
        } catch (e: Exception) {
            plugin.logger.severe("[ResourcePack] Could not prepare the resource pack, players won't get custom textures: ${e.message}")
            return
        }
        packBytes = packFile.readBytes()
        packHash = sha1Hex(packBytes)
        packId = ResourcePackUrls.PACK_ID
        try {
            selfCheck(packBytes)
        } catch (e: Exception) {
            plugin.logger.warning("[ResourcePack] Pack self-check failed to run: ${e.message}")
        }

        configUrl = plugin.config.getString("resource-pack.url", "")?.trim() ?: ""
        if (configUrl.isNotEmpty()) {
            ResourcePackUrls.urlProblem(configUrl)?.let {
                plugin.logger.severe("[ResourcePack] resource-pack.url $it. Players will fail to download the pack until it is fixed.")
            }
            plugin.logger.info(
                "[ResourcePack] Using the externally hosted pack at $configUrl (sha1 $packHash). " +
                    "Upload plugins/Joshymc/resourcepack.zip there after every update, or the SHA-1 won't match."
            )
            return
        }

        val configuredPort = plugin.config.getInt(ResourcePackPort.PORT_KEY, ResourcePackPort.DEFAULT_PORT)
        val bindHost = ResourcePackPort.bindHost(plugin.config.getString(ResourcePackPort.BIND_KEY, ""))
        ResourcePackPort.bindProblem(bindHost)?.let { plugin.logger.warning("[ResourcePack] $it") }
        val portProblem = ResourcePackPort.portProblem(configuredPort)
        if (portProblem != null) {
            plugin.logger.severe("[ResourcePack] ${ResourcePackPort.PORT_KEY} $portProblem. Players will NOT get custom textures until it is fixed.")
        } else {
            startHttpServer(configuredPort, bindHost)
        }
        val port = boundPort
        // Issue #1618: one summary of everything needed to debug a failed download.
        plugin.logger.info("[ResourcePack] Configured port: $configuredPort (${ResourcePackPort.PORT_KEY})")
        plugin.logger.info("[ResourcePack] Bind address: ${ResourcePackPort.describeBind(bindHost)}")
        if (port == null) {
            plugin.logger.severe("[ResourcePack] HTTP listener: NOT started. Players will not receive the pack.")
            return
        }
        plugin.logger.info("[ResourcePack] HTTP listener: started on port $port (sha1 $packHash)")
        val preview = ResourcePackUrls.resolve(null, plugin.config.getString("resource-pack.host", ""), plugin.server.ip, port, null, packHash)
        val urlLine = if (preview.localOnly) {
            "per player, using the address each player connected with (resource-pack.host is blank), e.g. http://<address>:$port${ResourcePackUrls.PATH}"
        } else {
            "${preview.url} (from ${preview.source.description})"
        }
        plugin.logger.info("[ResourcePack] Public download URL: $urlLine")
        plugin.logger.info(
            "[ResourcePack] The pack server can't check from inside whether TCP port $port is reachable from the internet; " +
                "if players get FAILED_DOWNLOAD, allocate/open that port for this server in the host panel (e.g. a PebbleHost port allocation)."
        )
    }

    fun shutdown() {
        httpServer?.stop(0)
        httpServer = null
        httpExecutor?.shutdownNow()
        httpExecutor = null
        boundPort = null
        sent.clear()
    }

    private fun startHttpServer(configuredPort: Int, bindHost: String?) {
        var lastError: Exception? = null
        for (port in configuredPort until minOf(configuredPort + PORT_ATTEMPTS, 65536)) {
            val server = try {
                val address = if (bindHost == null) InetSocketAddress(port) else InetSocketAddress(bindHost, port)
                if (address.isUnresolved) throw IllegalArgumentException("${ResourcePackPort.BIND_KEY} '$bindHost' could not be resolved")
                HttpServer.create(address, 0)
            } catch (e: BindException) {
                lastError = e
                continue
            } catch (e: Exception) {
                lastError = e
                break
            }
            server.createContext(ResourcePackUrls.PATH) { exchange ->
                try {
                    val remote = exchange.remoteAddress?.address?.hostAddress
                    when {
                        exchange.requestURI.path != ResourcePackUrls.PATH -> exchange.sendResponseHeaders(404, -1)
                        exchange.requestMethod.equals("HEAD", ignoreCase = true) -> {
                            exchange.responseHeaders.set("Content-Type", "application/zip")
                            exchange.responseHeaders.set("Content-Length", packBytes.size.toString())
                            exchange.sendResponseHeaders(200, -1)
                        }
                        exchange.requestMethod.equals("GET", ignoreCase = true) -> {
                            val bytes = packBytes
                            exchange.responseHeaders.set("Content-Type", "application/zip")
                            exchange.responseHeaders.set("Cache-Control", "no-cache")
                            exchange.sendResponseHeaders(200, bytes.size.toLong())
                            exchange.responseBody.use { it.write(bytes) }
                            downloads.incrementAndGet()
                            if (remote != null) {
                                if (lastRequestByIp.size > MAX_TRACKED_IPS) lastRequestByIp.clear()
                                lastRequestByIp[remote] = System.currentTimeMillis()
                            }
                            plugin.logger.fine("[ResourcePack] Served the pack to $remote")
                        }
                        else -> exchange.sendResponseHeaders(405, -1)
                    }
                } catch (e: Exception) {
                    plugin.logger.fine("[ResourcePack] Pack download from ${exchange.remoteAddress} broke off: ${e.message}")
                } finally {
                    exchange.close()
                }
            }
            val executor = Executors.newFixedThreadPool(HTTP_THREADS) { r ->
                Thread(r, "JoshyMC-ResourcePack-HTTP").apply { isDaemon = true }
            }
            server.executor = executor
            server.start()
            httpServer = server
            httpExecutor = executor
            boundPort = port
            if (port != configuredPort) {
                plugin.logger.warning(
                    "[ResourcePack] Port $configuredPort is already in use (another server on this machine, e.g. Survival and " +
                        "Lifesteal sharing a host?), so the pack is served on port $port instead. Open TCP port $port in the " +
                        "firewall, or give each server its own resource-pack.port."
                )
            }
            return
        }
        plugin.logger.severe(
            "[ResourcePack] Could not start the pack server on ports $configuredPort-${configuredPort + PORT_ATTEMPTS - 1} " +
                "(${lastError?.message}). Players will NOT get custom textures. Set a free resource-pack.port, " +
                "or host the pack elsewhere and set resource-pack.url. (Bind address: ${ResourcePackPort.describeBind(bindHost)})"
        )
    }

    private fun selfCheck(bytes: ByteArray) {
        val report = ResourcePackContents.inspect(bytes)
        val formats = report.formats?.let { if (it.first == it.last) "${it.first}" else "${it.first}-${it.last}" } ?: "?"
        val joshymc = report.itemDefinitions.count { it.startsWith("joshymc:") }
        plugin.logger.info(
            "[ResourcePack] Pack check: ${bytes.size / 1024} KB, ${report.entries} files, format $formats, " +
                "$joshymc item models" + if (report.problems.isEmpty()) ", no problems." else ", ${report.problems.size} problem(s):"
        )
        report.problems.take(MAX_LOGGED_PROBLEMS).forEach { plugin.logger.warning("[ResourcePack]   $it") }
        if (report.problems.size > MAX_LOGGED_PROBLEMS) {
            plugin.logger.warning("[ResourcePack]   ... and ${report.problems.size - MAX_LOGGED_PROBLEMS} more")
        }
    }

    @EventHandler
    fun onPlayerJoin(event: PlayerJoinEvent) {
        val player = event.player
        val id = packId ?: return
        if (configUrl.isEmpty() && boundPort == null) {
            if (!warnedNotServing) {
                warnedNotServing = true
                plugin.logger.warning("[ResourcePack] Not sending the pack: the pack server isn't running (see the startup errors above).")
            }
            return
        }
        val resolved = resolveFor(player)
        if (resolved.localOnly && !warnedLocalhost) {
            warnedLocalhost = true
            plugin.logger.warning(
                "[ResourcePack] Sending ${player.name} the pack at ${resolved.url}: no public address is known " +
                    "(resource-pack.host/url are blank and the player's connection address is local). Players on other " +
                    "computers can't download that; set resource-pack.host in config.yml."
            )
        }

        val uri = try {
            URI.create(resolved.url)
        } catch (e: IllegalArgumentException) {
            plugin.logger.severe("[ResourcePack] Not sending the pack to ${player.name}: '${resolved.url}' is not a valid URL (${e.message})")
            return
        }
        val packInfo = ResourcePackInfo.resourcePackInfo()
            .uri(uri)
            .hash(packHash)
            .id(id)
            .build()

        val request = ResourcePackRequest.resourcePackRequest()
            .packs(packInfo)
            .required(true)
            .prompt(
                Component.text("This server requires a resource pack for custom items.", TextColor.color(0x55FFFF))
            )
            .build()

        sent[player.uniqueId] = Sent(resolved.url, resolved.source, player.address?.address?.hostAddress, System.currentTimeMillis())
        player.sendResourcePacks(request)
        plugin.logger.fine("[ResourcePack] Sent ${player.name} ${resolved.url} (from ${resolved.source.description})")
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPackStatus(event: PlayerResourcePackStatusEvent) {
        if (event.id != packId) return
        val status = event.status.name
        val info = sent[event.player.uniqueId]
        if (status == "SUCCESSFULLY_LOADED") {
            plugin.logger.fine("[ResourcePack] ${event.player.name} loaded the pack")
            return
        }
        if (status !in ResourcePackDiagnostics.FAILURES) return
        val url = info?.url ?: configUrl.ifEmpty { "the pack URL" }
        val source = info?.source ?: ResourcePackUrls.Source.CONFIG_URL
        val reached = if (configUrl.isNotEmpty() || info?.ip == null) null
            else (lastRequestByIp[info.ip] ?: 0L) >= info.at
        val why = ResourcePackDiagnostics.explain(status, url, source, reached, boundPort) ?: return
        val line = "[ResourcePack] ${event.player.name}: $status, $why"
        if (status == "DISCARDED" || status == "DECLINED") plugin.logger.info(line) else plugin.logger.warning(line)
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        sent.remove(event.player.uniqueId)
    }

    private fun resolveFor(player: Player): ResourcePackUrls.Resolved =
        ResourcePackUrls.resolve(
            configUrl,
            plugin.config.getString("resource-pack.host", ""),
            plugin.server.ip,
            boundPort ?: plugin.config.getInt(ResourcePackPort.PORT_KEY, ResourcePackPort.DEFAULT_PORT),
            player.virtualHost?.hostString,
            packHash,
        )

    private fun extractPack(): File {
        val outFile = File(plugin.dataFolder, "resourcepack.zip")
        val bundled = plugin.getResource("resourcepack.zip")?.use { it.readBytes() }
            ?: error("resourcepack.zip not found in plugin JAR")
        // Refresh the served copy whenever the JAR ships a different pack; copying it
        // only once left servers handing out their first pack forever.
        if (!outFile.exists() || !outFile.readBytes().contentEquals(bundled)) {
            plugin.dataFolder.mkdirs()
            outFile.writeBytes(bundled)
            plugin.logger.info("[ResourcePack] Resource pack updated from the plugin JAR (${bundled.size / 1024} KB)")
        }
        return outFile
    }

    private fun sha1Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val PORT_ATTEMPTS = 10
        const val HTTP_THREADS = 4
        const val MAX_TRACKED_IPS = 2048
        const val MAX_LOGGED_PROBLEMS = 20
    }
}
