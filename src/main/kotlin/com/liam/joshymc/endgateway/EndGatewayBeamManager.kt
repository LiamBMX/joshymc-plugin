package com.liam.joshymc.endgateway

import com.liam.joshymc.Joshymc
import org.bukkit.Bukkit
import org.bukkit.Chunk
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.EndGateway
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.world.ChunkLoadEvent
import org.bukkit.event.world.ChunkUnloadEvent
import org.bukkit.event.world.WorldLoadEvent
import org.bukkit.event.world.WorldUnloadEvent
import org.bukkit.scheduler.BukkitTask
import java.util.UUID

/**
 * Hides the purple beams of End Gateways in spawn (issue #1614); see [EndGatewayBeamRules] for
 * how the beam works and why keeping the gateway's `age` in range suppresses it.
 *
 * - The gateway block, its block entity, exit location and texture are never replaced; only
 *   `age` changes (`EndGateway.setAge` + `update(true, false)`, no physics, no neighbours).
 * - Gateways are found from block-entity lists only (never block scans): when a chunk of an
 *   affected world loads, at start/reload, when a gateway is placed, and every
 *   [EndGatewayBeamRules.DISCOVERY_EVERY_SWEEPS] passes over loaded chunks of affected worlds
 *   (catches WorldEdit / `/setblock` gateways in chunks that never unload).
 * - One 30 s task touches only the tracked gateways and writes only those that need it.
 * - Nothing is stored: the new `age` is saved with the chunk, so restarts need nothing extra,
 *   and players joining get the chunk with a beam-free age.
 */
class EndGatewayBeamManager(private val plugin: Joshymc) : Listener {

    private data class ChunkRef(val world: UUID, val x: Int, val z: Int)
    private data class Pos(val x: Int, val y: Int, val z: Int)

    @Volatile
    var settings: EndGatewayBeamRules.Settings = EndGatewayBeamRules.settings(false, false, false, null)
        private set

    private val tracked = HashMap<ChunkRef, MutableSet<Pos>>()
    private var task: BukkitTask? = null
    private var sweeps = 0

    fun start() {
        val section = plugin.config.getConfigurationSection("end-gateway-beams")
        settings = EndGatewayBeamRules.settings(
            enabled = section?.getBoolean("enabled", true) ?: true,
            suppressInSpawn = section?.getBoolean("suppress-in-spawn", true) ?: true,
            affectNaturalGateways = section?.getBoolean("affect-natural-gateways", false) ?: false,
            spawnWorlds = if (section?.isList("spawn-worlds") == true) section.getStringList("spawn-worlds") else null,
        )
        tracked.clear()
        sweeps = 0
        if (settings.inactive) {
            plugin.logger.info("[EndGatewayBeams] End Gateway beam suppression is off.")
            return
        }
        plugin.server.pluginManager.registerEvents(this, plugin)
        for (world in Bukkit.getWorlds()) discoverWorld(world)
        task = Bukkit.getScheduler().runTaskTimer(
            plugin, Runnable { sweep() }, EndGatewayBeamRules.SWEEP_TICKS, EndGatewayBeamRules.SWEEP_TICKS,
        )
        plugin.logger.info(
            "[EndGatewayBeams] Suppressing End Gateway beams in ${settings.spawnWorlds.joinToString().ifEmpty { "no spawn worlds" }}" +
                (if (settings.affectNaturalGateways) " and End dimensions" else "") +
                " (${trackedCount()} gateway(s) loaded).",
        )
    }

    fun stop() {
        task?.cancel()
        task = null
        HandlerList.unregisterAll(this)
        tracked.clear()
    }

    /** Diagnostics/tests: how many gateways are currently tracked. */
    fun trackedCount(): Int = tracked.values.sumOf { it.size }

    private fun applies(world: World): Boolean =
        EndGatewayBeamRules.applies(settings, world.name, world.environment == World.Environment.THE_END)

    // ── Events ──────────────────────────────────────────────────────────

    @EventHandler(priority = EventPriority.MONITOR)
    fun onChunkLoad(event: ChunkLoadEvent) {
        if (!applies(event.world)) return
        val chunk = event.chunk
        // A tick later so the chunk is fully in the world before its block entities are written.
        Bukkit.getScheduler().runTask(plugin, Runnable { if (chunk.isLoaded) discoverChunk(chunk) })
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onChunkUnload(event: ChunkUnloadEvent) {
        tracked.remove(ChunkRef(event.world.uid, event.chunk.x, event.chunk.z))
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onWorldLoad(event: WorldLoadEvent) {
        discoverWorld(event.world)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onWorldUnload(event: WorldUnloadEvent) {
        val uid = event.world.uid
        tracked.keys.removeIf { it.world == uid }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlace(event: BlockPlaceEvent) {
        if (event.blockPlaced.type != Material.END_GATEWAY || !applies(event.blockPlaced.world)) return
        val block = event.blockPlaced
        // The block entity exists once the placement has finished.
        Bukkit.getScheduler().runTask(plugin, Runnable { track(block) })
    }

    // ── Discovery / maintenance ─────────────────────────────────────────

    private fun discoverWorld(world: World) {
        if (!applies(world)) return
        for (chunk in world.loadedChunks) discoverChunk(chunk)
    }

    private fun discoverChunk(chunk: Chunk) {
        if (!applies(chunk.world)) return
        val ref = ChunkRef(chunk.world.uid, chunk.x, chunk.z)
        // Reads only the chunk's block-entity list; the predicate skips building states for others.
        val gateways = chunk.getTileEntities({ it.type == Material.END_GATEWAY }, false)
        if (gateways.isEmpty()) {
            tracked.remove(ref)
            return
        }
        val positions = HashSet<Pos>()
        for (state in gateways) {
            if (state !is EndGateway) continue
            positions += Pos(state.x, state.y, state.z)
            maintain(state.block)
        }
        if (positions.isEmpty()) tracked.remove(ref) else tracked[ref] = positions
    }

    private fun track(block: Block) {
        if (block.type != Material.END_GATEWAY || !block.world.isChunkLoaded(block.x shr 4, block.z shr 4)) return
        tracked.getOrPut(ChunkRef(block.world.uid, block.x shr 4, block.z shr 4)) { HashSet() } += Pos(block.x, block.y, block.z)
        maintain(block)
    }

    private fun sweep() {
        sweeps++
        if (sweeps % EndGatewayBeamRules.DISCOVERY_EVERY_SWEEPS == 0) {
            for (world in Bukkit.getWorlds()) discoverWorld(world)
            return
        }
        val iterator = tracked.entries.iterator()
        while (iterator.hasNext()) {
            val (ref, positions) = iterator.next()
            val world = Bukkit.getWorld(ref.world)
            if (world == null || !world.isChunkLoaded(ref.x, ref.z) || !applies(world)) {
                iterator.remove()
                continue
            }
            positions.removeIf { pos ->
                val block = world.getBlockAt(pos.x, pos.y, pos.z)
                if (block.type != Material.END_GATEWAY) true else { maintain(block); false }
            }
            if (positions.isEmpty()) iterator.remove()
        }
    }

    /** Moves one gateway's age back into the beam-free range when it's about to leave it. */
    private fun maintain(block: Block) {
        try {
            val gateway = block.state as? EndGateway ?: return
            if (!EndGatewayBeamRules.needsReset(gateway.age)) return
            gateway.age = EndGatewayBeamRules.SAFE_AGE
            // Same block type: only the block entity is rewritten and re-sent to nearby clients.
            gateway.update(true, false)
        } catch (e: Exception) {
            plugin.logger.warning("[EndGatewayBeams] Couldn't update the gateway at ${block.world.name} ${block.x} ${block.y} ${block.z}: ${e.message}")
        }
    }
}
