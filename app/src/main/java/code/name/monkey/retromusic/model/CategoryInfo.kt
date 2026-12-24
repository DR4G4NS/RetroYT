/*
 * Copyright (c) 2019 Hemanth Savarala.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by
 *  the Free Software Foundation either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 */
package code.name.monkey.retromusic.model

import android.os.Parcelable
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import code.name.monkey.retromusic.R
import kotlinx.parcelize.Parcelize

@Parcelize
data class CategoryInfo(
    val category: Category,
    var visible: Boolean
) : Parcelable {

    enum class Category(
        val id: Int,
        @StringRes val stringRes: Int,
        @DrawableRes val icon: Int
    ) {
        Home(R.id.action_home, R.string.for_you, R.drawable.asld_face),
        Songs(R.id.action_song, R.string.songs, R.drawable.asld_music_note),
        Albums(R.id.action_album, R.string.albums, R.drawable.asld_album),
        Artists(R.id.action_artist, R.string.artists, R.drawable.asld_artist),
        Playlists(R.id.action_playlist, R.string.playlists, R.drawable.asld_playlist),
        Genres(R.id.action_genre, R.string.genres, R.drawable.asld_guitar),
        Folder(R.id.action_folder, R.string.folders, R.drawable.asld_folder),
        Search(R.id.action_search, R.string.action_search, R.drawable.ic_search),
        RetroYT(R.id.streamingFragment, R.string.retro_yt_title, R.drawable.ic_play_circle_filled);
    }
}

/** Preserve saved tabs while making room for RetroYT on older installations. */
internal fun normalizeLibraryCategories(
    saved: List<CategoryInfo?>?,
    defaults: List<CategoryInfo>
): List<CategoryInfo> {
    val categories = saved.orEmpty().filter { it?.category != null }.filterNotNull()
        .distinctBy { it.category }.map { it.copy() }.toMutableList()
    if (categories.isEmpty()) return defaults.map { it.copy() }

    val migrating = categories.none { it.category == CategoryInfo.Category.RetroYT }
    defaults.forEach { default ->
        if (categories.none { it.category == default.category }) {
            categories.add(default.copy(visible = migrating && default.category == CategoryInfo.Category.RetroYT))
        }
    }
    while (categories.count { it.visible } > 5) {
        val overflow = categories.firstOrNull { it.visible && it.category == CategoryInfo.Category.Artists }
            ?: categories.last { it.visible && it.category != CategoryInfo.Category.RetroYT }
        overflow.visible = false
    }
    if (categories.none { it.visible }) {
        categories.first { it.category == CategoryInfo.Category.RetroYT }.visible = true
    }
    return categories
}
