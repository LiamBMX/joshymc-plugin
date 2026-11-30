package com.liam.joshymc.currency

import com.liam.joshymc.gamemode.ServerGamemode
import com.liam.joshymc.tutorial.TutorialRules

/**
 * Issue #1620: gamemode-specific currency **display names**. Bukkit-free.
 *
 * The currencies themselves never change: the main currency is still the `economy` table
 * (EconomyManager), the premium currency the `credits` table (CreditsManager), every reward
 * id stays `coins` / `credits`. Only the words players read are picked here:
 * Survival = Coins + Credits (main amounts keep their `$` symbol), Lifesteal = Dabloons + Soulstones.
 *
 * Which set applies is decided once per config load by [CurrencyDisplay.gamemodeFor], from the
 * gamemodes this server hosts (the authoritative `gamemode-lock.server-gamemode` plus its
 * world mapping), never from a world name or a player's location.
 */
enum class CurrencyKind(val id: String) { MAIN("main"), PREMIUM("premium") }

data class CurrencyLabel(val singular: String, val plural: String, val symbol: String = "") {
    /** "Dabloon" for exactly one, "Dabloons" otherwise (0, 2, 1.5, ...). */
    fun name(amount: Double): String = if (amount == 1.0) singular else plural

    /**
     * An amount whose number is already formatted ([number]): "$500.00" with a symbol,
     * "500 Dabloons" without one. [amount] picks singular/plural.
     */
    fun amount(number: String, amount: Double): String =
        if (symbol.isNotEmpty()) "$symbol$number" else "$number ${name(amount)}"
}

data class CurrencyNames(val gamemode: ServerGamemode, val main: CurrencyLabel, val premium: CurrencyLabel) {
    fun label(kind: CurrencyKind): CurrencyLabel = if (kind == CurrencyKind.MAIN) main else premium
}

object CurrencyDisplay {
    const val SECTION = "currency-display"
    const val MAX_LENGTH = 24

    val SURVIVAL_DEFAULTS = CurrencyNames(
        ServerGamemode.SURVIVAL,
        main = CurrencyLabel("Coin", "Coins", symbol = "$"),
        premium = CurrencyLabel("Credit", "Credits")
    )
    val LIFESTEAL_DEFAULTS = CurrencyNames(
        ServerGamemode.LIFESTEAL,
        main = CurrencyLabel("Dabloon", "Dabloons"),
        premium = CurrencyLabel("Soulstone", "Soulstones")
    )

    fun defaults(gamemode: ServerGamemode): CurrencyNames = when (gamemode) {
        ServerGamemode.SURVIVAL -> SURVIVAL_DEFAULTS
        ServerGamemode.LIFESTEAL -> LIFESTEAL_DEFAULTS
    }

    /**
     * The names in use right now. Set by `CurrencyNamesManager.load` (startup and `/joshymc reload`),
     * read by EconomyManager, BountyMoney and every label below. Survival until loaded.
     */
    @Volatile var active: CurrencyNames = SURVIVAL_DEFAULTS

    /**
     * Whose currency this server's wallet is: Lifesteal only where Lifesteal is the only hosted
     * gamemode (the same rule the bank, bounties and quests use for "the economy is Lifesteal's",
     * [TutorialRules.economyBelongsTo]); a Survival or mixed server keeps Survival's names.
     */
    fun gamemodeFor(hosted: Set<ServerGamemode>): ServerGamemode =
        if (TutorialRules.economyBelongsTo(ServerGamemode.LIFESTEAL, hosted)) ServerGamemode.LIFESTEAL else ServerGamemode.SURVIVAL

    data class Resolved(val names: CurrencyNames, val problems: List<String>)

    /**
     * Reads `currency-display.<gamemode>.<main|premium>.<singular|plural|symbol>` through [get]
     * (null = not set). Anything missing uses that gamemode's default; anything invalid (not text,
     * blank, too long, colour/format codes) also uses the default and is reported. An older
     * config without the section gets exactly the defaults.
     */
    fun resolve(gamemode: ServerGamemode, get: (String) -> Any?): Resolved {
        val defaults = defaults(gamemode)
        val problems = mutableListOf<String>()
        fun label(kind: CurrencyKind): CurrencyLabel {
            val d = defaults.label(kind)
            val base = "$SECTION.${gamemode.id}.${kind.id}"
            fun word(key: String, default: String): String {
                val path = "$base.$key"
                val raw = get(path) ?: return default
                val problem = wordProblem(raw)
                if (problem != null) {
                    problems += "$path $problem; using '$default'."
                    return default
                }
                return (raw as String).trim()
            }
            val singular = word("singular", d.singular)
            val plural = word("plural", d.plural)
            val symbol = when (val raw = get("$base.symbol")) {
                null -> d.symbol
                is String -> {
                    val s = raw.trim()
                    if (s.length > 3 || s.any { it == '&' || it == '§' || it.isISOControl() }) {
                        problems += "$base.symbol '$raw' must be at most 3 plain characters (or empty); using '${d.symbol}'."
                        d.symbol
                    } else s
                }
                else -> { problems += "$base.symbol must be text; using '${d.symbol}'."; d.symbol }
            }
            // Only the main currency had a symbol before this issue; premium amounts always read "<n> <name>".
            return CurrencyLabel(singular, plural, if (kind == CurrencyKind.MAIN) symbol else "")
        }
        return Resolved(CurrencyNames(gamemode, label(CurrencyKind.MAIN), label(CurrencyKind.PREMIUM)), problems)
    }

    private fun wordProblem(raw: Any): String? {
        if (raw !is String) return "must be text"
        val s = raw.trim()
        return when {
            s.isEmpty() -> "is blank"
            s.length > MAX_LENGTH -> "is longer than $MAX_LENGTH characters"
            s.any { it == '&' || it == '§' || it.isISOControl() } -> "may not contain colour codes"
            else -> null
        }
    }

    // ── Labels for the current server ─────────────────────────

    fun main(): CurrencyLabel = active.main
    fun premium(): CurrencyLabel = active.premium

    /** "Coins" / "Dabloons". */
    fun mainPlural(): String = active.main.plural
    /** "Credits" / "Soulstones". */
    fun premiumPlural(): String = active.premium.plural

    /** A premium amount: "100 Credits" / "1 Soulstone"; [number] is the already formatted value. */
    fun premiumAmount(number: String, amount: Double): String = active.premium.amount(number, amount)

    /** A main amount: "$500.00" / "500.00 Dabloons"; [number] is the already formatted value. */
    fun mainAmount(number: String, amount: Double): String = active.main.amount(number, amount)

    /** A main amount always in words, never with the symbol: "1,000 Coins" / "1,000 Dabloons". */
    fun mainAmountWord(number: String, amount: Double): String = "$number ${active.main.name(amount)}"

    /** A reward/price written as "<n> Coins" / "<n> Credits" with an unformatted [param]. */
    fun amountOf(kind: CurrencyKind, param: String): String {
        val value = param.toDoubleOrNull() ?: 0.0
        return "$param ${active.label(kind).name(value)}"
    }

    /**
     * Fills the currency tokens of a fixed message: `{coins}` / `{coin}` = main plural / singular,
     * `{credits}` / `{credit}` = premium plural / singular. Read at send time, so a reload that
     * changes the names is picked up.
     */
    fun fill(text: String): String {
        if ('{' !in text) return text
        val n = active
        return text.replace("{coins}", n.main.plural).replace("{coin}", n.main.singular)
            .replace("{credits}", n.premium.plural).replace("{credit}", n.premium.singular)
    }

    private val CODE =Regex("[&§][0-9a-fk-orA-FK-OR]|[&§]#[0-9a-fA-F]{6}")

    /**
     * A configured reward name that is only a currency word ("&6Coins", "Credit") shows this
     * server's word instead ("&6Dabloons"), colour codes kept. Display only: the stored definition
     * is never touched. Anything else ("&6Big Coin Bag", "Gold") is returned unchanged.
     */
    fun relabel(name: String, kind: CurrencyKind): String {
        val plain = CODE.replace(name, "").trim()
        val known = buildSet {
            for (gm in ServerGamemode.entries) {
                val l = defaults(gm).label(kind)
                add(l.singular.lowercase()); add(l.plural.lowercase())
            }
        }
        if (plain.lowercase() !in known) return name
        val label = active.label(kind)
        val word = if (plain.lowercase() in setOf(SURVIVAL_DEFAULTS.label(kind).singular.lowercase(), LIFESTEAL_DEFAULTS.label(kind).singular.lowercase()))
            label.singular else label.plural
        val start = name.indexOf(plain)
        return if (start < 0) name else name.substring(0, start) + word + name.substring(start + plain.length)
    }
}
