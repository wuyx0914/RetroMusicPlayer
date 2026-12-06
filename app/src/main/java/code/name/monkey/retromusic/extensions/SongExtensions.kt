package code.name.monkey.retromusic.extensions

import android.net.Uri
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.session.MediaSessionCompat.QueueItem
import androidx.core.net.toUri
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.util.MusicUtil

/** Force-scanned songs get ids at or below this value; MediaStore ids are never negative. */
const val FORCED_SONG_MAX_ID = -3L

/** Song from a force-scanned folder: negative id and [data] holds a document URI. */
val Song.isForceScanned get() = id <= FORCED_SONG_MAX_ID

val Song.uri: Uri
    get() = if (isForceScanned) data.toUri() else MusicUtil.getSongFileUri(songId = id)

val Song.albumArtUri get() = MusicUtil.getMediaStoreAlbumCoverUri(albumId)

fun ArrayList<Song>.toMediaSessionQueue(): List<QueueItem> {
    return map { song ->
        val mediaDescription = MediaDescriptionCompat.Builder()
            .setMediaId(song.id.toString())
            .setTitle(song.title)
            .setSubtitle(song.artistName)
            .setIconUri(song.albumArtUri)
            .build()
        QueueItem(mediaDescription, song.hashCode().toLong())
    }
}
