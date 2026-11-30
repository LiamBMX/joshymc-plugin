package com.liam.joshymc.currency

import com.liam.joshymc.Joshymc

/**
 * Issue #1620: picks this server's currency display names ([CurrencyDisplay]) from the hosted
 * gamemodes and `config.yml > currency-display`. Loaded right after
 * `networkIdentityManager.load()` at startup and on reload; no tables, never changes balances.
 */
class CurrencyNamesManager(private val plugin: Joshymc) {

    val names: CurrencyNames get() = CurrencyDisplay.active

    fun load() {
        val gamemode = CurrencyDisplay.gamemodeFor(plugin.networkIdentityManager.hostedGamemodes)
        val cfg = plugin.config
        // get(path, null) ignores the bundled defaults, so a missing key falls back to the code defaults.
        val resolved = CurrencyDisplay.resolve(gamemode) { path -> cfg.get(path, null) }
        for (problem in resolved.problems) plugin.logger.warning("[Currency] $problem")
        val previous = CurrencyDisplay.active
        CurrencyDisplay.active = resolved.names
        if (previous != resolved.names) {
            val n = resolved.names
            plugin.logger.info(
                "[Currency] ${gamemode.displayName} currency names: main = ${n.main.singular}/${n.main.plural}" +
                    (if (n.main.symbol.isNotEmpty()) " (symbol ${n.main.symbol})" else "") +
                    ", premium = ${n.premium.singular}/${n.premium.plural}."
            )
        }
    }
}
