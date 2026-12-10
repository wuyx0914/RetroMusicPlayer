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

package code.name.monkey.retromusic.repository

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.logE
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.security.MessageDigest

/**
 * Songs from folders MediaStore skips because they hold a `.nomedia` file.
 *
 * Every folder is granted through the system picker, so no extra permission is
 * needed. [Song.data] holds the document URI instead of a path and ids are
 * below -2, apart from MediaStore ids and from the -1/-2 sentinels used by
 * [Song.emptySong] and the various-artists entry.
 */
object ForcedSongs {

    private const val UNKNOWN = "<unknown>"
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    private const val MAX_DEPTH = 32

    /** The last scan, kept over process restarts. The number is the format of the file. */
    private const val STORED = "force_scanned_songs_1.json"

    private val gson = Gson()

    /** Null after [invalidate] and when a process starts. Never filled from the main thread. */
    @Volatile
    private var cache: List<Song>? = null

    /**
     * Set once this process looked for [STORED] or [invalidate] ruled it out;
     * a cache missing after that needs a scan.
     */
    @Volatile
    private var restored = false

    fun songs(context: Context): List<Song> {
        // Left out here and not when scanning, so the setting holds for a stored result too.
        val minimum = PreferenceUtil.filterLength * 1000
        return load(context).filter { it.duration >= minimum }
    }

    private fun load(context: Context): List<Song> {
        cache?.let { return it }
        synchronized(this) {
            cache?.let { return it }
            // Main-thread callers only see what an earlier background scan found.
            if (Looper.myLooper() == Looper.getMainLooper()) return emptyList()
            if (!restored) {
                restored = true
                // The last scan stands until the user asks for a new one.
                restore(context)?.let { return it.also { cache = it } }
            }
            return scan(context).also {
                cache = it
                store(context, it)
            }
        }
    }

    fun invalidate() {
        // Nothing of an earlier scan is to be shown, not even what a previous process stored.
        restored = true
        cache = null
    }

    /** The last scan as [store] left it, or null when there is none this app may show. */
    private fun restore(context: Context): List<Song>? = runCatching {
        val file = File(context.filesDir, STORED)
        if (!file.exists()) return null
        // A restored backup carries the list but not the grants to the folders.
        val granted = context.contentResolver.persistedUriPermissions.map { it.uri.toString() }
        gson.fromJson<List<Song>>(
            file.readText(),
            object : TypeToken<List<Song>>() {}.type,
        ).filter { song -> granted.any { song.data.startsWith(it) } }
    }.getOrNull()

    private fun store(context: Context, songs: List<Song>) {
        try {
            val file = File(context.filesDir, STORED)
            if (PreferenceUtil.forcedScanDirectories.isEmpty()) {
                // The songs of the removed folders must not come back with the next start.
                file.delete()
            } else {
                // Written beside the real file first: a process killed midway leaves the last good one.
                val temporary = File(context.filesDir, "$STORED.tmp")
                temporary.writeText(gson.toJson(songs))
                temporary.renameTo(file)
            }
        } catch (e: Exception) {
            logE(e)
        }
    }

    /** Shared-storage path of a tree or document [uri], or null for other providers. */
    fun path(uri: Uri): String? {
        if (uri.authority != EXTERNAL_STORAGE_AUTHORITY) return null
        val id = runCatching { DocumentsContract.getDocumentId(uri) }
            .getOrElse { runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() }
            ?: return null
        val root = if (id.startsWith("primary:")) "/storage/emulated/0" else "/storage/" + id.substringBefore(':')
        val relative = id.substringAfter(':', "")
        return if (relative.isEmpty()) root else "$root/$relative"
    }

    /** Whether the tree grant of [uri] allows writing, which tag editing needs. */
    fun canWrite(context: Context, uri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }

    /**
     * Cache file name for the song stored at [data]. jAudioTagger picks its reader
     * from the extension, so that is kept; the rest is a digest, which stays short
     * and unique where an encoded path could exceed the file-name limit.
     */
    fun cacheFileName(data: String): String {
        // An extension is short and plain; anything longer belongs to an encoded folder name.
        val extension = data.substringAfterLast('/').substringAfterLast('.', "")
            .takeIf { it.length in 1..5 && it.all { c -> c.isLetterOrDigit() } } ?: ""
        val digest = MessageDigest.getInstance("SHA-256").digest(data.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) } +
            if (extension.isEmpty()) "" else ".$extension"
    }

    /** Copies the song's document to [dest]; jAudioTagger only opens real files. */
    fun copyToCache(context: Context, data: String, dest: File) {
        context.contentResolver.openInputStream(data.toUri())?.use { input ->
            dest.outputStream().use { input.copyTo(it) }
        }
    }

    /** Runs [block] on a temporary cache copy of the song's document. */
    fun <T> withDocumentCopy(context: Context, data: String, block: (File) -> T): T? {
        val copy = File(context.cacheDir, "read_${cacheFileName(data)}")
        return try {
            copyToCache(context, data, copy)
            block(copy)
        } catch (e: Exception) {
            logE(e)
            null
        } finally {
            copy.delete()
        }
    }

    private class Document(val uri: Uri, val dateModified: Long)

    private fun scan(context: Context): List<Song> {
        val trees = PreferenceUtil.forcedScanDirectories.map(Uri::parse)
        if (trees.isEmpty()) return emptyList()
        // Keyed by document id, so a folder picked twice or nested in another
        // pick is listed once.
        val documents = LinkedHashMap<String, Document>()
        trees.forEach { tree ->
            runCatching {
                DocumentsContract.buildDocumentUriUsingTree(
                    tree,
                    DocumentsContract.getTreeDocumentId(tree)
                )
            }.getOrNull()?.let { listAudioDocuments(context, it, 0, documents) }
        }
        val songs = documents.values.mapNotNull { readSong(context, it) }
            .map { it to path(it.data.toUri()) }
        // A folder without .nomedia is already in MediaStore; don't list it twice.
        val indexed = indexedPaths(context, songs.mapNotNull { it.second })
        return songs.filterNot { it.second in indexed }.map { it.first }
    }

    private fun listAudioDocuments(
        context: Context,
        dir: Uri,
        depth: Int,
        out: MutableMap<String, Document>,
    ) {
        if (depth > MAX_DEPTH) return
        val children =
            DocumentsContract.buildChildDocumentsUriUsingTree(dir, DocumentsContract.getDocumentId(dir))
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        try {
            context.contentResolver.query(children, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    val mimeType = cursor.getString(1)
                    if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                        listAudioDocuments(
                            context,
                            DocumentsContract.buildDocumentUriUsingTree(dir, id),
                            depth + 1,
                            out,
                        )
                    } else if (isAudio(cursor.getString(2), mimeType)) {
                        out.putIfAbsent(
                            id,
                            Document(
                                DocumentsContract.buildDocumentUriUsingTree(dir, id),
                                cursor.getLong(3) / 1000,
                            ),
                        )
                    }
                }
            }
        } catch (e: Exception) {
            // A revoked grant or a folder that vanished mid-scan: skip it.
            logE(e)
        }
    }

    private fun isAudio(name: String, mimeType: String): Boolean {
        if (mimeType.startsWith("audio/")) return true
        val extension = name.substringAfterLast('.', "").lowercase()
        // Some devices report opus and ogg as application/*.
        return extension == "opus" || extension == "ogg" ||
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.startsWith("audio/") == true
    }

    private fun readSong(context: Context, document: Document): Song? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, document.uri)
            val data = document.uri.toString()
            val taggedArtist = retriever.text(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            val taggedAlbumArtist = retriever.text(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            val artist = taggedArtist ?: UNKNOWN
            val album = retriever.text(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: UNKNOWN
            return Song(
                id = id(data),
                title = retriever.text(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?: document.uri.lastPathSegment?.substringBeforeLast('.') ?: UNKNOWN,
                trackNumber = retriever.text(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
                    ?.substringBefore('/')?.toIntOrNull() ?: 0,
                year = retriever.text(MediaMetadataRetriever.METADATA_KEY_DATE)
                    ?.takeWhile { it.isDigit() }?.take(4)?.toIntOrNull() ?: 0,
                duration = retriever.text(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                data = data,
                dateModified = document.dateModified,
                // Like MediaStore, an album without an album-artist tag is keyed by name only.
                albumId = id("album:${taggedAlbumArtist.orEmpty()}$album"),
                albumName = album,
                artistId = id("artist:$artist"),
                artistName = artist,
                composer = retriever.text(MediaMetadataRetriever.METADATA_KEY_COMPOSER),
                // Fall back to the track artist so the album still shows under album artists.
                albumArtist = taggedAlbumArtist ?: artist,
            )
        } catch (e: Exception) {
            // Unreadable or unsupported file.
            logE(e)
            return null
        } finally {
            retriever.release()
        }
    }

    private fun indexedPaths(context: Context, paths: List<String>): Set<String> {
        val data = MediaStore.MediaColumns.DATA
        // Without a result the songs are kept, so a failed query only risks a duplicate.
        return runCatching {
            paths.chunked(500).flatMap { chunk ->
                context.contentResolver.query(
                    MediaStore.Files.getContentUri("external"),
                    arrayOf(data),
                    "$data IN (${chunk.joinToString(",") { "?" }})",
                    chunk.toTypedArray(),
                    null,
                )?.use { cursor ->
                    generateSequence { if (cursor.moveToNext()) cursor.getString(0) else null }.toList()
                } ?: emptyList()
            }.toSet()
        }.getOrDefault(emptySet())
    }

    /** Stable id below -2 for [key]: MediaStore ids are never negative. */
    private fun id(key: String): Long {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        var value = 0L
        for (i in 0 until 7) value = (value shl 8) or (digest[i].toLong() and 0xff)
        return -(value + 3)
    }

    private fun MediaMetadataRetriever.text(key: Int): String? =
        extractMetadata(key)?.takeIf { it.isNotBlank() }
}
