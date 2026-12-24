package code.name.monkey.retromusic.streaming.account

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** Successful HTTP replies still need a valid YouTube response before a pending like is cleared. */
internal object YouTubeFavoriteResponseParser {
    fun confirmed(json: String) {
        val root = accountActionRoot(json)
        val result = root.objectValue("actionResult")?.stringValue("status")
        if (result != null && result != "STATUS_SUCCEEDED") {
            throw AccountAccessException(AccountFailure.ACCESS_DENIED)
        }
        if (root.objectValue("responseContext") == null && result != "STATUS_SUCCEEDED") {
            throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
        }
    }
}

/** Reads the lyrics tab endpoint, never a localized tab title or the next song's metadata. */
internal object YouTubeAccountLyricsParser {
    fun lyricsBrowseId(json: String): String? = objects(accountActionRoot(json)).firstNotNullOfOrNull { item ->
        val tab = item.objectValue("tabRenderer") ?: return@firstNotNullOfOrNull null
        val id = tab.objectValue("endpoint")?.objectValue("browseEndpoint")?.stringValue("browseId")
        id?.takeIf { it.startsWith("MPLY") && it.matches(Regex("[A-Za-z0-9_-]{1,512}")) }
    }

    fun lyricsText(json: String): String? {
        val rows = objects(accountActionRoot(json))
        rows.firstNotNullOfOrNull { item ->
            item.objectValue("musicDescriptionShelfRenderer")?.get("description")?.text()
                ?.trim()?.takeIf { it.length in 1..100_000 }
        }?.let { return it }
        // Android Music can return timestamped lyrics even when the requested fallback is plain text.
        return rows.firstNotNullOfOrNull { item ->
            val lines = item.get("timedLyricsData")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: return@firstNotNullOfOrNull null
            lines.take(5_000).mapNotNull { line ->
                line.takeIf { it.isJsonObject }?.asJsonObject?.stringValue("lyricLine")
            }.joinToString("\n").trim().takeIf { it.length in 1..100_000 }
        }
    }

    private fun objects(root: JsonObject): List<JsonObject> {
        val result = ArrayList<JsonObject>()
        var visited = 0
        fun walk(value: JsonElement, depth: Int) {
            if (depth > 32 || ++visited > 20_000) return
            when {
                value.isJsonObject -> {
                    result.add(value.asJsonObject)
                    value.asJsonObject.entrySet().take(200).forEach { walk(it.value, depth + 1) }
                }
                value.isJsonArray -> value.asJsonArray.take(5_000).forEach { walk(it, depth + 1) }
            }
        }
        walk(root, 0)
        return result
    }

    private fun JsonElement.text(): String? {
        if (!isJsonObject) return null
        val item = asJsonObject
        item.stringValue("simpleText")?.let { return it }
        val runs = item.get("runs")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        return runs.take(5_000).mapNotNull {
            it.takeIf { value -> value.isJsonObject }?.asJsonObject?.stringValue("text")
        }.joinToString("").takeIf { it.isNotBlank() }
    }
}

private fun accountActionRoot(json: String): JsonObject {
    if (json.length > 8 * 1024 * 1024) throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
    var depth = 0
    var quoted = false
    var escaped = false
    for (char in json) {
        if (quoted) {
            if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == '"') quoted = false
        } else when (char) {
            '"' -> quoted = true
            '{', '[' -> if (++depth > 64) throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
            '}', ']' -> depth--
        }
    }
    val root = try { JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject }
        catch (_: RuntimeException) { null }
        ?: throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
    if (root.has("error")) throw AccountAccessException(AccountFailure.ACCESS_DENIED)
    return root
}

private fun JsonObject.objectValue(key: String): JsonObject? = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
private fun JsonObject.stringValue(key: String): String? = get(key)?.takeIf {
    it.isJsonPrimitive && it.asJsonPrimitive.isString
}?.asString
