package code.name.monkey.retromusic.activities.tageditor

import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import code.name.monkey.appthemehelper.util.VersionUtils
import code.name.monkey.retromusic.extensions.isForceScanned
import code.name.monkey.retromusic.extensions.uri
import code.name.monkey.retromusic.model.ArtworkInfo
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.repository.ForcedSongs
import code.name.monkey.retromusic.service.MusicService.Companion.MEDIA_STORE_CHANGED
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jaudiotagger.tag.FieldKey
import java.io.File

/** A song whose file path matched the pattern of the batch. */
class MatchedSong(val song: Song, val path: String, private val groups: List<String>) {

    /** [template] with $1, $2… replaced by the captured groups; $0 is the whole match. */
    fun expand(template: String): String = GROUP.replace(template) { match ->
        groups.getOrNull(match.groupValues[1].toInt()) ?: ""
    }

    val fileName: String get() = path.substringAfterLast('/')

    private companion object {
        val GROUP = Regex("\\$(\\d+)")
    }
}

/** An edited cache copy that still has to be copied over its song. */
class PendingTagWrite(
    val uri: Uri,
    val cacheFile: File,
    /** MediaStore songs on Android 11+ may only be overwritten after the user agreed. */
    val needsConsent: Boolean,
)

object BatchTagWriter {

    /**
     * Matches the absolute file paths of [songs] against [pattern]. Songs from
     * force-scanned folders are located through their document; a song without a
     * shared-storage path is skipped.
     */
    fun match(songs: List<Song>, pattern: Regex): List<MatchedSong> = songs.mapNotNull { song ->
        val path = (if (song.isForceScanned) ForcedSongs.path(song.uri) else song.data)
            ?: return@mapNotNull null
        val result = pattern.find(path) ?: return@mapNotNull null
        MatchedSong(song, path, result.groupValues)
    }

    /**
     * Edits every matched song in the cache. Nothing reaches the songs until the
     * copies are written back by [writeBack].
     *
     * A blank field stays as it is, per song: a pattern group that does not exist
     * never blanks a field out. Songs that gain neither a value nor artwork are
     * skipped, as are songs that could not be read or written.
     */
    suspend fun write(
        context: Context,
        matches: List<MatchedSong>,
        templates: Map<FieldKey, String>,
        artworkInfo: ArtworkInfo?,
        onProgress: suspend (done: Int, total: Int) -> Unit,
    ): List<PendingTagWrite> = withContext(Dispatchers.IO) {
        val artwork = TagWriter.prepareArtwork(context, artworkInfo)
        val writes = mutableListOf<PendingTagWrite>()
        for ((index, match) in matches.withIndex()) {
            onProgress(index + 1, matches.size)
            val values = templates.mapValues { (_, template) -> match.expand(template) }
                .filterValues { it.isNotBlank() }
            if (values.isEmpty() && artworkInfo == null) continue
            val cacheFile =
                TagWriter.editCacheCopy(context, match.song.data, values, artwork, artworkInfo)
                    ?: continue
            val forceScanned = match.song.isForceScanned
            writes += PendingTagWrite(
                uri = match.song.uri,
                cacheFile = cacheFile,
                needsConsent = !forceScanned && VersionUtils.hasR(),
            )
        }
        writes
    }

    /**
     * Copies every edited copy over its song. The app does not rescan anything on
     * its own afterwards: refreshing the library is left to the user through
     * [rescanAll]. MediaStore still notices a write that went through one of its
     * URIs by itself, so only songs from force-scanned folders wait for that.
     *
     * @return how many songs were written
     */
    suspend fun writeBack(context: Context, writes: List<PendingTagWrite>): Int =
        withContext(Dispatchers.IO) {
            var written = 0
            for (write in writes) {
                if (TagWriter.copyBack(context, write.uri, write.cacheFile)) written++
                write.cacheFile.delete()
            }
            written
        }

    /**
     * Makes MediaStore read the tags of every song again and makes the library
     * reload what it has. Songs from force-scanned folders are not in MediaStore:
     * their cached tags are simply dropped, so the reload reads them afresh.
     */
    fun rescanAll(context: Context, songs: List<Song>) {
        val paths = songs.filterNot { it.isForceScanned }.map { it.data }
        if (paths.isNotEmpty()) {
            MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
        }
        // The library listens to this: it drops the force-scanned cache and reloads.
        LocalBroadcastManager.getInstance(context).sendBroadcast(Intent(MEDIA_STORE_CHANGED))
    }
}
