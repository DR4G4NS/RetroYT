package code.name.monkey.retromusic.metadata

data class MusicMetadata(
    val descriptionHtml: String? = null,
    val facts: List<MetadataFact> = emptyList(),
    val listeners: Long? = null,
    val playCount: Long? = null,
    val coverUrl: String? = null,
    val sources: List<String> = emptyList()
)

data class MetadataFact(val kind: MetadataFactKind, val value: String)
enum class MetadataFactKind { TYPE, COUNTRY, BEGIN, END, RELEASE_DATE, GENRES }

fun normalizeMetadataName(value: String): String = java.text.Normalizer
    .normalize(value, java.text.Normalizer.Form.NFKC).trim().lowercase(java.util.Locale.ROOT)
    .replace(Regex("\\s+"), " ")
