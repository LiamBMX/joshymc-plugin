package com.liam.joshymc.resourcepack

/**
 * Port and bind address of the built-in resource pack server (issue #1618). Bukkit-free, so the
 * rules are checked by `scripts/ResourcePackCheck.kt`.
 *
 * The live servers were configured with `resource-pack.port: 8040`, which the host doesn't expose,
 * so every download failed (`FAILED_DOWNLOAD`). 8163 is the allocated port. Backfill never changes
 * a set key, so [migratedPort] moves exactly that old value once; any other port, and a port set
 * after the move, is left alone.
 */
object ResourcePackPort {

    const val DEFAULT_PORT = 8163

    /** The port the live servers used before issue #1618; it isn't reachable from outside. */
    const val UNREACHABLE_LEGACY_PORT = 8040

    const val PORT_KEY = "resource-pack.port"
    const val BIND_KEY = "resource-pack.bind-address"

    /** Set once the one-time move ran (whether or not it changed anything), so it never runs again. */
    const val MIGRATION_MARKER_KEY = "resource-pack.port-checked-1618"

    /**
     * @param configured the value of `resource-pack.port` on disk (null when missing)
     * @param alreadyChecked whether [MIGRATION_MARKER_KEY] is set
     * @return the port to write instead, or null to leave the config alone
     */
    fun migratedPort(configured: Any?, alreadyChecked: Boolean): Int? {
        if (alreadyChecked) return null
        val port = when (configured) {
            is Number -> configured.toInt()
            is String -> configured.trim().toIntOrNull()
            else -> null
        }
        return if (port == UNREACHABLE_LEGACY_PORT) DEFAULT_PORT else null
    }

    /** Problem with a configured port, or null when it is usable. */
    fun portProblem(port: Int): String? =
        if (port in 1..65535) null else "$port is not a valid TCP port (1-65535)"

    /**
     * The address to bind: null = every interface (the wildcard address). Blank, `*`, `0.0.0.0`
     * and `::` all mean every interface.
     */
    fun bindHost(raw: String?): String? {
        val host = raw?.trim()?.removePrefix("[")?.removeSuffix("]") ?: return null
        return if (host.isEmpty() || host == "*" || host == "0.0.0.0" || host == "::") null else host
    }

    /** How the bind address reads in the console. */
    fun describeBind(host: String?): String =
        if (host == null) "0.0.0.0 (all interfaces)" else host

    /** Warning for a bind address only this machine can reach, or null. */
    fun bindProblem(host: String?): String? =
        if (host != null && ResourcePackUrls.isLocal(host)) {
            "resource-pack.bind-address is $host, so only this machine can download the pack. Leave it blank to listen on all interfaces."
        } else {
            null
        }
}
