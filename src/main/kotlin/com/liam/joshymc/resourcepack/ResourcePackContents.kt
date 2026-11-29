package com.liam.joshymc.resourcepack

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/**
 * Startup self-check of the bundled resource pack (issue #1613). Bukkit-free.
 *
 * Reads the zip once and reports what a client would trip over: no `pack.mcmeta`, an unreadable
 * pack format, JSON that doesn't parse, item definitions whose model is missing, and models whose
 * parent or textures aren't in the pack. Vanilla (`minecraft:`) references are assumed to exist.
 */
object ResourcePackContents {

    data class Report(
        val entries: Int,
        val hasMcmeta: Boolean,
        /** `min_format..max_format` (or `pack_format`) from pack.mcmeta, null when unreadable. */
        val formats: IntRange?,
        /** Item definition ids, e.g. `joshymc:lootbox_level_1`. */
        val itemDefinitions: Set<String>,
        val problems: List<String>,
    ) {
        val ok: Boolean get() = hasMcmeta && formats != null && itemDefinitions.isNotEmpty() && problems.isEmpty()
    }

    fun inspect(zip: ByteArray): Report {
        val files = linkedMapOf<String, ByteArray>()
        try {
            ZipInputStream(ByteArrayInputStream(zip)).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    if (!entry.isDirectory) files[entry.name] = input.readBytes()
                }
            }
        } catch (e: Exception) {
            return Report(0, false, null, emptySet(), listOf("the pack is not a readable zip (${e.message})"))
        }

        val problems = mutableListOf<String>()
        val json = HashMap<String, JsonElement>()
        for ((name, bytes) in files) {
            if (!name.endsWith(".json") && !name.endsWith(".mcmeta")) continue
            try {
                json[name] = JsonParser.parseString(bytes.toString(Charsets.UTF_8))
            } catch (e: Exception) {
                problems += "$name is not valid JSON (${e.message})"
            }
        }

        val mcmeta = json["pack.mcmeta"]
        val formats = (mcmeta as? JsonObject)?.getAsJsonObject("pack")?.let { pack ->
            val min = pack.intOrNull("min_format") ?: pack.intOrNull("pack_format")
            val max = pack.intOrNull("max_format") ?: min
            if (min != null && max != null && min <= max) min..max else null
        }
        if (mcmeta == null && "pack.mcmeta" !in files) problems += "pack.mcmeta is missing from the zip root"
        else if (formats == null) problems += "pack.mcmeta has no readable pack format"

        val definitions = linkedSetOf<String>()
        val models = linkedMapOf<String, String>() // model id -> first item definition using it
        for ((name, element) in json) {
            val id = assetId(name, "items") ?: continue
            definitions += id
            val refs = mutableListOf<String>()
            collectModels(element, refs)
            if (refs.isEmpty()) problems += "item definition $id names no model"
            refs.forEach { models.putIfAbsent(normalize(it), id) }
        }

        val checked = HashSet<String>()
        val queue = ArrayDeque(models.entries.map { it.key to "item definition ${it.value}" })
        while (queue.isNotEmpty()) {
            val (model, usedBy) = queue.removeFirst()
            if (!checked.add(model) || model.startsWith("minecraft:") || model.startsWith("builtin/")) continue
            val path = assetPath(model, "models", ".json")
            val body = json[path] as? JsonObject
            if (body == null) {
                if (path !in files) problems += "model $model (used by $usedBy) is missing: $path"
                continue
            }
            body.stringOrNull("parent")?.let { queue += normalize(it) to "model $model" }
            body.getAsJsonObject("textures")?.entrySet()?.forEach { (_, value) ->
                val texture = when {
                    value.isJsonPrimitive -> value.asString
                    value.isJsonObject -> (value as JsonObject).stringOrNull("sprite")
                    else -> null
                } ?: return@forEach
                if (texture.startsWith("#")) return@forEach
                val id = normalize(texture)
                if (id.startsWith("minecraft:")) return@forEach
                val texturePath = assetPath(id, "textures", ".png")
                if (texturePath !in files) problems += "texture $id (used by model $model) is missing: $texturePath"
            }
        }

        return Report(files.size, "pack.mcmeta" in files, formats, definitions, problems)
    }

    private fun collectModels(element: JsonElement, out: MutableList<String>) {
        when {
            element.isJsonObject -> {
                val obj = element.asJsonObject
                val type = obj.stringOrNull("type")?.removePrefix("minecraft:")
                if (type == "model") obj.stringOrNull("model")?.let { out += it }
                obj.entrySet().forEach { collectModels(it.value, out) }
            }
            element.isJsonArray -> element.asJsonArray.forEach { collectModels(it, out) }
        }
    }

    /** `assets/<ns>/<kind>/<path>.json` -> `<ns>:<path>`, null for anything else. */
    private fun assetId(file: String, kind: String): String? {
        if (!file.startsWith("assets/") || !file.endsWith(".json")) return null
        val parts = file.removePrefix("assets/").split('/', limit = 3)
        if (parts.size < 3 || parts[1] != kind) return null
        return "${parts[0]}:${parts[2].removeSuffix(".json")}"
    }

    private fun normalize(id: String): String = if (':' in id) id else "minecraft:$id"

    private fun assetPath(id: String, kind: String, ext: String): String {
        val (ns, path) = id.split(':', limit = 2)
        return "assets/$ns/$kind/$path$ext"
    }

    private fun JsonObject.stringOrNull(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun JsonObject.intOrNull(key: String): Int? =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
}
