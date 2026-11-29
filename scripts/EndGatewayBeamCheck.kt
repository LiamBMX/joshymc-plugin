// Checks the End Gateway beam rules (issue #1614): which worlds are affected and that the age
// maintenance keeps a gateway out of vanilla's beam conditions. From the repo root:
//
//   ./gradlew -I scripts/end-gateway-beam-check.init.gradle.kts endGatewayBeamCheck
//
// Exits non-zero on the first failed check.

import com.liam.joshymc.endgateway.EndGatewayBeamRules
import com.liam.joshymc.endgateway.EndGatewayBeamRules.ATTENTION_INTERVAL
import com.liam.joshymc.endgateway.EndGatewayBeamRules.SAFE_AGE
import com.liam.joshymc.endgateway.EndGatewayBeamRules.SPAWN_TICKS
import com.liam.joshymc.endgateway.EndGatewayBeamRules.SWEEP_TICKS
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

/** Vanilla server tick: a beam starts when age reaches a multiple of 2400 (or while spawning). */
private fun simulate(startAge: Long, ticks: Long, sweepOffset: Long): Boolean {
    var age = startAge
    for (t in 1..ticks) {
        age++
        if (age < SPAWN_TICKS || age % ATTENTION_INTERVAL == 0L) return false
        if ((t + sweepOffset) % SWEEP_TICKS == 0L && EndGatewayBeamRules.needsReset(age)) age = SAFE_AGE
    }
    return true
}

fun main() {
    val defaults = EndGatewayBeamRules.settings(true, true, false, null)
    check("default spawn world is 'spawn'", defaults.spawnWorlds == setOf("spawn"))
    check("spawn world affected", EndGatewayBeamRules.applies(defaults, "spawn", false))
    check("world names are case-insensitive", EndGatewayBeamRules.applies(defaults, "Spawn", false))
    check("other overworlds untouched", !EndGatewayBeamRules.applies(defaults, "world", false))
    check("natural End untouched by default", !EndGatewayBeamRules.applies(defaults, "world_the_end", true))
    val listedEnd = EndGatewayBeamRules.settings(true, true, false, listOf("world_the_end"))
    check("listed End world still untouched without affect-natural", !EndGatewayBeamRules.applies(listedEnd, "world_the_end", true))
    val natural = EndGatewayBeamRules.settings(true, false, true, null)
    check("affect-natural covers End worlds", EndGatewayBeamRules.applies(natural, "world_the_end", true))
    check("suppress-in-spawn off leaves spawn alone", !EndGatewayBeamRules.applies(natural, "spawn", false))
    val off = EndGatewayBeamRules.settings(false, true, true, null)
    check("disabled affects nothing", !EndGatewayBeamRules.applies(off, "spawn", false) && !EndGatewayBeamRules.applies(off, "x", true))
    check("disabled is inactive", off.inactive)
    check("no spawn worlds and no natural is inactive", EndGatewayBeamRules.settings(true, true, false, emptyList()).inactive)
    check("defaults are active", !defaults.inactive)

    check("safe age is past spawning", SAFE_AGE >= SPAWN_TICKS)
    check("safe age needs no reset (no write loop)", !EndGatewayBeamRules.needsReset(SAFE_AGE))
    check("fresh gateway is reset", EndGatewayBeamRules.needsReset(0))
    check("negative age is reset", EndGatewayBeamRules.needsReset(-5))
    check("gateway close to its beam is reset", EndGatewayBeamRules.needsReset(ATTENTION_INTERVAL * 50 - 10))
    check("gateway far from its beam is left alone", !EndGatewayBeamRules.needsReset(ATTENTION_INTERVAL * 50 + 500))

    for (start in listOf(0L, 199L, 1000L, 2399L, 2400L * 7 + 1599L, 2400L * 7 + 1601L, Long.MAX_VALUE / 2)) {
        for (offset in listOf(0L, 1L, 299L, 599L)) {
            // Sweeps run on a fixed tick clock; from the first sweep on, no beam may ever start.
            val firstSweep = SWEEP_TICKS - offset
            val ageAtFirstSweep = start + firstSweep
            val adjusted = if (EndGatewayBeamRules.needsReset(ageAtFirstSweep)) SAFE_AGE else ageAtFirstSweep
            check("no beam after the first pass (start=$start, offset=$offset)", simulate(adjusted, 100_000, offset + firstSweep))
        }
    }

    val config = File("src/main/resources/config.yml").readText()
    check("config has end-gateway-beams", config.contains("\nend-gateway-beams:\n"))
    for (key in listOf("enabled: true", "suppress-in-spawn: true", "affect-natural-gateways: false", "spawn-worlds:")) {
        check("config has $key", config.substringAfter("\nend-gateway-beams:\n").substringBefore("\n\n").contains(key))
    }
    val main = File("src/main/kotlin/com/liam/joshymc/Joshymc.kt").readText()
    check("manager stops in the shutdown sequence", main.contains("shutdown.step(\"endGatewayBeamManager.stop\""))
    check("manager restarts on reload", main.contains("safe(\"endGatewayBeamManager.start\")"))

    println("OK: $checks End Gateway beam checks passed.")
}
