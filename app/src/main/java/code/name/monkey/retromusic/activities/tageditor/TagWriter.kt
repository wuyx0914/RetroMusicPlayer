package code.name.monkey.retromusic.activities.tageditor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.util.Log
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.extensions.FORCED_SONG_MAX_ID
import code.name.monkey.retromusic.extensions.showToast
import code.name.monkey.retromusic.misc.UpdateToastMediaScannerCompletionListener
import code.name.monkey.retromusic.model.ArtworkInfo
import code.name.monkey.retromusic.model.AudioTagInfo
import code.name.monkey.retromusic.repository.ForcedSongs
import code.name.monkey.retromusic.service.MusicService.Companion.MEDIA_STORE_CHANGED
import code.name.monkey.retromusic.util.MusicUtil.createAlbumArtFile
import code.name.monkey.retromusic.util.MusicUtil.deleteAlbumArt
import code.name.monkey.retromusic.util.MusicUtil.insertAlbumArt
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.exceptions.CannotReadException
import org.jaudiotagger.audio.exceptions.CannotWriteException
import org.jaudiotagger.audio.exceptions.InvalidAudioFrameException
import org.jaudiotagger.audio.exceptions.ReadOnlyFileException
import org.jaudiotagger.tag.FieldDataInvalidException
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.TagException
import org.jaudiotagger.tag.images.AndroidArtwork
import org.jaudiotagger.tag.images.Artwork
import java.io.File
import java.io.IOException

class TagWriter {

    companion object {

        suspend fun scan(context: Context, toBeScanned: List<String?>?) {
            if (toBeScanned.isNullOrEmpty()) {
                Log.i("scan", "scan: Empty")
                context.showToast("Scan file from folder")
                return
            }
            MediaScannerConnection.scanFile(
                context,
                toBeScanned.toTypedArray(),
                null,
                withContext(Dispatchers.Main) {
                    if (context is Activity) UpdateToastMediaScannerCompletionListener(
                        context, toBeScanned
                    ) else null
                }
            )
        }

        suspend fun writeTagsToFiles(context: Context, info: AudioTagInfo) {
            withContext(Dispatchers.IO) {
                var artwork: Artwork? = null
                var albumArtFile: File? = null
                if (info.artworkInfo?.artwork != null) {
                    try {
                        albumArtFile = createAlbumArtFile(context).canonicalFile
                        info.artworkInfo.artwork.compress(
                            Bitmap.CompressFormat.JPEG,
                            100,
                            albumArtFile.outputStream()
                        )
                        artwork = AndroidArtwork.createArtworkFromFile(albumArtFile)
                    } catch (e: IOException) {
                        e.printStackTrace()
                    }
                }
                var wroteArtwork = false
                var deletedArtwork = false
                for (filePath in info.filePaths!!) {
                    try {
                        val audioFile = AudioFileIO.read(File(filePath))
                        val tag = audioFile.tagOrCreateAndSetDefault
                        if (info.fieldKeyValueMap != null) {
                            for ((key, newValue) in info.fieldKeyValueMap) {
                                try {
                                    val currentValue = tag.getFirst(key)
                                    if (currentValue != newValue) {
                                        if (newValue.isEmpty()) {
                                            tag.deleteField(key)
                                        } else {
                                            tag.setField(key, newValue)
                                        }
                                    }
                                } catch (e: FieldDataInvalidException) {
                                    withContext(Dispatchers.Main) {
                                        context.showToast(R.string.could_not_write_tags_to_file)
                                    }
                                    return@withContext listOf<File>()
                                } catch (e: Exception) {
                                    e.printStackTrace()
                                }
                            }
                        }
                        if (info.artworkInfo != null) {
                            if (info.artworkInfo.artwork == null) {
                                tag.deleteArtworkField()
                                deletedArtwork = true
                            } else if (artwork != null) {
                                tag.deleteArtworkField()
                                tag.setField(artwork)
                                wroteArtwork = true
                            }
                        }
                        audioFile.commit()
                    } catch (e: CannotReadException) {
                        e.printStackTrace()
                    } catch (e: IOException) {
                        e.printStackTrace()
                    } catch (e: CannotWriteException) {
                        e.printStackTrace()
                    } catch (e: TagException) {
                        e.printStackTrace()
                    } catch (e: ReadOnlyFileException) {
                        e.printStackTrace()
                    } catch (e: InvalidAudioFrameException) {
                        e.printStackTrace()
                    }
                }
                if (wroteArtwork || deletedArtwork) {
                    val albumId = info.artworkInfo!!.albumId
                    // Force-scanned albums have no MediaStore row to hold artwork.
                    if (albumId > FORCED_SONG_MAX_ID) {
                        if (wroteArtwork) {
                            insertAlbumArt(context, albumId, albumArtFile!!.path)
                        } else {
                            deleteAlbumArt(context, albumId)
                        }
                    }
                }
                scan(context, info.filePaths)
            }
        }

        suspend fun writeTagsToFilesR(context: Context, info: AudioTagInfo): List<File> =
            withContext(Dispatchers.IO) {
                val cacheFiles = mutableListOf<File>()
                var artwork: Artwork? = null
                var albumArtFile: File? = null

                if (info.artworkInfo?.artwork != null) {
                    try {
                        albumArtFile = createAlbumArtFile(context).canonicalFile
                        info.artworkInfo.artwork.compress(
                            Bitmap.CompressFormat.JPEG,
                            100,
                            albumArtFile.outputStream()
                        )
                        artwork = AndroidArtwork.createArtworkFromFile(albumArtFile)
                    } catch (e: IOException) {
                        e.printStackTrace()
                    }
                }

                var wroteArtwork = false
                var deletedArtwork = false

                for (filePath in info.filePaths!!) {
                    try {
                        val originFile = File(filePath)
                        // A force-scanned song is only reachable through its document URI
                        val isDocument = filePath.startsWith("content://")
                        val cacheFile = File(
                            context.cacheDir,
                            if (isDocument) ForcedSongs.cacheFileName(filePath) else originFile.name
                        )
                        cacheFiles.add(cacheFile)

                        if (isDocument) {
                            ForcedSongs.copyToCache(context, filePath, cacheFile)
                        } else {
                            originFile.inputStream().use { input ->
                                cacheFile.outputStream().use { output ->
                                    input.copyTo(output)
                                }
                            }
                        }

                        val audioFile = AudioFileIO.read(cacheFile)
                        val tag = audioFile.tagOrCreateAndSetDefault

                        if (info.fieldKeyValueMap != null) {
                            for ((key, newValue) in info.fieldKeyValueMap) {
                                try {
                                    val currentValue = tag.getFirst(key)
                                    if (currentValue != newValue) {
                                        if (newValue.isEmpty()) {
                                            tag.deleteField(key)
                                        } else {
                                            tag.setField(key, newValue)
                                        }
                                    }
                                } catch (e: FieldDataInvalidException) {
                                    withContext(Dispatchers.Main) {
                                        context.showToast(R.string.could_not_write_tags_to_file)
                                    }
                                    return@withContext listOf<File>()
                                } catch (e: Exception) {
                                    e.printStackTrace()
                                }
                            }
                        }
                        if (info.artworkInfo != null) {
                            if (info.artworkInfo.artwork == null) {
                                tag.deleteArtworkField()
                                deletedArtwork = true
                            } else if (artwork != null) {
                                tag.deleteArtworkField()
                                tag.setField(artwork)
                                wroteArtwork = true
                            }
                        }
                        audioFile.commit()
                    } catch (e: CannotReadException) {
                        e.printStackTrace()
                    } catch (e: IOException) {
                        e.printStackTrace()
                    } catch (e: CannotWriteException) {
                        e.printStackTrace()
                    } catch (e: TagException) {
                        e.printStackTrace()
                    } catch (e: ReadOnlyFileException) {
                        e.printStackTrace()
                    } catch (e: InvalidAudioFrameException) {
                        e.printStackTrace()
                    }
                }
                if (wroteArtwork || deletedArtwork) {
                    val albumId = info.artworkInfo!!.albumId
                    // Force-scanned albums have no MediaStore row to hold artwork.
                    if (albumId > FORCED_SONG_MAX_ID) {
                        if (wroteArtwork) {
                            insertAlbumArt(context, albumId, albumArtFile!!.path)
                        } else {
                            deleteAlbumArt(context, albumId)
                        }
                    }
                }
                cacheFiles
            }

        /**
         * Writes [info] into songs from force-scanned folders. Their documents sit
         * on a tree the user granted, so they are edited in the cache and written
         * straight back with no MediaStore consent step.
         *
         * @return false when at least one song could not be written
         */
        suspend fun writeTagsToDocuments(
            context: Context,
            uris: List<Uri>,
            info: AudioTagInfo,
        ): Boolean = withContext(Dispatchers.IO) {
            val cacheFiles = try {
                writeTagsToFilesR(context, info)
            } catch (e: Exception) {
                logFailure(e)
                emptyList()
            }
            if (cacheFiles.size != uris.size) return@withContext false
            var written = true
            for (i in uris.indices) {
                // Never write back a copy that failed to be read or edited.
                if (cacheFiles[i].length() > 0L) {
                    written = written && copyBack(context, uris[i], cacheFiles[i])
                } else {
                    written = false
                }
                cacheFiles[i].delete()
            }
            // The stored scan no longer matches these files: the next load of the
            // library scans them again, and this tells open screens to load.
            ForcedSongs.invalidate()
            LocalBroadcastManager.getInstance(context).sendBroadcast(Intent(MEDIA_STORE_CHANGED))
            written
        }

        /** Copies an edited cache copy over the song at [uri]. Returns false when that failed. */
        fun copyBack(context: Context, uri: Uri, cacheFile: File): Boolean = try {
            // "wt" truncates, so a smaller file never keeps trailing bytes of the old one.
            context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                cacheFile.inputStream().use { it.copyTo(output) }
            } != null
        } catch (e: Exception) {
            logFailure(e)
            false
        }

        /** Compresses the chosen cover once, so that a batch embeds the same picture everywhere. */
        fun prepareArtwork(context: Context, artworkInfo: ArtworkInfo?): Artwork? {
            val bitmap = artworkInfo?.artwork ?: return null
            return try {
                val albumArtFile = createAlbumArtFile(context).canonicalFile
                bitmap.compress(Bitmap.CompressFormat.JPEG, 100, albumArtFile.outputStream())
                AndroidArtwork.createArtworkFromFile(albumArtFile)
            } catch (e: IOException) {
                e.printStackTrace()
                null
            }
        }

        /**
         * Copies the song at [data], a file path or a force-scanned song's document
         * URI, to the cache and applies [values] and [artworkInfo] to the copy.
         * The song itself is left alone: the caller decides how the copy goes back.
         *
         * @return the edited copy, or null when the song could not be read or written
         */
        fun editCacheCopy(
            context: Context,
            data: String,
            values: Map<FieldKey, String>,
            artwork: Artwork?,
            artworkInfo: ArtworkInfo?,
        ): File? {
            val cacheFile = File(context.cacheDir, "batch_${ForcedSongs.cacheFileName(data)}")
            return try {
                if (data.startsWith("content://")) {
                    ForcedSongs.copyToCache(context, data, cacheFile)
                } else {
                    File(data).inputStream().use { input ->
                        cacheFile.outputStream().use { input.copyTo(it) }
                    }
                }
                val audioFile = AudioFileIO.read(cacheFile)
                val tag = audioFile.tagOrCreateAndSetDefault
                for ((key, newValue) in values) {
                    if (tag.getFirst(key) != newValue) {
                        if (newValue.isEmpty()) tag.deleteField(key) else tag.setField(key, newValue)
                    }
                }
                if (artworkInfo != null) {
                    tag.deleteArtworkField()
                    if (artwork != null) tag.setField(artwork)
                }
                audioFile.commit()
                cacheFile
            } catch (e: Exception) {
                logFailure(e)
                cacheFile.delete()
                null
            }
        }

        // logE() logs only the message, and inside a coroutine it names the coroutine
        // as the tag; the full trace is what a failed tag write needs.
        private fun logFailure(e: Exception) = Log.e("TagWriter", "Writing tags failed", e)
    }
}