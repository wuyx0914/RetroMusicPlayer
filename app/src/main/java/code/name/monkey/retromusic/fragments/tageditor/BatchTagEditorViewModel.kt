/*
 * Copyright (c) 2019 Hemanth Savarala.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by
 * the Free Software Foundation either version 3 of the License, or (at your
 * option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR
 * A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 */

package code.name.monkey.retromusic.fragments.tageditor

import androidx.lifecycle.ViewModel
import code.name.monkey.retromusic.activities.tageditor.MatchedSong
import org.jaudiotagger.tag.FieldKey
import java.util.EnumMap

/**
 * What the user typed into the batch tab. It belongs to the activity rather
 * than to the fragment, so switching tabs and coming back keeps the work in
 * progress. It lives as long as the app does; nothing is written to disk.
 */
class BatchTagEditorViewModel : ViewModel() {

    var pattern: String = ""

    /** The tag fields by [FieldKey], exactly as typed, groups included. */
    val fields = EnumMap<FieldKey, String>(FieldKey::class.java)

    /** The songs the last preview found, shown again without another preview. */
    var matches: List<MatchedSong> = emptyList()

    /** The chosen cover as JPEG: a bitmap of that size is too much to keep around. */
    var cover: ByteArray? = null

    var removeCover: Boolean = false
}
