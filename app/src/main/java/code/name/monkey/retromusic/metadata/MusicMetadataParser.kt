package code.name.monkey.retromusic.metadata

import com.google.gson.JsonObject

internal object MusicMetadataParser {
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    fun artist(json: JsonObject, name: String): MusicMetadata? {
        val item = items(json, "artists").filter {
            text(it, "score").toIntOrNull()?.let { score -> score >= 90 } == true &&
                normalizeMetadataName(text(it, "name")) == normalizeMetadataName(name)
        }.singleOrNull() ?: return MusicMetadata()
        val facts = mutableListOf<MetadataFact>()
        add(facts, MetadataFactKind.TYPE, text(item, "type"))
        add(facts, MetadataFactKind.COUNTRY, text(item, "country"))
        val life = objectAt(item, "life-span")
        add(facts, MetadataFactKind.BEGIN, text(life, "begin"))
        add(facts, MetadataFactKind.END, text(life, "end"))
        return MusicMetadata(facts = facts, sources = listOf("MusicBrainz"))
    }

    fun album(json: JsonObject, artist: String, title: String): MusicMetadata? {
        val item = items(json, "release-groups").filter {
            text(it, "score").toIntOrNull()?.let { score -> score >= 90 } == true &&
                normalizeMetadataName(text(it, "title")) == normalizeMetadataName(title) &&
                items(it, "artist-credit").any { credit ->
                    normalizeMetadataName(text(objectAt(credit, "artist"), "name")) == normalizeMetadataName(artist)
                }
        }.singleOrNull() ?: return MusicMetadata()
        val facts = mutableListOf<MetadataFact>()
        add(facts, MetadataFactKind.TYPE, text(item, "primary-type"))
        add(facts, MetadataFactKind.RELEASE_DATE, text(item, "first-release-date"))
        val id = text(item, "id").takeIf { uuid.matches(it) }
        return MusicMetadata(facts = facts, coverUrl = id?.let { "https://coverartarchive.org/release-group/$it/front-500" },
            sources = listOf("MusicBrainz"))
    }

    fun lastFm(json: JsonObject, album: Boolean): MusicMetadata? {
        val item = objectAt(json, if (album) "album" else "artist") ?: return null
        val stats = if (album) item else objectAt(item, "stats")
        val bio = objectAt(item, if (album) "wiki" else "bio")
        return MusicMetadata(descriptionHtml = text(bio, "content").takeIf { it.isNotBlank() }?.take(64_000),
            listeners = text(stats, "listeners").toLongOrNull()?.takeIf { it >= 0 },
            playCount = text(stats, "playcount").toLongOrNull()?.takeIf { it >= 0 }, sources = listOf("Last.fm"))
    }

    private fun add(facts: MutableList<MetadataFact>, kind: MetadataFactKind, value: String) {
        if (value.isNotBlank()) facts.add(MetadataFact(kind, value.take(512)))
    }
    private fun text(json: JsonObject?, key: String): String = json?.get(key)
        ?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
    private fun objectAt(json: JsonObject?, key: String): JsonObject? = json?.get(key)
        ?.takeIf { it.isJsonObject }?.asJsonObject
    private fun items(json: JsonObject, key: String): List<JsonObject> = json.get(key)
        ?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.takeIf { it.isJsonObject }?.asJsonObject }.orEmpty()
}
