package code.name.monkey.retromusic.metadata

import android.content.Context
import android.text.SpannableStringBuilder
import androidx.core.text.HtmlCompat
import code.name.monkey.retromusic.R

fun MusicMetadata.detailText(context: Context): android.text.Spanned {
    val text = SpannableStringBuilder()
    descriptionHtml?.takeIf { it.isNotBlank() }?.let {
        text.append(HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_LEGACY))
    }
    for (fact in facts) {
        if (text.isNotEmpty()) text.append("\n")
        val label = when (fact.kind) {
            MetadataFactKind.TYPE -> R.string.metadata_type
            MetadataFactKind.COUNTRY -> R.string.metadata_country
            MetadataFactKind.BEGIN -> R.string.metadata_begin
            MetadataFactKind.END -> R.string.metadata_end
            MetadataFactKind.RELEASE_DATE -> R.string.metadata_release_date
            MetadataFactKind.GENRES -> R.string.metadata_genres
        }
        text.append(context.getString(label, fact.value))
    }
    if (text.isNotEmpty() && sources.isNotEmpty()) {
        text.append("\n\n").append(context.getString(R.string.metadata_sources, sources.joinToString(", ")))
    }
    return text
}
