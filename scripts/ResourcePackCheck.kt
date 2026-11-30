// Checks resource pack URL resolution, client-response diagnostics and the bundled pack's
// contents (issue #1613). The Gradle build has no test source set, so it runs through an init
// script, from the repo root:
//
//   ./gradlew -I scripts/resource-pack-check.init.gradle.kts resourcePackCheck
//
// Exits non-zero on the first failed check.

import com.liam.joshymc.resourcepack.ResourcePackContents
import com.liam.joshymc.resourcepack.ResourcePackDiagnostics
import com.liam.joshymc.resourcepack.ResourcePackPort
import com.liam.joshymc.resourcepack.ResourcePackUrls
import com.liam.joshymc.resourcepack.ResourcePackUrls.Source
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.system.exitProcess

private var checks = 0

private fun check(name: String, condition: Boolean) {
    checks++
    if (!condition) {
        System.err.println("FAIL: $name")
        exitProcess(1)
    }
}

private fun zip(vararg files: Pair<String, String>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { z ->
        files.forEach { (name, body) ->
            z.putNextEntry(ZipEntry(name))
            z.write(body.toByteArray())
            z.closeEntry()
        }
    }
    return out.toByteArray()
}

private const val HASH = "0123456789abcdef0123456789abcdef01234567"

fun main() {
    // --- URL resolution -------------------------------------------------------------------
    val blank = ResourcePackUrls.resolve("", "", "", 8163, null, HASH)
    check("blank everything falls back to localhost and says so", blank.source == Source.LOCALHOST && blank.localOnly)

    val byPlayer = ResourcePackUrls.resolve("", "", "", 8163, "play.example.net", HASH)
    check("blank host uses the address the player connected with",
        byPlayer.source == Source.PLAYER_ADDRESS && byPlayer.url == "http://play.example.net:8163/pack.zip?v=$HASH")

    check("a loopback player address is never used",
        ResourcePackUrls.resolve("", "", "", 8163, "127.0.0.1", HASH).source == Source.LOCALHOST)
    check("localhost player address is never used",
        ResourcePackUrls.resolve("", "", "", 8163, "localhost", HASH).source == Source.LOCALHOST)

    val bySetting = ResourcePackUrls.resolve("", " mc.example.net ", "10.0.0.5", 8164, "play.example.net", HASH)
    check("resource-pack.host wins over server-ip and the player address",
        bySetting.source == Source.CONFIG_HOST && bySetting.url == "http://mc.example.net:8164/pack.zip?v=$HASH")

    check("host with scheme/port/path is cleaned",
        ResourcePackUrls.resolve("", "http://mc.example.net:25565/", "", 8163, null, HASH).url == "http://mc.example.net:8163/pack.zip?v=$HASH")

    val byIp = ResourcePackUrls.resolve("", "", "203.0.113.7", 8163, "play.example.net", HASH)
    check("a public server-ip is used before the player address", byIp.source == Source.SERVER_IP)
    check("a wildcard server-ip is skipped",
        ResourcePackUrls.resolve("", "", "0.0.0.0", 8163, "play.example.net", HASH).source == Source.PLAYER_ADDRESS)

    val external = ResourcePackUrls.resolve("https://cdn.example.net/joshymc.zip", "mc.example.net", "", 8163, null, HASH)
    check("resource-pack.url is used unchanged", external.source == Source.CONFIG_URL && external.url == "https://cdn.example.net/joshymc.zip")

    check("IPv6 hosts are bracketed",
        ResourcePackUrls.resolve("", "2001:db8::1", "", 8163, null, HASH).url == "http://[2001:db8::1]:8163/pack.zip?v=$HASH")
    check("bracketed IPv6 with port is cleaned", ResourcePackUrls.cleanHost("[2001:db8::1]:25565") == "2001:db8::1")

    check("url problem: localhost", ResourcePackUrls.urlProblem("http://localhost:8163/pack.zip") != null)
    check("url problem: scheme", ResourcePackUrls.urlProblem("ftp://example.net/pack.zip") != null)
    check("url ok", ResourcePackUrls.urlProblem("https://cdn.example.net/pack.zip") == null)

    check("one fixed pack id on every server",
        ResourcePackUrls.PACK_ID == UUID.nameUUIDFromBytes("joshymc:resourcepack".toByteArray()))

    // --- Port and bind address (issue #1618) -----------------------------------------------
    check("default port is 8163", ResourcePackPort.DEFAULT_PORT == 8163)
    check("old 8040 moves to 8163", ResourcePackPort.migratedPort(8040, false) == 8163)
    check("old \"8040\" string moves to 8163", ResourcePackPort.migratedPort(" 8040 ", false) == 8163)
    check("8040 is left alone after the move ran", ResourcePackPort.migratedPort(8040, true) == null)
    check("other ports are kept", ResourcePackPort.migratedPort(8164, false) == null && ResourcePackPort.migratedPort(8163, false) == null)
    check("missing port is left to the backfill", ResourcePackPort.migratedPort(null, false) == null)
    check("valid port", ResourcePackPort.portProblem(8163) == null)
    check("invalid ports", ResourcePackPort.portProblem(0) != null && ResourcePackPort.portProblem(70000) != null)
    check("blank bind = all interfaces", ResourcePackPort.bindHost("") == null && ResourcePackPort.bindHost(null) == null)
    check("wildcard binds = all interfaces", listOf("*", "0.0.0.0", "::", "[::]").all { ResourcePackPort.bindHost(it) == null })
    check("explicit bind kept", ResourcePackPort.bindHost(" 10.0.0.5 ") == "10.0.0.5")
    check("all interfaces described", "0.0.0.0" in ResourcePackPort.describeBind(null))
    check("loopback bind warned", ResourcePackPort.bindProblem("127.0.0.1") != null && ResourcePackPort.bindProblem("localhost") != null)
    check("public bind not warned", ResourcePackPort.bindProblem("10.0.0.5") == null && ResourcePackPort.bindProblem(null) == null)
    check("play.joshymc.net on 8163",
        ResourcePackUrls.resolve("", "play.joshymc.net", "", 8163, null, "").url == "http://play.joshymc.net:8163/pack.zip")

    // --- Client response diagnostics --------------------------------------------------------
    val local = ResourcePackDiagnostics.explain("FAILED_DOWNLOAD", blank.url, Source.LOCALHOST, false, 8163)
    check("localhost failure names resource-pack.host", local != null && "resource-pack.host" in local && "localhost" in local)
    val unreachable = ResourcePackDiagnostics.explain("FAILED_DOWNLOAD", byPlayer.url, Source.PLAYER_ADDRESS, false, 8163)
    check("unreachable failure names the port", unreachable != null && "port 8163" in unreachable)
    val reached = ResourcePackDiagnostics.explain("FAILED_DOWNLOAD", byPlayer.url, Source.PLAYER_ADDRESS, true, 8163)
    check("reached-but-failed mentions SHA-1", reached != null && "SHA-1" in reached)
    check("loaded is not a failure", ResourcePackDiagnostics.explain("SUCCESSFULLY_LOADED", "", Source.CONFIG_URL, null, null) == null)
    ResourcePackDiagnostics.FAILURES.forEach {
        check("$it has an explanation", ResourcePackDiagnostics.explain(it, "u", Source.CONFIG_URL, null, null) != null)
    }

    // --- Pack self-check --------------------------------------------------------------------
    val mcmeta = "pack.mcmeta" to """{"pack":{"description":"x","min_format":88,"max_format":88}}"""
    val good = ResourcePackContents.inspect(zip(
        mcmeta,
        "assets/joshymc/items/a.json" to """{"model":{"type":"minecraft:model","model":"joshymc:item/a"}}""",
        "assets/joshymc/models/item/a.json" to """{"parent":"minecraft:item/generated","textures":{"layer0":"joshymc:item/a"}}""",
        "assets/joshymc/textures/item/a.png" to "png",
    ))
    check("good pack has no problems: ${good.problems}", good.ok && good.formats == 88..88 && good.itemDefinitions == setOf("joshymc:a"))

    val broken = ResourcePackContents.inspect(zip(
        "assets/joshymc/items/a.json" to """{"model":{"type":"minecraft:model","model":"joshymc:item/missing"}}""",
        "assets/joshymc/items/b.json" to """{"model":{"type":"minecraft:model","model":"joshymc:item/b"}}""",
        "assets/joshymc/models/item/b.json" to """{"textures":{"layer0":"joshymc:item/gone"}}""",
        "assets/joshymc/items/c.json" to "{not json",
    ))
    check("missing mcmeta reported", !broken.hasMcmeta && broken.problems.any { "pack.mcmeta" in it })
    check("missing model reported", broken.problems.any { "joshymc:item/missing" in it })
    check("missing texture reported", broken.problems.any { "joshymc:item/gone" in it })
    check("bad json reported", broken.problems.any { "c.json" in it })
    check("not a zip", !ResourcePackContents.inspect("nope".toByteArray()).ok)

    // --- The real bundled pack ---------------------------------------------------------------
    val bundled = Thread.currentThread().contextClassLoader.getResourceAsStream("resourcepack.zip")?.use { it.readBytes() }
    check("resourcepack.zip is bundled in the plugin resources", bundled != null)
    val report = ResourcePackContents.inspect(bundled!!)
    check("bundled pack has no problems: ${report.problems.take(10)}", report.ok)
    val required = (1..10).map { "joshymc:lootbox_level_$it" } +
        listOf("joshymc:lifesteal_heart", "joshymc:harvest_chest", "joshymc:stockpile_chest", "joshymc:cabin_chest",
            "joshymc:homestead_chest", "joshymc:campfire_chest", "joshymc:harvest_key", "joshymc:stockpile_key",
            "joshymc:cabin_key", "joshymc:money_key", "joshymc:credit_key", "joshymc:token", "joshymc:sell_wand",
            "joshymc:void_drill", "joshymc:discord_icon", "joshymc:youtube_icon") +
        listOf("january", "february", "march", "april", "may", "june", "july", "august", "september", "october",
            "november", "december").flatMap { listOf("joshymc:${it}_key", "joshymc:${it}_chest") }
    required.forEach { check("bundled pack has $it", it in report.itemDefinitions) }

    println("Resource pack checks passed ($checks checks, ${report.itemDefinitions.size} item definitions in the bundled pack).")
}
