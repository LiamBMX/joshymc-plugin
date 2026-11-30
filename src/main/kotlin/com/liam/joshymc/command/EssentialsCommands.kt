package com.liam.joshymc.command

import com.liam.joshymc.Joshymc
import com.liam.joshymc.gamemode.SurvivalSelfPerks
import com.liam.joshymc.manager.CommunicationsManager
import com.liam.joshymc.util.Msg
import com.liam.joshymc.teleport.CombatTeleportGuard
import com.liam.joshymc.teleport.CombatTeleportRules
import com.liam.joshymc.util.PvpTeleportGuard
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.command.Command
import org.bukkit.command.CommandExecutor
import org.bukkit.command.CommandSender
import org.bukkit.command.TabCompleter
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

// ══════════════════════════════════════════════════════════
//  /back — teleport to last known position
// ══════════════════════════════════════════════════════════

class BackCommand(private val plugin: Joshymc) : CommandExecutor {

    companion object {
        val lastLocations = ConcurrentHashMap<UUID, Location>()
    }

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (!sender.hasPermission("joshymc.back")) {
            Msg.noPermission(sender)
            return true
        }

        val loc = lastLocations[sender.uniqueId]
        if (loc == null) {
            plugin.commsManager.send(sender, Component.text("No previous location found.", NamedTextColor.RED))
            return true
        }

        if (TeleportChecks.checkAndApply(sender, plugin)) return true

        TeleportChecks.teleportWithWarmup(sender, loc, plugin)
        return true
    }
}

/** Listener that tracks last location on teleport and death */
class BackLocationListener(private val plugin: Joshymc) : Listener {
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onTeleport(event: PlayerTeleportEvent) {
        BackCommand.lastLocations[event.player.uniqueId] = event.from
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onDeath(event: PlayerDeathEvent) {
        BackCommand.lastLocations[event.player.uniqueId] = event.player.location
    }
}

// ══════════════════════════════════════════════════════════
//  /gamemode, /gmc, /gms, /gma, /gmsp
// ══════════════════════════════════════════════════════════

class GamemodeCommand(private val plugin: Joshymc) : CommandExecutor, TabCompleter {

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        // Shorthand commands: /gmc, /gms, /gma, /gmsp
        val mode = when (label.lowercase()) {
            "gmc" -> GameMode.CREATIVE
            "gms" -> GameMode.SURVIVAL
            "gma" -> GameMode.ADVENTURE
            "gmsp" -> GameMode.SPECTATOR
            else -> {
                // /gamemode <mode> [player]
                val modeArg = args.getOrNull(0)?.lowercase()
                parseGameMode(modeArg) ?: run {
                    Msg.usage(sender, "/gamemode <c|s|a|sp> [player]")
                    return true
                }
            }
        }

        val requiredPermission = when (mode) {
            GameMode.CREATIVE -> "joshymc.gamemode.creative"
            GameMode.SURVIVAL -> "joshymc.gamemode.survival"
            GameMode.ADVENTURE -> "joshymc.gamemode.adventure"
            GameMode.SPECTATOR -> "joshymc.gamemode.spectator"
            else -> "joshymc.gamemode"
        }
        if (!sender.hasPermission(requiredPermission)) {
            Msg.noPermission(sender)
            return true
        }

        // Target player
        val targetName = when (label.lowercase()) {
            "gmc", "gms", "gma", "gmsp" -> args.getOrNull(0)
            else -> args.getOrNull(1)
        }

        val target: Player = if (targetName != null) {
            if (!sender.hasPermission("joshymc.gamemode.others")) {
                Msg.noPermission(sender)
                return true
            }
            Bukkit.getPlayer(targetName) ?: run {
                Msg.playerNotFound(sender)
                return true
            }
        } else if (sender is Player) {
            sender
        } else {
            Msg.error(sender, "Specify a player.")
            return true
        }

        // Issue #1498 (F-4): ranked participants stay in Survival.
        if (plugin.lifestealRankedManager.refusesStaffAction(sender, target, com.liam.joshymc.lifesteal.ranked.RankedIntegrity.StaffAction.GAMEMODE)) return true
        target.gameMode = mode
        val modeName = mode.name.lowercase().replaceFirstChar { it.uppercase() }

        if (target == sender) {
            plugin.commsManager.send(target, Component.text("Gamemode set to $modeName.", NamedTextColor.GREEN))
        } else {
            plugin.commsManager.send(target, Component.text("Your gamemode was set to $modeName.", NamedTextColor.GREEN))
            if (sender is Player) {
                plugin.commsManager.send(sender, Component.text("Set ${target.name}'s gamemode to $modeName.", NamedTextColor.GREEN))
            }
        }
        return true
    }

    private fun parseGameMode(input: String?): GameMode? {
        return when (input) {
            "c", "creative", "1" -> GameMode.CREATIVE
            "s", "survival", "0" -> GameMode.SURVIVAL
            "a", "adventure", "2" -> GameMode.ADVENTURE
            "sp", "spectator", "3" -> GameMode.SPECTATOR
            else -> null
        }
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        val lowerAlias = alias.lowercase()
        return when {
            lowerAlias in setOf("gmc", "gms", "gma", "gmsp") && args.size == 1 ->
                Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[0], ignoreCase = true) }
            lowerAlias == "gamemode" && args.size == 1 ->
                listOf("creative", "survival", "adventure", "spectator", "c", "s", "a", "sp")
                    .filter { it.startsWith(args[0], ignoreCase = true) }
            lowerAlias == "gamemode" && args.size == 2 ->
                Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[1], ignoreCase = true) }
            else -> emptyList()
        }
    }
}

// ══════════════════════════════════════════════════════════
//  /fly
// ══════════════════════════════════════════════════════════

class FlyCommand(private val plugin: Joshymc) : CommandExecutor, TabCompleter {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        // Survival flight time (Fly Vouchers, issue #1304) lets a player toggle their own
        // flight, including during the landing grace, without joshymc.fly.
        val selfOnTemporaryFlight = sender is Player && args.isEmpty() && plugin.flightTimeManager.hasTemporaryFlight(sender)
        if (!sender.hasPermission("joshymc.fly") && !selfOnTemporaryFlight) {
            Msg.noPermission(sender)
            return true
        }

        val target = if (args.isNotEmpty()) {
            Bukkit.getPlayer(args[0]) ?: run {
                Msg.playerNotFound(sender)
                return true
            }
        } else if (sender is Player) sender else {
            Msg.error(sender, "Specify a player.")
            return true
        }

        val targetingOther = target != sender
        if (targetingOther && !sender.hasPermission("joshymc.fly.others")) {
            Msg.noPermission(sender)
            return true
        }

        // Issue #1498 (F-4): no flight for (or by) ranked participants.
        if (plugin.lifestealRankedManager.refusesStaffAction(sender, target, com.liam.joshymc.lifesteal.ranked.RankedIntegrity.StaffAction.FLY)) return true

        // Block combat-tagged players or players in a PvP arena from flying.
        val blockedReason = when {
            plugin.combatManager.isTagged(target) -> "in combat"
            plugin.arenaManager.playersInArena.containsKey(target.uniqueId) -> "in a PvP arena"
            else -> null
        }
        if (blockedReason != null) {
            plugin.commsManager.send(
                if (sender is Player) sender else target,
                Component.text("Can't toggle flight while $blockedReason.", NamedTextColor.RED)
            )
            return true
        }

        // Flight in the "pvp" world is gated purely on joshymc.fly.pvp — no rank
        // or staff-mode exemptions. Spectators are left alone (see PvpWorldFlightListener).
        if (target.world.name == "pvp" && target.gameMode != GameMode.SPECTATOR && !target.hasPermission("joshymc.fly.pvp")) {
            plugin.commsManager.send(
                if (sender is Player) sender else target,
                Component.text("You cannot use /fly in the PvP world.", NamedTextColor.RED)
            )
            return true
        }

        // Flight in the "spawn" world is gated purely on joshymc.spawn.fly — no
        // rank or staff-mode exemptions. Creative/Spectator are left alone.
        if (target.world.name == "spawn" && target.gameMode != GameMode.SPECTATOR && target.gameMode != GameMode.CREATIVE &&
            !target.hasPermission("joshymc.spawn.fly")
        ) {
            plugin.commsManager.send(
                if (sender is Player) sender else target,
                Component.text("You cannot use /fly in spawn.", NamedTextColor.RED)
            )
            return true
        }

        target.allowFlight = !target.allowFlight
        target.isFlying = target.allowFlight
        // Issue #1470: remember the choice so it comes back after a reconnect or restart
        // (only ever restored while the target may still use /fly).
        plugin.flightTimeManager.setFlightPreference(target.uniqueId, target.allowFlight)

        val state = if (target.allowFlight) "enabled" else "disabled"
        val color = if (target.allowFlight) NamedTextColor.GREEN else NamedTextColor.RED
        plugin.commsManager.send(target, Component.text("Flight $state.", color))
        if (targetingOther && sender is Player) {
            plugin.commsManager.send(sender, Component.text("Flight $state for ${target.name}.", color))
        }
        return true
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        if (args.size == 1 && sender.hasPermission("joshymc.fly.others")) {
            return Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[0], ignoreCase = true) }
        }
        return emptyList()
    }
}

// ══════════════════════════════════════════════════════════
//  /heal
// ══════════════════════════════════════════════════════════

class HealCommand(private val plugin: Joshymc) : CommandExecutor, TabCompleter {

    companion object {
        // Per-player cooldown for self-heal. Staff who use /heal <other> (needs
        // `joshymc.heal.others`) are not rate-limited, and `joshymc.heal.bypass` skips the cooldown.
        val cooldowns = ConcurrentHashMap<UUID, Long>()
        const val COOLDOWN_MS = 3 * 60 * 1000L
    }

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (!sender.hasPermission("joshymc.heal")) {
            Msg.noPermission(sender)
            return true
        }

        // Issue #1381: healing someone else is a staff action. Without this check a donor rank
        // given /heal for itself could heal any player, with no cooldown (it only applies to self).
        if (args.isNotEmpty() && !sender.hasPermission("joshymc.heal.others") && !isSelf(sender, args[0])) {
            Msg.noPermission(sender)
            return true
        }

        val target = resolveTarget(sender, args) ?: return true

        // Issue #1521: /heal on yourself is a Survival perk. Refused outside Survival whatever
        // the permissions (shared/global LuckPerms groups, wildcards), before any cooldown is used.
        if (refusesOutsideSurvival(plugin, sender, target)) return true

        // Issue #1498 (F-4): ranked participants can't be healed (not even out of combat).
        if (plugin.lifestealRankedManager.refusesStaffAction(sender, target, com.liam.joshymc.lifesteal.ranked.RankedIntegrity.StaffAction.HEAL)) return true

        // Block /heal on combat-tagged players to remove the heal-mid-fight
        // exploit. Staff still need to wait until the combat tag clears.
        if (plugin.combatManager.isTagged(target)) {
            plugin.commsManager.send(
                if (sender is Player) sender else target,
                Component.text("Can't heal a player while they're in combat.", NamedTextColor.RED)
            )
            return true
        }

        // Cooldown — only when player heals themselves.
        if (sender is Player && sender == target && !sender.hasPermission("joshymc.heal.bypass")) {
            val now = System.currentTimeMillis()
            val last = cooldowns[sender.uniqueId] ?: 0L
            val remaining = (last + COOLDOWN_MS) - now
            if (remaining > 0) {
                plugin.commsManager.send(
                    sender,
                    Component.text("/heal is on cooldown — ${formatRemaining(remaining)} left.", NamedTextColor.RED)
                )
                return true
            }
            cooldowns[sender.uniqueId] = now
        }

        val maxHealth = target.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH)?.value ?: 20.0
        target.health = maxHealth
        target.foodLevel = 20
        target.saturation = 20f
        target.fireTicks = 0
        // Remove negative effects
        target.activePotionEffects
            .filter { isNegativeEffect(it.type) }
            .forEach { target.removePotionEffect(it.type) }

        plugin.commsManager.send(target, Component.text("You have been healed.", NamedTextColor.GREEN))
        if (target != sender && sender is Player) {
            plugin.commsManager.send(sender, Component.text("Healed ${target.name}.", NamedTextColor.GREEN))
        }
        return true
    }

    private fun isNegativeEffect(type: PotionEffectType): Boolean {
        return type == PotionEffectType.POISON || type == PotionEffectType.WITHER
                || type == PotionEffectType.BLINDNESS || type == PotionEffectType.NAUSEA
                || type == PotionEffectType.HUNGER || type == PotionEffectType.WEAKNESS
                || type == PotionEffectType.SLOWNESS || type == PotionEffectType.MINING_FATIGUE
                || type == PotionEffectType.LEVITATION || type == PotionEffectType.DARKNESS
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        if (args.size == 1 && sender.hasPermission("joshymc.heal.others")) return Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[0], ignoreCase = true) }
        return emptyList()
    }
}

// ══════════════════════════════════════════════════════════
//  /feed
// ══════════════════════════════════════════════════════════

class FeedCommand(private val plugin: Joshymc) : CommandExecutor, TabCompleter {

    companion object {
        val cooldowns = ConcurrentHashMap<UUID, Long>()
        const val COOLDOWN_MS = 3 * 60 * 1000L
    }

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (!sender.hasPermission("joshymc.feed")) {
            Msg.noPermission(sender)
            return true
        }

        // Issue #1381: feeding someone else is a staff action (see /heal).
        if (args.isNotEmpty() && !sender.hasPermission("joshymc.feed.others") && !isSelf(sender, args[0])) {
            Msg.noPermission(sender)
            return true
        }

        val target = resolveTarget(sender, args) ?: return true

        // Issue #1521: /feed on yourself is a Survival perk. Refused outside Survival whatever
        // the permissions (shared/global LuckPerms groups, wildcards), before any cooldown is used.
        if (refusesOutsideSurvival(plugin, sender, target)) return true

        // Issue #1498 (F-4): ranked participants can't be fed.
        if (plugin.lifestealRankedManager.refusesStaffAction(sender, target, com.liam.joshymc.lifesteal.ranked.RankedIntegrity.StaffAction.FEED)) return true

        if (sender is Player && sender == target && !sender.hasPermission("joshymc.feed.bypass")) {
            val now = System.currentTimeMillis()
            val last = cooldowns[sender.uniqueId] ?: 0L
            val remaining = (last + COOLDOWN_MS) - now
            if (remaining > 0) {
                plugin.commsManager.send(
                    sender,
                    Component.text("/feed is on cooldown — ${formatRemaining(remaining)} left.", NamedTextColor.RED)
                )
                return true
            }
            cooldowns[sender.uniqueId] = now
        }

        target.foodLevel = 20
        target.saturation = 20f

        plugin.commsManager.send(target, Component.text("You have been fed.", NamedTextColor.GREEN))
        if (target != sender && sender is Player) {
            plugin.commsManager.send(sender, Component.text("Fed ${target.name}.", NamedTextColor.GREEN))
        }
        return true
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        if (args.size == 1 && sender.hasPermission("joshymc.feed.others")) return Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[0], ignoreCase = true) }
        return emptyList()
    }
}

// ══════════════════════════════════════════════════════════
//  /god — toggle invincibility
// ══════════════════════════════════════════════════════════

class GodCommand(private val plugin: Joshymc) : CommandExecutor, Listener, TabCompleter {

    val godPlayers = ConcurrentHashMap.newKeySet<UUID>()

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (!sender.hasPermission("joshymc.god")) {
            Msg.noPermission(sender)
            return true
        }

        val target = resolveTarget(sender, args) ?: return true

        // Issue #1487: toggling someone else needs its own node (console keeps it, like every `.others`).
        val others = target != sender
        if (others && !sender.hasPermission(OTHERS_PERMISSION)) {
            Msg.noPermission(sender)
            return true
        }

        // Issue #1573: in Lifesteal, God Mode for yourself is staff-only (an explicit staff rank, never a
        // donor or Lifesteal rank), whatever permissions or wildcards a purchased rank carries.
        val godDecision = com.liam.joshymc.gamemode.LifestealSharedCommands.godSelfUse(
            plugin.gamemodeLockManager.gamemodeOf(target.world),
            selfUse = !others,
            enabling = !godPlayers.contains(target.uniqueId),
            isStaff = (sender as? Player)?.let { p -> try { plugin.staffRankManager.rankOf(p) != null } catch (_: Exception) { false } } ?: true,
        )
        if (godDecision == com.liam.joshymc.gamemode.LifestealSharedCommands.GodDecision.STAFF_ONLY) {
            Msg.error(sender, com.liam.joshymc.gamemode.LifestealSharedCommands.GOD_STAFF_ONLY_MESSAGE)
            return true
        }

        // Issue #1498 (F-4): God Mode can't be switched on for (or by) a ranked participant.
        if (!godPlayers.contains(target.uniqueId) && plugin.lifestealRankedManager.refusesStaffAction(sender, target, com.liam.joshymc.lifesteal.ranked.RankedIntegrity.StaffAction.GOD)) return true

        val toggled = if (godPlayers.contains(target.uniqueId)) {
            godPlayers.remove(target.uniqueId)
            false
        } else {
            godPlayers.add(target.uniqueId)
            true
        }

        val state = if (toggled) "enabled" else "disabled"
        val color = if (toggled) NamedTextColor.GREEN else NamedTextColor.RED
        plugin.commsManager.send(target, Component.text("God mode $state.", color))
        if (toggled && plugin.gamemodeLockManager.gamemodeOf(target.world) == com.liam.joshymc.gamemode.ServerGamemode.LIFESTEAL) {
            plugin.commsManager.send(target, Component.text("Kills made in God Mode don't earn hearts, bounties or coins.", NamedTextColor.GRAY))
        }
        if (others) {
            Msg.reply(sender, Component.text("God mode $state for ${target.name}.", color))
        }
        com.liam.joshymc.staff.AdminAudit.log(
            plugin, sender, if (others) "GOD_MODE_OTHER" else "GOD_MODE", target.uniqueId, target.name, "state=$state",
        )
        return true
    }

    companion object {
        const val OTHERS_PERMISSION = "joshymc.god.others"
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onDamage(event: org.bukkit.event.entity.EntityDamageEvent) {
        val player = event.entity as? Player ?: return
        if (godPlayers.contains(player.uniqueId)) {
            event.isCancelled = true
        }
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        if (args.size != 1 || !sender.hasPermission("joshymc.god")) return emptyList()
        if (!sender.hasPermission(OTHERS_PERMISSION)) return listOfNotNull((sender as? Player)?.name).filter { it.startsWith(args[0], ignoreCase = true) }
        return Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[0], ignoreCase = true) }
    }
}

// ══════════════════════════════════════════════════════════
//  /speed — set walk or fly speed
// ══════════════════════════════════════════════════════════

class SpeedCommand(private val plugin: Joshymc) : CommandExecutor, TabCompleter {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (!sender.hasPermission("joshymc.speed")) {
            Msg.noPermission(sender)
            return true
        }

        val speedVal = args.getOrNull(0)?.toFloatOrNull()
        if (speedVal == null || speedVal < 0 || speedVal > 10) {
            Msg.usage(sender, "/speed <0-10> [fly|walk]")
            return true
        }

        val type = args.getOrNull(1)?.lowercase()
        val normalized = (speedVal / 10f).coerceIn(0f, 1f)

        when (type) {
            "fly", "f" -> {
                sender.flySpeed = normalized
                plugin.commsManager.send(sender, Component.text("Fly speed set to $speedVal.", NamedTextColor.GREEN))
            }
            "walk", "w" -> {
                sender.walkSpeed = normalized
                plugin.commsManager.send(sender, Component.text("Walk speed set to $speedVal.", NamedTextColor.GREEN))
            }
            else -> {
                if (sender.isFlying) {
                    sender.flySpeed = normalized
                    plugin.commsManager.send(sender, Component.text("Fly speed set to $speedVal.", NamedTextColor.GREEN))
                } else {
                    sender.walkSpeed = normalized
                    plugin.commsManager.send(sender, Component.text("Walk speed set to $speedVal.", NamedTextColor.GREEN))
                }
            }
        }
        return true
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        return when (args.size) {
            1 -> listOf("1", "2", "3", "5", "10").filter { it.startsWith(args[0]) }
            2 -> listOf("fly", "walk").filter { it.startsWith(args[1], ignoreCase = true) }
            else -> emptyList()
        }
    }
}

// ══════════════════════════════════════════════════════════
//  /tp — teleport to player or coords
// ══════════════════════════════════════════════════════════

class TpCommand(private val plugin: Joshymc) : CommandExecutor, TabCompleter {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (!sender.hasPermission("joshymc.tp")) {
            Msg.noPermission(sender)
            return true
        }

        when (args.size) {
            1 -> {
                // /tp <player>
                val target = Bukkit.getPlayer(args[0]) ?: run {
                    Msg.playerNotFound(sender)
                    return true
                }
                // Issue #1498 (F-4): into a ranked arena only as a spectator (/lifesteal admin ranked spectate).
                if (plugin.lifestealRankedManager.refusesStaffAction(sender, target, com.liam.joshymc.lifesteal.ranked.RankedIntegrity.StaffAction.TELEPORT)) return true
                BackCommand.lastLocations[sender.uniqueId] = sender.location
                PvpTeleportGuard.forced { sender.teleport(target) }
                plugin.commsManager.send(sender, Component.text("Teleported to ${target.name}.", NamedTextColor.GREEN))
            }
            2 -> {
                // /tp <player1> <player2>
                if (!sender.hasPermission("joshymc.tp.others")) {
                    Msg.noPermission(sender)
                    return true
                }
                val p1 = Bukkit.getPlayer(args[0])
                val p2 = Bukkit.getPlayer(args[1])
                if (p1 == null || p2 == null) {
                    Msg.playerNotFound(sender)
                    return true
                }
                // Issue #1498 (F-4): neither end may be a ranked participant.
                if (plugin.lifestealRankedManager.refusesStaffAction(sender, p1, com.liam.joshymc.lifesteal.ranked.RankedIntegrity.StaffAction.TELEPORT)) return true
                if (plugin.lifestealRankedManager.refusesStaffAction(sender, p2, com.liam.joshymc.lifesteal.ranked.RankedIntegrity.StaffAction.TELEPORT)) return true
                BackCommand.lastLocations[p1.uniqueId] = p1.location
                PvpTeleportGuard.forced { p1.teleport(p2) }
                plugin.commsManager.send(sender, Component.text("Teleported ${p1.name} to ${p2.name}.", NamedTextColor.GREEN))
            }
            3 -> {
                // /tp <x> <y> <z>
                val x = args[0].toDoubleOrNull()
                val y = args[1].toDoubleOrNull()
                val z = args[2].toDoubleOrNull()
                if (x == null || y == null || z == null) {
                    plugin.commsManager.send(sender, Component.text("Invalid coordinates.", NamedTextColor.RED))
                    return true
                }
                BackCommand.lastLocations[sender.uniqueId] = sender.location
                sender.teleport(Location(sender.world, x, y, z, sender.location.yaw, sender.location.pitch))
                plugin.commsManager.send(sender, Component.text("Teleported to ${"%.0f".format(x)}, ${"%.0f".format(y)}, ${"%.0f".format(z)}.", NamedTextColor.GREEN))
            }
            else -> {
                Msg.usage(sender, "/tp <player> | /tp <x> <y> <z>")
            }
        }
        return true
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        return when (args.size) {
            1, 2 -> Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args.last(), ignoreCase = true) }
            else -> emptyList()
        }
    }
}

// ══════════════════════════════════════════════════════════
//  /tphere — teleport player to you
// ══════════════════════════════════════════════════════════

class TpHereCommand(private val plugin: Joshymc) : CommandExecutor, TabCompleter {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (!sender.hasPermission("joshymc.tphere")) {
            Msg.noPermission(sender)
            return true
        }
        if (args.isEmpty()) {
            Msg.usage(sender, "/tphere <player>")
            return true
        }
        val target = Bukkit.getPlayer(args[0]) ?: run {
            Msg.playerNotFound(sender)
            return true
        }
        // Issue #1498 (F-4): a ranked participant can't be pulled out of their match.
        if (plugin.lifestealRankedManager.refusesStaffAction(sender, target, com.liam.joshymc.lifesteal.ranked.RankedIntegrity.StaffAction.TELEPORT_HERE)) return true
        BackCommand.lastLocations[target.uniqueId] = target.location
        PvpTeleportGuard.forced { target.teleport(sender) }
        plugin.commsManager.send(sender, Component.text("Teleported ${target.name} to you.", NamedTextColor.GREEN))
        plugin.commsManager.send(target, Component.text("You were teleported to ${sender.name}.", NamedTextColor.GREEN))
        return true
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        if (args.size == 1) return Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[0], ignoreCase = true) }
        return emptyList()
    }
}

// ══════════════════════════════════════════════════════════
//  /invsee — view another player's inventory
// ══════════════════════════════════════════════════════════

class InvseeCommand(private val plugin: Joshymc) : CommandExecutor, TabCompleter {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (!sender.hasPermission("joshymc.invsee")) {
            Msg.noPermission(sender)
            return true
        }
        if (args.isEmpty()) {
            Msg.usage(sender, "/invsee <player>")
            return true
        }
        val online = Bukkit.getPlayer(args[0])
        if (online != null) {
            // Read-only unless joshymc.invsee.edit; never live for ranked-held players or
            // protected staff; audited (issue #1353).
            com.liam.joshymc.staff.InvseeAccess.open(plugin, sender, online,
                canEdit = sender.hasPermission(com.liam.joshymc.staff.InvseeRules.EDIT_PERMISSION), auditAction = "INVSEE")
            return true
        }
        val offline = plugin.playerResolver.resolve(args[0])
        if (offline == null || !offline.hasPlayedBefore()) {
            Msg.playerNotFound(sender)
            return true
        }
        plugin.adminManager.openOfflineInvsee(sender, offline.uniqueId, offline.name ?: args[0])
        return true
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        if (args.size == 1) return Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[0], ignoreCase = true) }
        return emptyList()
    }
}

// ══════════════════════════════════════════════════════════
//  /enderchest — open your or another player's ender chest
// ══════════════════════════════════════════════════════════

class EnderchestCommand(private val plugin: Joshymc) : CommandExecutor, TabCompleter {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (!sender.hasPermission("joshymc.enderchest")) {
            Msg.noPermission(sender)
            return true
        }

        if (args.size >= 2 && args[1].equals("clear", ignoreCase = true)) {
            if (!sender.hasPermission("joshymc.enderchest.clear")) {
                Msg.noPermission(sender)
                return true
            }
            val online = Bukkit.getPlayer(args[0])
            val offline = online ?: plugin.playerResolver.resolve(args[0])?.takeIf { it.hasPlayedBefore() }
            val targetUuid = online?.uniqueId ?: offline?.uniqueId
            val targetName = online?.name ?: offline?.name
            if (targetUuid == null || targetName == null) {
                Msg.playerNotFound(sender)
                return true
            }

            plugin.enderChestManager.clear(targetUuid)
            plugin.adminManager.clearCachedEnderchest(targetUuid)
            plugin.adminManager.logAction(sender, "ENDERCHEST_CLEAR", Bukkit.getOfflinePlayer(targetUuid))
            plugin.commsManager.send(sender, Component.text("Cleared $targetName's Ender Chest.", NamedTextColor.GREEN))
            return true
        }

        if (args.isNotEmpty() && sender.hasPermission("joshymc.enderchest.others")) {
            val online = Bukkit.getPlayer(args[0])
            // Issue #1599: on Lifesteal staff only inspect: a read-only copy, so nothing can be taken out
            // of (or put into) a player's Ender Chest, e.g. one held by a ranked match.
            if (online != null && online != sender &&
                plugin.gamemodeLockManager.gamemodeOf(sender) == com.liam.joshymc.gamemode.ServerGamemode.LIFESTEAL) {
                openReadOnly(sender, online)
                return true
            }
            if (online != null) {
                plugin.enderChestManager.open(sender, online)
                return true
            }
            val offline = plugin.playerResolver.resolve(args[0])
            if (offline == null || !offline.hasPlayedBefore()) {
                Msg.playerNotFound(sender)
                return true
            }
            plugin.adminManager.openOfflineEnderchest(sender, offline.uniqueId, offline.name ?: args[0])
            return true
        }

        plugin.enderChestManager.open(sender, sender)
        return true
    }

    /** A copy of [target]'s 54-slot Ender Chest in a click-proof GUI (vanilla slots + JoshyMC's extra storage). */
    private fun openReadOnly(viewer: Player, target: Player) {
        val gui = com.liam.joshymc.gui.CustomGui(
            Component.text("EC: ${target.name} (view)", NamedTextColor.DARK_PURPLE)
                .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false),
            54
        )
        target.enderChest.contents.forEachIndexed { i, item -> if (item != null && i < 27) gui.inventory.setItem(i, item.clone()) }
        for ((slot, item) in plugin.enderChestManager.snapshotExtra(target.uniqueId)) {
            if (slot in 0 until com.liam.joshymc.manager.EnderChestManager.EXTRA_SLOTS) gui.inventory.setItem(27 + slot, item.clone())
        }
        plugin.guiManager.open(viewer, gui)
        plugin.adminManager.logAction(viewer, "ENDERCHEST_VIEW", target)
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        if (args.size == 1) return Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[0], ignoreCase = true) }
        if (args.size == 2 && sender.hasPermission("joshymc.enderchest.clear")) {
            return listOf("clear").filter { it.startsWith(args[1], ignoreCase = true) }
        }
        return emptyList()
    }
}

// ══════════════════════════════════════════════════════════
//  /hat — put held item on your head
// ══════════════════════════════════════════════════════════

class HatCommand(private val plugin: Joshymc) : CommandExecutor {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (!sender.hasPermission("joshymc.hat")) {
            Msg.noPermission(sender)
            return true
        }
        val item = sender.inventory.itemInMainHand
        if (item.type == Material.AIR) {
            plugin.commsManager.send(sender, Component.text("Hold an item to wear as a hat.", NamedTextColor.RED))
            return true
        }
        val currentHelmet = sender.inventory.helmet
        sender.inventory.setHelmet(item.clone())
        sender.inventory.setItemInMainHand(currentHelmet ?: ItemStack(Material.AIR))
        plugin.commsManager.send(sender, Component.text("Hat equipped!", NamedTextColor.GREEN))
        return true
    }
}

// ══════════════════════════════════════════════════════════
//  /craft — open crafting table anywhere
// ══════════════════════════════════════════════════════════

class CraftCommand(private val plugin: Joshymc) : CommandExecutor {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (!sender.hasPermission("joshymc.craft")) {
            Msg.noPermission(sender)
            return true
        }
        sender.openWorkbench(null, true)
        return true
    }
}

// ══════════════════════════════════════════════════════════
//  /anvil — open anvil anywhere
// ══════════════════════════════════════════════════════════

class AnvilCommand(private val plugin: Joshymc) : CommandExecutor {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (!sender.hasPermission("joshymc.anvil")) {
            Msg.noPermission(sender)
            return true
        }
        sender.openAnvil(null, true)
        return true
    }
}

// ══════════════════════════════════════════════════════════
//  /smithing — open a smithing table anywhere
// ══════════════════════════════════════════════════════════

class SmithingCommand(private val plugin: Joshymc) : CommandExecutor {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (!sender.hasPermission("joshymc.smithing")) {
            Msg.noPermission(sender)
            return true
        }
        // Bukkit doesn't expose openSmithingTable directly; use the inventory
        // type. The portable=true flag matches /craft and /anvil behaviour.
        @Suppress("DEPRECATION")
        val view = sender.openInventory(
            org.bukkit.Bukkit.createInventory(sender, org.bukkit.event.inventory.InventoryType.SMITHING)
        )
        return true
    }
}

// ══════════════════════════════════════════════════════════
//  /stonecutter — open a stonecutter anywhere
// ══════════════════════════════════════════════════════════

class StonecutterCommand(private val plugin: Joshymc) : CommandExecutor {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (!sender.hasPermission("joshymc.stonecutter")) {
            Msg.noPermission(sender)
            return true
        }
        // Bukkit doesn't expose openStonecutter directly; use the inventory
        // type. Matches the /smithing and /anvil portable-workstation pattern.
        @Suppress("DEPRECATION")
        sender.openInventory(
            org.bukkit.Bukkit.createInventory(sender, org.bukkit.event.inventory.InventoryType.STONECUTTER)
        )
        return true
    }
}

// ══════════════════════════════════════════════════════════
//  /repair — repair the held item, or all worn equipment with `all`
// ══════════════════════════════════════════════════════════

class RepairCommand(private val plugin: Joshymc) : CommandExecutor, TabCompleter {
    companion object {
        const val COST_HAND = 50_000.0
        const val COST_ALL  = 500_000.0
    }

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }

        // Combat-tagged players can't use /repair to fix gear mid-fight.
        if (plugin.combatManager.isTagged(sender)) {
            plugin.commsManager.send(sender, Component.text("Can't repair while in combat.", NamedTextColor.RED))
            return true
        }

        val mode = args.getOrNull(0)?.lowercase() ?: "hand"
        when (mode) {
            "hand" -> {
                if (!sender.hasPermission("joshymc.repair.hand")) {
                    Msg.noPermission(sender)
                    return true
                }
                val balance = plugin.economyManager.getBalance(sender.uniqueId)
                if (balance < COST_HAND) {
                    plugin.commsManager.send(sender, Component.text("You need \$${"%.0f".format(COST_HAND)} to repair your held item.", NamedTextColor.RED))
                    return true
                }
                val repaired = if (repairItem(sender.inventory.itemInMainHand)) 1 else 0
                if (repaired == 0) {
                    plugin.commsManager.send(sender, Component.text("Nothing to repair.", NamedTextColor.GRAY))
                } else {
                    plugin.economyManager.withdraw(sender.uniqueId, COST_HAND)
                    plugin.commsManager.send(sender, Component.text("Repaired held item for \$${"%.0f".format(COST_HAND)}.", NamedTextColor.GREEN))
                    sender.playSound(sender.location, org.bukkit.Sound.BLOCK_ANVIL_USE, 0.6f, 1.4f)
                }
            }
            "all" -> {
                if (!sender.hasPermission("joshymc.repair.all")) {
                    Msg.noPermission(sender)
                    return true
                }
                val balance = plugin.economyManager.getBalance(sender.uniqueId)
                if (balance < COST_ALL) {
                    plugin.commsManager.send(sender, Component.text("You need \$${"%.0f".format(COST_ALL)} to repair all items.", NamedTextColor.RED))
                    return true
                }
                var repaired = 0
                for (item in sender.inventory.contents) {
                    if (repairItem(item)) repaired++
                }
                for (armor in sender.inventory.armorContents) {
                    if (armor != null && repairItem(armor)) repaired++
                }
                if (repairItem(sender.inventory.itemInOffHand)) repaired++
                if (repaired == 0) {
                    plugin.commsManager.send(sender, Component.text("Nothing to repair.", NamedTextColor.GRAY))
                } else {
                    plugin.economyManager.withdraw(sender.uniqueId, COST_ALL)
                    plugin.commsManager.send(sender, Component.text("Repaired $repaired item${if (repaired != 1) "s" else ""} for \$${"%.0f".format(COST_ALL)}.", NamedTextColor.GREEN))
                    sender.playSound(sender.location, org.bukkit.Sound.BLOCK_ANVIL_USE, 0.6f, 1.4f)
                }
            }
            else -> {
                Msg.usage(sender, "/repair [hand|all]")
            }
        }
        return true
    }

    /** Reset durability on a Damageable item. Returns true if it changed. */
    private fun repairItem(item: org.bukkit.inventory.ItemStack?): Boolean {
        if (item == null || item.type.isAir) return false
        val meta = item.itemMeta ?: return false
        if (meta !is org.bukkit.inventory.meta.Damageable) return false
        if (meta.damage <= 0) return false
        meta.damage = 0
        item.itemMeta = meta
        return true
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        if (args.size == 1) return listOf("hand", "all").filter { it.startsWith(args[0], ignoreCase = true) }
        return emptyList()
    }
}

// ══════════════════════════════════════════════════════════
//  /smite — strike lightning at target player
// ══════════════════════════════════════════════════════════

class SmiteCommand(private val plugin: Joshymc) : CommandExecutor, TabCompleter {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (!sender.hasPermission("joshymc.smite")) {
            Msg.noPermission(sender)
            return true
        }
        if (args.isEmpty()) {
            // Strike at sender's crosshair
            if (sender !is Player) { Msg.error(sender, "Specify a player."); return true }
            val target = sender.getTargetBlockExact(100)
            if (target != null) sender.world.strikeLightning(target.location)
            return true
        }
        val target = Bukkit.getPlayer(args[0]) ?: run {
            Msg.playerNotFound(sender)
            return true
        }
        // Issue #1498 (F-4): staff damage can't decide a ranked match.
        if (plugin.lifestealRankedManager.refusesStaffAction(sender, target, com.liam.joshymc.lifesteal.ranked.RankedIntegrity.StaffAction.SMITE)) return true
        target.world.strikeLightning(target.location)
        if (sender is Player) plugin.commsManager.send(sender, Component.text("Struck ${target.name} with lightning.", NamedTextColor.GREEN))
        return true
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        if (args.size == 1) return Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[0], ignoreCase = true) }
        return emptyList()
    }
}

// ══════════════════════════════════════════════════════════
//  /top — teleport to highest block
// ══════════════════════════════════════════════════════════

class TopCommand(private val plugin: Joshymc) : CommandExecutor {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (!sender.hasPermission("joshymc.top")) {
            Msg.noPermission(sender)
            return true
        }
        if (TeleportChecks.checkAndApply(sender, plugin)) return true

        val highest = sender.world.getHighestBlockAt(sender.location)
        val dest = highest.location.add(0.5, 1.0, 0.5).apply { yaw = sender.location.yaw; pitch = sender.location.pitch }
        TeleportChecks.teleportWithWarmup(sender, dest, plugin)
        return true
    }
}

// ══════════════════════════════════════════════════════════
//  /sudo — force a player to run a command
// ══════════════════════════════════════════════════════════

class SudoCommand(private val plugin: Joshymc) : CommandExecutor, TabCompleter {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (!sender.hasPermission("joshymc.sudo")) {
            Msg.noPermission(sender)
            return true
        }
        if (args.size < 2) {
            Msg.usage(sender, "/sudo <player> <command...>")
            return true
        }
        val target = Bukkit.getPlayer(args[0]) ?: run {
            Msg.playerNotFound(sender)
            return true
        }
        val cmd = args.drop(1).joinToString(" ").removePrefix("/")
        // The command runs with the target's permissions (issue #1383): players may only sudo
        // players below them, and never permission/operator/economy/console-type commands.
        if (sender is Player) {
            if (target.uniqueId != sender.uniqueId) {
                plugin.staffRankManager.protectionProblem(sender, target.uniqueId)?.let { Msg.error(sender, it); return true }
            }
            // One policy for every run-as-someone-else path (issue #1353).
            com.liam.joshymc.staff.DelegatedCommands.problem(cmd, com.liam.joshymc.staff.DelegatedCommandRules.Context.SUDO)?.let {
                Msg.error(sender, it)
                return true
            }
        }
        // Issue #1498 (F-5): performCommand skips the ranked command listener, so the ranked
        // allowlist is checked here for every sender (console too), and pending restores wait.
        if (!plugin.lifestealRankedManager.holds(target) && plugin.lifestealRankedManager.refusesStaffAction(sender, target, com.liam.joshymc.lifesteal.ranked.RankedIntegrity.StaffAction.SUDO)) return true
        com.liam.joshymc.staff.DelegatedCommands.rankedProblem(plugin, target, cmd, "sudo by ${sender.name}")?.let {
            Msg.error(sender, it)
            return true
        }
        // The whole command line, not just the label (issue #1353): amounts and recipients matter.
        com.liam.joshymc.staff.AdminAudit.log(plugin, sender, "SUDO", target.uniqueId, target.name, "command=/${cmd.take(240)}")
        target.performCommand(cmd)
        if (sender is Player) plugin.commsManager.send(sender, Component.text("Forced ${target.name} to run: /$cmd", NamedTextColor.GREEN))
        return true
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        if (args.size == 1) return Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[0], ignoreCase = true) }
        return emptyList()
    }
}

// ══════════════════════════════════════════════════════════
//  /msg + /reply — private messaging
// ══════════════════════════════════════════════════════════

class MsgCommand(private val plugin: Joshymc) : CommandExecutor, TabCompleter {

    companion object {
        val lastMessaged = ConcurrentHashMap<UUID, UUID>() // sender -> target for /r
    }

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (args.size < 2) {
            Msg.usage(sender, "/msg <player> <message>")
            return true
        }
        val target = Bukkit.getPlayer(args[0]) ?: run {
            Msg.playerNotFound(sender)
            return true
        }
        // Mutes, Lifesteal privacy/vanish/filters, ignores and the personal-messages toggle (issue #1430).
        PrivateMessages.send(plugin, sender, target, args.drop(1).joinToString(" "))
        return true
    }

    override fun onTabComplete(sender: CommandSender, command: Command, alias: String, args: Array<out String>): List<String> {
        if (args.size == 1) {
            // Lifesteal never suggests players hidden from the sender (vanished staff, issue #1430).
            val hideHidden = sender is Player && plugin.lifestealSocialManager.active && plugin.lifestealSocialManager.isLifesteal(sender)
            return Bukkit.getOnlinePlayers()
                .filter { !hideHidden || (sender as Player).canSee(it) }
                .map { it.name }.filter { it.startsWith(args[0], ignoreCase = true) }
        }
        return emptyList()
    }
}

class ReplyCommand(private val plugin: Joshymc) : CommandExecutor {
    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (args.isEmpty()) {
            Msg.usage(sender, "/r <message>")
            return true
        }
        val targetUuid = MsgCommand.lastMessaged[sender.uniqueId]
        if (targetUuid == null) {
            plugin.commsManager.send(sender, Component.text("No one to reply to.", NamedTextColor.RED))
            return true
        }
        val target = Bukkit.getPlayer(targetUuid) ?: run {
            plugin.commsManager.send(sender, Component.text("That player is offline.", NamedTextColor.RED))
            return true
        }
        PrivateMessages.send(plugin, sender, target, args.joinToString(" "), viaReply = true)
        return true
    }
}

// ══════════════════════════════════════════════════════════
//  Utility — resolve target player from args
// ══════════════════════════════════════════════════════════

// ══════════════════════════════════════════════════════════
//  Teleport cooldown + combat check utilities
// ══════════════════════════════════════════════════════════

object TeleportChecks {
    private val teleportCooldowns = ConcurrentHashMap<UUID, Long>()
    private val pendingTeleports = ConcurrentHashMap<UUID, Int>() // player -> task ID
    private val inFlight: MutableSet<UUID> = ConcurrentHashMap.newKeySet()
    private const val TP_COOLDOWN_MS = 3000L
    private const val WARMUP_TICKS = 60L // 3 seconds

    /**
     * Returns true if the player should be blocked from teleporting (combat or cooldown).
     */
    fun checkAndApply(player: Player, plugin: com.liam.joshymc.Joshymc): Boolean {
        // Frozen check
        if (plugin.adminManager.isFrozen(player.uniqueId)) {
            plugin.commsManager.send(player, Component.text("You are frozen and cannot teleport!", NamedTextColor.RED))
            return true
        }

        // Combat check
        if (CombatTeleportGuard.blocks(plugin, player)) return true

        if (!player.hasPermission("joshymc.tp.nocooldown")) {
            val now = System.currentTimeMillis()
            val lastTp = teleportCooldowns.getOrDefault(player.uniqueId, 0L)
            val remaining = TP_COOLDOWN_MS - (now - lastTp)
            if (remaining > 0) {
                plugin.commsManager.send(player, Component.text("Teleport cooldown: ${(remaining / 1000) + 1}s remaining.", NamedTextColor.RED))
                return true
            }
        }

        return false
    }

    /**
     * Schedule a teleport with a 3-second warmup. Player must stand still.
     * If they move, teleport is cancelled.
     * Bypass warmup with joshymc.tp.nocooldown permission.
     */
    fun teleportWithWarmup(player: Player, destination: Location, plugin: com.liam.joshymc.Joshymc, onComplete: (() -> Unit)? = null) {
        // Callers normally ran checkAndApply already; this covers any path that didn't, and the
        // staff no-warmup branch below (issue #1356).
        if (CombatTeleportGuard.blocks(plugin, player)) return
        if (PvpTeleportGuard.blocks(plugin, player, destination)) return

        if (!destination.isWorldLoaded) {
            plugin.commsManager.send(player, Component.text("That destination's world isn't loaded.", NamedTextColor.RED))
            return
        }

        // Bypass warmup for staff
        if (player.hasPermission("joshymc.tp.nocooldown")) {
            teleportNow(player, destination, plugin) { onComplete?.invoke() }
            return
        }

        // Cancel any existing pending teleport (its countdown included, so no stray messages).
        pendingTeleports.remove(player.uniqueId)?.let { Bukkit.getScheduler().cancelTask(it) }

        val startLoc = player.location.clone()
        plugin.commsManager.send(player, Component.text("Teleporting in 3 seconds... don't move!", NamedTextColor.YELLOW))

        // One task for the whole countdown, checked every second: whatever stops it (quit, moving,
        // a combat tag) cancels it once, so the teleport can't run later and no message repeats.
        var step = 0
        var taskId = -1
        taskId = Bukkit.getScheduler().scheduleSyncRepeatingTask(plugin, {
            step++
            val finished = step * 20L >= WARMUP_TICKS
            val outcome = CombatTeleportRules.warmupStep(
                online = player.isOnline,
                moved = player.isOnline && hasMoved(player, startLoc),
                tagged = player.isOnline && plugin.combatManager.isTagged(player),
                finished = finished,
            )
            if (outcome != CombatTeleportRules.WarmupStep.CONTINUE) {
                Bukkit.getScheduler().cancelTask(taskId)
                pendingTeleports.remove(player.uniqueId, taskId)
            }
            when (outcome) {
                CombatTeleportRules.WarmupStep.CONTINUE ->
                    plugin.commsManager.send(player, Component.text("Teleporting in ${(WARMUP_TICKS / 20) - step}...", NamedTextColor.YELLOW))
                CombatTeleportRules.WarmupStep.CANCEL_OFFLINE -> {}
                CombatTeleportRules.WarmupStep.CANCEL_MOVED -> cancelWarmup(player, plugin)
                CombatTeleportRules.WarmupStep.CANCEL_COMBAT -> CombatTeleportGuard.notifyCancelled(plugin, player)
                CombatTeleportRules.WarmupStep.TELEPORT -> {
                    // Re-check: the player (or a /tpa partner) may have crossed into the PvP world during the warmup.
                    if (PvpTeleportGuard.blocks(plugin, player, destination)) return@scheduleSyncRepeatingTask
                    teleportNow(player, destination, plugin) {
                        plugin.commsManager.send(player, Component.text("Teleported!", NamedTextColor.GREEN))
                        player.playSound(player.location, Sound.ENTITY_ENDERMAN_TELEPORT, 0.5f, 1.2f)
                        onComplete?.invoke()
                    }
                }
            }
        }, 20L, 20L)

        if (taskId != -1) pendingTeleports[player.uniqueId] = taskId
    }

    /**
     * Loads the destination chunk off the main thread, then teleports (issue #1241): a sync
     * teleport into an unloaded chunk loads it on the main thread, stalling everyone's movement.
     * One teleport per player in flight, and [onSuccess] runs once, on the main thread, only
     * when the teleport went through.
     */
    private fun teleportNow(player: Player, destination: Location, plugin: com.liam.joshymc.Joshymc, onSuccess: () -> Unit) {
        if (!inFlight.add(player.uniqueId)) {
            plugin.commsManager.send(player, Component.text("You're already being teleported.", NamedTextColor.RED))
            return
        }
        val from = player.location
        player.teleportAsync(destination).whenComplete { ok, error ->
            val finish = Runnable {
                inFlight.remove(player.uniqueId)
                if (error != null) plugin.logger.warning("Teleport of ${player.name} to ${destination.world?.name} failed: ${error.message}")
                if (ok != true || error != null || !player.isOnline) return@Runnable
                BackCommand.lastLocations[player.uniqueId] = from
                teleportCooldowns[player.uniqueId] = System.currentTimeMillis()
                onSuccess()
            }
            if (Bukkit.isPrimaryThread()) finish.run()
            else if (plugin.isEnabled) Bukkit.getScheduler().runTask(plugin, finish)
            else inFlight.remove(player.uniqueId)
        }
    }

    private fun hasMoved(player: Player, start: Location): Boolean {
        val loc = player.location
        return loc.blockX != start.blockX || loc.blockY != start.blockY || loc.blockZ != start.blockZ
    }

    private fun cancelWarmup(player: Player, plugin: com.liam.joshymc.Joshymc) {
        pendingTeleports.remove(player.uniqueId)
        plugin.commsManager.send(player, Component.text("Teleport cancelled — you moved!", NamedTextColor.RED))
    }
}

// ══════════════════════════════════════════════════════════
//  /trash — disposable inventory
// ══════════════════════════════════════════════════════════

class TrashCommand(private val plugin: Joshymc) : CommandExecutor, Listener {

    companion object {
        private const val TRASH_TITLE = "&c&lTrash"
    }

    private val trashTitle: Component by lazy { plugin.commsManager.parseLegacy(TRASH_TITLE) }

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (sender !is Player) { Msg.playersOnly(sender); return true }
        if (!sender.hasPermission("joshymc.trash")) {
            Msg.noPermission(sender)
            return true
        }

        val inv = Bukkit.createInventory(null, 54, trashTitle)
        sender.openInventory(inv)
        return true
    }

    @EventHandler
    fun onClose(event: org.bukkit.event.inventory.InventoryCloseEvent) {
        val player = event.player as? Player ?: return
        val view = event.view
        if (view.title() != trashTitle) return

        // Items are already gone (virtual inventory)
        player.playSound(player.location, Sound.BLOCK_LAVA_EXTINGUISH, 0.5f, 1.2f)
        plugin.commsManager.send(player, Component.text("Trash emptied.", NamedTextColor.GRAY))
    }
}

private fun formatRemaining(ms: Long): String {
    val totalSeconds = (ms + 999) / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return when {
        minutes > 0 -> "${minutes}m ${seconds}s"
        else -> "${seconds}s"
    }
}

/** True when [name] is [sender]'s own name, so `/heal <own name>` stays a self-heal. */
/**
 * Self-use `/heal` and `/feed` only work in Survival (issue #1521, [SurvivalSelfPerks]); healing
 * or feeding another player stays a staff action (`.others`). True when refused (message sent).
 */
private fun refusesOutsideSurvival(plugin: Joshymc, sender: CommandSender, target: Player): Boolean {
    val selfUse = sender is Player && sender == target
    // Issue #1622: joshymc.gamemode.free lifts this gamemode guard for the holder's own use (the
    // command's permission was already checked; /heal <other> keeps its .others node).
    if (selfUse && plugin.gamemodeLockManager.bypasses(sender)) return false
    val decision = SurvivalSelfPerks.decide(plugin.gamemodeLockManager.gamemodeOf(target), selfUse)
    if (decision == SurvivalSelfPerks.Decision.ALLOWED) return false
    Msg.error(sender, SurvivalSelfPerks.SURVIVAL_ONLY_MESSAGE)
    return true
}

private fun isSelf(sender: CommandSender, name: String): Boolean = sender is Player && sender.name.equals(name, ignoreCase = true)

private fun resolveTarget(sender: CommandSender, args: Array<out String>): Player? {
    return if (args.isNotEmpty()) {
        Bukkit.getPlayer(args[0]) ?: run {
            Msg.playerNotFound(sender)
            null
        }
    } else if (sender is Player) {
        sender
    } else {
        Msg.error(sender, "Specify a player.")
        null
    }
}
