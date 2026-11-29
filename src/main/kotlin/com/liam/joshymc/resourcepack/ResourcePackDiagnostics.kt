package com.liam.joshymc.resourcepack

/**
 * Console explanations for the client's resource pack responses (issue #1613). Bukkit-free, so the
 * wording is checked by `scripts/ResourcePackCheck.kt`. Statuses are passed by their Bukkit names.
 */
object ResourcePackDiagnostics {

    /** Statuses that mean the player ended up without the pack. */
    val FAILURES = setOf("DECLINED", "FAILED_DOWNLOAD", "INVALID_URL", "FAILED_RELOAD", "DISCARDED")

    /**
     * @param reachedServer whether the embedded pack server got a request from the player's IP since
     *   the pack was sent (null when the pack is hosted elsewhere via `resource-pack.url`)
     */
    fun explain(status: String, url: String, source: ResourcePackUrls.Source, reachedServer: Boolean?, port: Int?): String? =
        when (status) {
            "FAILED_DOWNLOAD" -> buildString {
                append("the client could not download $url")
                when {
                    source == ResourcePackUrls.Source.LOCALHOST ->
                        append(": the URL points at localhost, so the client looked on its own computer. Set resource-pack.host (this machine's public IP/domain) or resource-pack.url in config.yml.")
                    reachedServer == false && port != null ->
                        append(": the request never reached the pack server, so the address isn't reachable from outside. Open TCP port $port in the firewall/host panel, or set resource-pack.host / resource-pack.url to an address players can reach (URL from ${source.description}).")
                    reachedServer == true ->
                        append(": the pack server answered, so the download broke off or the client rejected the file (SHA-1 mismatch, too large, or a proxy/CDN changing it).")
                    else -> append(" (URL from ${source.description}); check that the URL opens in a browser outside the server network.")
                }
            }
            "INVALID_URL" -> "the client rejected the URL $url as invalid; fix resource-pack.url / resource-pack.host in config.yml."
            "FAILED_RELOAD" -> "the client downloaded the pack but failed to load it (pack format or a broken asset); check the startup resource pack self-check."
            "DECLINED" -> "the player declined the required pack, so the client disconnects them."
            "DISCARDED" -> "the client discarded the pack (another pack request replaced it)."
            else -> null
        }
}
