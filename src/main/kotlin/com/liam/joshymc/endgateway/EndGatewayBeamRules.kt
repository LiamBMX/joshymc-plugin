package com.liam.joshymc.endgateway

/**
 * Bukkit-free rules for hiding End Gateway beams in spawn (issue #1614).
 *
 * How the beam works (vanilla `TheEndGatewayBlockEntity`, unchanged through 26.2): the client
 * draws the purple beam only while the gateway is **spawning** (`age < 200`) or **cooling down**
 * (`teleportCooldown > 0`). Neither is a particle. The server ticks every gateway's `age`; each
 * time `age` reaches a multiple of 2400 (every 2 minutes) it starts a 40-tick cooldown and sends a
 * block event to nearby clients, which is the periodic beam. A gateway someone teleports through
 * also gets that cooldown. `age` is saved with the block and sent to clients with the chunk.
 *
 * So the beam is suppressed without touching the block, its texture or its exit by keeping the
 * gateway's `age` (the supported `EndGateway.setAge` API) between [SAFE_AGE] and the next
 * multiple of [ATTENTION_INTERVAL]: never spawning, and the periodic cooldown never comes due.
 */
object EndGatewayBeamRules {

    /** Vanilla: a gateway younger than this draws its "spawning" beam. */
    const val SPAWN_TICKS = 200L

    /** Vanilla: a gateway starts a beam cooldown whenever its age reaches a multiple of this. */
    const val ATTENTION_INTERVAL = 2400L

    /** Age a suppressed gateway is set to: past spawning, far from the next multiple of 2400. */
    const val SAFE_AGE = 400L

    /** Ticks between maintenance passes over the tracked gateways (30 s). */
    const val SWEEP_TICKS = 600L

    /** Extra headroom so a late pass still lands before the next cooldown would start. */
    const val SLACK_TICKS = 200L

    /** Every this many passes, loaded chunks of affected worlds are re-read for new gateways. */
    const val DISCOVERY_EVERY_SWEEPS = 10

    data class Settings(
        val enabled: Boolean,
        val suppressInSpawn: Boolean,
        val affectNaturalGateways: Boolean,
        /** Lower-case world names treated as spawn areas. */
        val spawnWorlds: Set<String>,
    ) {
        /** True when no world can be affected, so nothing needs to run. */
        val inactive: Boolean get() = !enabled || (!affectNaturalGateways && (!suppressInSpawn || spawnWorlds.isEmpty()))
    }

    val DEFAULT_SPAWN_WORLDS: List<String> = listOf("spawn")

    fun settings(
        enabled: Boolean,
        suppressInSpawn: Boolean,
        affectNaturalGateways: Boolean,
        spawnWorlds: List<String>?,
    ): Settings = Settings(
        enabled = enabled,
        suppressInSpawn = suppressInSpawn,
        affectNaturalGateways = affectNaturalGateways,
        spawnWorlds = (spawnWorlds ?: DEFAULT_SPAWN_WORLDS).map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet(),
    )

    /**
     * Whether gateways in this world have their beam suppressed. End-dimension worlds hold the
     * natural gateways (dragon fight, End exits), so they are only affected with
     * `affect-natural-gateways: true`, even if listed as a spawn world. Every other world is
     * affected only when it's a configured spawn world.
     */
    fun applies(settings: Settings, worldName: String, isEndDimension: Boolean): Boolean {
        if (!settings.enabled) return false
        if (isEndDimension) return settings.affectNaturalGateways
        return settings.suppressInSpawn && worldName.lowercase() in settings.spawnWorlds
    }

    /** Ticks until vanilla would start the next periodic beam (1..[ATTENTION_INTERVAL]). */
    fun ticksUntilAttention(age: Long): Long = ATTENTION_INTERVAL - Math.floorMod(age, ATTENTION_INTERVAL)

    /**
     * Whether a gateway with this age needs [SAFE_AGE] now: it is (or would read as) spawning, or
     * its next periodic beam could come due before the next maintenance pass.
     */
    fun needsReset(age: Long): Boolean =
        age < SPAWN_TICKS || ticksUntilAttention(age) <= SWEEP_TICKS + SLACK_TICKS
}
