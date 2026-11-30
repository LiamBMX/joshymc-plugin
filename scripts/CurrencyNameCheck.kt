// Checks the gamemode-specific currency display names (issue #1620): the Bukkit-free
// CurrencyDisplay rules, the formatters that read them, the bundled config.yml section, and that
// reward ids / command scopes stay exactly as they were. The Gradle build has no test source set,
// so it runs through an init script, from the repo root:
//
//   ./gradlew -I scripts/currency-name-check.init.gradle.kts currencyNameCheck
//
// Exits non-zero on the first failed check.

import com.liam.joshymc.communityevent.result.Placement
import com.liam.joshymc.communityevent.result.RewardEntry
import com.liam.joshymc.communityevent.result.RewardKind
import com.liam.joshymc.currency.CurrencyDisplay
import com.liam.joshymc.currency.CurrencyKind
import com.liam.joshymc.currency.CurrencyLabel
import com.liam.joshymc.gamemode.GamemodeAssignments
import com.liam.joshymc.gamemode.GamemodeScope
import com.liam.joshymc.gamemode.LifestealSharedCommands
import com.liam.joshymc.gamemode.ServerGamemode
import com.liam.joshymc.lifesteal.bank.BankRules
import com.liam.joshymc.lifesteal.bounty.BountyMoney
import com.liam.joshymc.lifesteal.bounty.BountyStore
import com.liam.joshymc.lifesteal.quests.RerollRules
import com.liam.joshymc.lootbox.LootboxRewardType
import com.liam.joshymc.manager.PurchaseRewards
import org.bukkit.configuration.file.YamlConfiguration
import java.io.File
import kotlin.system.exitProcess

private var checks = 0

private fun check(name: String, condition: Boolean) {
    checks++
    if (!condition) {
        System.err.println("FAIL: $name")
        exitProcess(1)
    }
}

private val S = ServerGamemode.SURVIVAL
private val L = ServerGamemode.LIFESTEAL

private fun <T> with(gamemode: ServerGamemode, block: () -> T): T {
    val previous = CurrencyDisplay.active
    CurrencyDisplay.active = CurrencyDisplay.defaults(gamemode)
    try {
        return block()
    } finally {
        CurrencyDisplay.active = previous
    }
}

fun main() {
    // ── 1-3. Names and singular/plural ─────────────────────
    val s = CurrencyDisplay.defaults(S)
    val l = CurrencyDisplay.defaults(L)
    check("survival main", s.main.singular == "Coin" && s.main.plural == "Coins" && s.main.symbol == "$")
    check("survival premium", s.premium.singular == "Credit" && s.premium.plural == "Credits")
    check("lifesteal main", l.main.singular == "Dabloon" && l.main.plural == "Dabloons" && l.main.symbol == "")
    check("lifesteal premium", l.premium.singular == "Soulstone" && l.premium.plural == "Soulstones")
    check("singular only for exactly one", l.main.name(1.0) == "Dabloon" && l.main.name(0.0) == "Dabloons" && l.main.name(2.0) == "Dabloons" && l.main.name(1.5) == "Dabloons")
    check("survival amounts keep the symbol", s.main.amount("500.00", 500.0) == "$500.00")
    check("lifesteal amounts in words", l.main.amount("500", 500.0) == "500 Dabloons" && l.main.amount("1", 1.0) == "1 Dabloon")
    check("premium amounts", s.premium.amount("100", 100.0) == "100 Credits" && s.premium.amount("1", 1.0) == "1 Credit" &&
        l.premium.amount("100", 100.0) == "100 Soulstones" && l.premium.amount("1", 1.0) == "1 Soulstone")
    check("default is survival before load", CurrencyDisplay.active == s)

    // ── 4. Gamemode detection (hosted gamemodes, never worlds) ──
    check("survival server", CurrencyDisplay.gamemodeFor(setOf(S)) == S)
    check("dedicated lifesteal server", CurrencyDisplay.gamemodeFor(setOf(L)) == L)
    check("mixed server keeps survival (its economy is Survival's)", CurrencyDisplay.gamemodeFor(setOf(S, L)) == S)
    check("nothing hosted falls back to survival", CurrencyDisplay.gamemodeFor(emptySet()) == S)

    // ── 5/13. Older configs and restarts ───────────────────
    for (gm in ServerGamemode.entries) {
        val r = CurrencyDisplay.resolve(gm) { null }
        check("${gm.id}: missing section = defaults", r.names == CurrencyDisplay.defaults(gm) && r.problems.isEmpty())
        // A restart resolves the same input to the same names.
        check("${gm.id}: deterministic", CurrencyDisplay.resolve(gm) { null } == r)
    }
    val custom = mapOf(
        "currency-display.lifesteal.main.singular" to "Doubloon",
        "currency-display.lifesteal.main.plural" to "Doubloons",
        "currency-display.lifesteal.premium.plural" to "  Shards  ",
        "currency-display.lifesteal.premium.singular" to "&cBad",
        "currency-display.lifesteal.main.symbol" to "TOOLONG",
        "currency-display.survival.main.plural" to "Gold",
    )
    val r = CurrencyDisplay.resolve(L) { custom[it] }
    check("custom names used", r.names.main.singular == "Doubloon" && r.names.main.plural == "Doubloons")
    check("trimmed", r.names.premium.plural == "Shards")
    check("colour codes refused", r.names.premium.singular == "Soulstone" && r.problems.any { it.contains("premium.singular") })
    check("long symbol refused", r.names.main.symbol == "" && r.problems.any { it.contains("main.symbol") })
    check("other gamemode's keys ignored", r.names.main.plural != "Gold")
    val blank = CurrencyDisplay.resolve(S) { if (it.endsWith("main.plural")) "" else if (it.endsWith("premium.plural")) 5 else null }
    check("blank and non-text refused", blank.names == s && blank.problems.size == 2)
    val noSymbol = CurrencyDisplay.resolve(S) { if (it == "currency-display.survival.main.symbol") "" else null }
    check("survival may drop the symbol", noSymbol.names.main.symbol == "" && noSymbol.names.main.amount("5", 5.0) == "5 Coins")
    val premiumSymbol = CurrencyDisplay.resolve(L) { if (it == "currency-display.lifesteal.premium.symbol") "S" else null }
    check("premium never gets a symbol", premiumSymbol.names.premium.symbol == "")

    val bundled = YamlConfiguration.loadConfiguration(File("src/main/resources/config.yml"))
    for (gm in ServerGamemode.entries) {
        val fromFile = CurrencyDisplay.resolve(gm) { bundled.get(it, null) }
        check("bundled config.yml matches the ${gm.id} defaults", fromFile.names == CurrencyDisplay.defaults(gm) && fromFile.problems.isEmpty())
    }

    // ── Formatting through the active names ────────────────
    check("survival bounty money unchanged", with(S) { BountyMoney.format(1_000_000L) == "$10,000" && BountyMoney.format(2_500_050L) == "$25,000.50" })
    check("lifesteal bounty money", with(L) { BountyMoney.format(1_000_000L) == "10,000 Dabloons" && BountyMoney.format(100L) == "1 Dabloon" && BountyMoney.format(50L) == "0.50 Dabloons" })
    check("typed number has no label", with(L) { BountyMoney.formatNumber(2_500_050L) == "25,000.50" } && with(S) { BountyMoney.formatNumber(100L) == "1" })
    check("fill tokens", with(L) { CurrencyDisplay.fill("{coins} {coin} {credits} {credit}") == "Dabloons Dabloon Soulstones Soulstone" } &&
        with(S) { CurrencyDisplay.fill("no {coins}") == "no Coins" } && CurrencyDisplay.fill("plain") == "plain")
    check("bank refusal says Dabloons", with(L) { BankRules.Refusal.INSUFFICIENT_WALLET.message == "You don't have that many Dabloons in your wallet." })
    check("bounty refusal says Dabloons", with(L) { BountyStore.Refusal.INSUFFICIENT_FUNDS.message.contains("Dabloons") })
    check("quest reroll says Soulstones", with(L) { RerollRules.Refusal.INSUFFICIENT_CREDITS.message == "You don't have enough Soulstones for that reroll." })
    check("steal message", with(L) { BankRules.StealRefusal.COOLDOWN.killerMessage!!.contains("Dabloons") } && BankRules.StealRefusal.DISABLED.killerMessage == null)
    check("shield verb", with(L) { BankRules.ShieldAction.BOUNTY_CONTRIBUTION.verb == "add Dabloons to a bounty" })
    check("amountOf", with(L) { CurrencyDisplay.amountOf(CurrencyKind.MAIN, "500") == "500 Dabloons" && CurrencyDisplay.amountOf(CurrencyKind.PREMIUM, "1") == "1 Soulstone" } &&
        with(S) { CurrencyDisplay.amountOf(CurrencyKind.MAIN, "500") == "500 Coins" })

    // ── 9/10. Lootbox and reward display, ids unchanged ────
    check("relabel currency-only names", with(L) {
        CurrencyDisplay.relabel("&6Coins", CurrencyKind.MAIN) == "&6Dabloons" &&
            CurrencyDisplay.relabel("&#FFD700&lCoin", CurrencyKind.MAIN) == "&#FFD700&lDabloon" &&
            CurrencyDisplay.relabel("&bCredits", CurrencyKind.PREMIUM) == "&bSoulstones"
    })
    check("relabel leaves other names", with(L) {
        CurrencyDisplay.relabel("&6Big Coin Bag", CurrencyKind.MAIN) == "&6Big Coin Bag" &&
            CurrencyDisplay.relabel("Gold", CurrencyKind.MAIN) == "Gold" &&
            CurrencyDisplay.relabel("&6Coins", CurrencyKind.PREMIUM) == "&6Coins"
    })
    check("relabel back on survival", with(S) { CurrencyDisplay.relabel("&6Dabloons", CurrencyKind.MAIN) == "&6Coins" && CurrencyDisplay.relabel("&6Coins", CurrencyKind.MAIN) == "&6Coins" })
    check("event reward text", with(L) {
        RewardEntry(Placement.FIRST, RewardKind.COINS, "500", 1).describe() == "500 Dabloons" &&
            RewardEntry(Placement.FIRST, RewardKind.CREDITS, "10", 1).describe() == "10 Soulstones"
    } && with(S) { RewardEntry(Placement.FIRST, RewardKind.COINS, "500", 1).describe() == "500 Coins" })
    check("reward ids unchanged", PurchaseRewards.Kind.COINS.id == "coins" && PurchaseRewards.Kind.CREDITS.id == "credits" &&
        RewardKind.COINS.id == "coins" && RewardKind.CREDITS.id == "credits" &&
        LootboxRewardType.COINS.id == "coins" && LootboxRewardType.CREDITS.id == "credits")
    check("reward specs don't depend on the names", with(L) { RewardEntry(Placement.FIRST, RewardKind.COINS, "500", 1).spec } ==
        with(S) { RewardEntry(Placement.FIRST, RewardKind.COINS, "500", 1).spec })

    // ── 6/11/12/14. Commands, scopes and premium restrictions unchanged ──
    for (cmd in listOf("credits", "creditspay", "cshop", "creditvoucher")) {
        check("$cmd stays Survival-scoped", GamemodeAssignments.COMMANDS[cmd] == GamemodeScope.SURVIVAL)
        check("$cmd is not shared with Lifesteal", cmd !in LifestealSharedCommands.SHARED)
    }
    for (cmd in listOf("balance", "pay", "baltop", "sell", "worth")) {
        check("$cmd still shared with Lifesteal", cmd in LifestealSharedCommands.SHARED)
    }
    check("no new currency command", GamemodeAssignments.COMMANDS.keys.none { it == "dabloons" || it == "soulstones" })
    val pluginYml = File("src/main/resources/plugin.yml").readText()
    check("no dabloons/soulstones aliases registered", !pluginYml.contains("dabloons") && !pluginYml.contains("soulstones"))

    // ── 7. Display never touches balances ──────────────────
    val label = CurrencyLabel("A", "B")
    check("label is pure data", label.amount("1", 1.0) == "1 A" && label == CurrencyLabel("A", "B"))
    val sources = File("src/main/kotlin/com/liam/joshymc/currency").listFiles()!!.joinToString("\n") { it.readText() }
    check("currency package never writes balances", listOf("deposit(", "withdraw(", "setBalance", "databaseManager", "execute(").none { sources.contains(it) })

    println("Currency name checks passed ($checks checks).")
}
