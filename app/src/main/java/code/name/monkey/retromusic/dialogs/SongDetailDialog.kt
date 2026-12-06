/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 */

package code.name.monkey.retromusic.dialogs

import android.app.Dialog
import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.Spanned
import android.util.Log
import androidx.core.os.BundleCompat
import androidx.core.os.bundleOf
import androidx.core.text.parseAsHtml
import androidx.fragment.app.DialogFragment
import code.name.monkey.appthemehelper.util.VersionUtils
import code.name.monkey.retromusic.EXTRA_SONG
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.DialogFileDetailsBinding
import code.name.monkey.retromusic.extensions.colorButtons
import code.name.monkey.retromusic.extensions.isForceScanned
import code.name.monkey.retromusic.extensions.materialDialog
import code.name.monkey.retromusic.extensions.uri
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.repository.ForcedSongs
import code.name.monkey.retromusic.util.MusicUtil
import org.jaudiotagger.audio.AudioFileIO
import java.io.File

class SongDetailDialog : DialogFragment() {

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context: Context = requireContext()
        val binding = DialogFileDetailsBinding.inflate(layoutInflater)

        val song = BundleCompat.getParcelable(requireArguments(), EXTRA_SONG, Song::class.java)
        with(binding) {
            fileName.text = makeTextWithTitle(context, R.string.label_file_name, "-")
            filePath.text = makeTextWithTitle(context, R.string.label_file_path, "-")
            fileSize.text = makeTextWithTitle(context, R.string.label_file_size, "-")
            fileFormat.text = makeTextWithTitle(context, R.string.label_file_format, "-")
            trackLength.text = makeTextWithTitle(context, R.string.label_track_length, "-")
            bitrate.text = makeTextWithTitle(context, R.string.label_bit_rate, "-")
            samplingRate.text = makeTextWithTitle(context, R.string.label_sampling_rate, "-")
        }

        if (song != null) {
            val songFile = File(song.data)
            if (song.isForceScanned) {
                // There is no file path to inspect: the same details come from the document.
                showDocumentDetails(context, binding, song)
            } else if (songFile.exists()) {
                binding.fileName.text =
                    makeTextWithTitle(context, R.string.label_file_name, songFile.name)
                binding.filePath.text =
                    makeTextWithTitle(context, R.string.label_file_path, songFile.absolutePath)

                binding.dateModified.text = makeTextWithTitle(
                    context, R.string.label_last_modified,
                    MusicUtil.getDateModifiedString(songFile.lastModified())
                )

                binding.fileSize.text =
                    makeTextWithTitle(
                        context,
                        R.string.label_file_size,
                        getFileSizeString(songFile.length())
                    )
                try {

                    if (songFile.extension.equals("opus", ignoreCase = true)) {

                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(songFile.absolutePath)

                            val bitrate =
                                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                                    ?.toIntOrNull() ?: 0
                            val sampleRate = if (VersionUtils.hasS()) {
                                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                                    ?.toIntOrNull() ?: 0
                            } else 0
                            val duration =
                                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                    ?.toLongOrNull() ?: 0L

                            binding.fileFormat.text =
                                makeTextWithTitle(context, R.string.label_file_format, "Opus")
                            binding.trackLength.text = makeTextWithTitle(
                                context,
                                R.string.label_track_length,
                                MusicUtil.getReadableDurationString(duration)
                            )
                            binding.bitrate.text = makeTextWithTitle(
                                context,
                                R.string.label_bit_rate,
                                "${bitrate / 1000} kb/s"
                            )
                            binding.samplingRate.text =
                                makeTextWithTitle(
                                    context,
                                    R.string.label_sampling_rate,
                                    "$sampleRate Hz"
                                )
                        } finally {
                            retriever.release()
                        }
                    } else {
                        // Use JAudioTagger for other formats
                        val audioFile = AudioFileIO.read(songFile)
                        val audioHeader = audioFile.audioHeader

                        binding.fileFormat.text =
                            makeTextWithTitle(context, R.string.label_file_format, audioHeader.format)
                        binding.trackLength.text = makeTextWithTitle(
                            context,
                            R.string.label_track_length,
                            MusicUtil.getReadableDurationString((audioHeader.trackLength * 1000).toLong())
                        )
                        binding.bitrate.text = makeTextWithTitle(
                            context,
                            R.string.label_bit_rate,
                            audioHeader.bitRate + " kb/s"
                        )
                        binding.samplingRate.text =
                            makeTextWithTitle(
                                context,
                                R.string.label_sampling_rate,
                                audioHeader.sampleRate + " Hz"
                            )
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "error while reading the song file", e)
                    // fallback
                    binding.trackLength.text = makeTextWithTitle(
                        context,
                        R.string.label_track_length,
                        MusicUtil.getReadableDurationString(song.duration)
                    )
                }
            } else {
                // fallback
                binding.fileName.text =
                    makeTextWithTitle(context, R.string.label_file_name, song.title)
                binding.trackLength.text = makeTextWithTitle(
                    context,
                    R.string.label_track_length,
                    MusicUtil.getReadableDurationString(song.duration)
                )
            }
        }
        return materialDialog(R.string.action_details)
            .setPositiveButton(android.R.string.ok, null)
            .setView(binding.root)
            .create()
            .colorButtons()
    }

    companion object {

        val TAG: String = SongDetailDialog::class.java.simpleName

        fun create(song: Song): SongDetailDialog {
            return SongDetailDialog().apply {
                arguments = bundleOf(
                    EXTRA_SONG to song
                )
            }
        }

        private fun makeTextWithTitle(context: Context, titleResId: Int, text: String?): Spanned {
            return ("<b>" + context.resources.getString(titleResId) + ": " + "</b>" + text)
                .parseAsHtml()
        }

        /**
         * Counterpart of the file block above for songs from force-scanned folders.
         * Nothing is copied: the document's columns and MediaMetadataRetriever answer
         * everything. Fields that cannot be determined keep their "-" placeholder.
         */
        private fun showDocumentDetails(
            context: Context,
            binding: DialogFileDetailsBinding,
            song: Song,
        ) {
            fun column(name: String): String? =
                context.contentResolver.query(song.uri, arrayOf(name), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }

            val name = column(DocumentsContract.Document.COLUMN_DISPLAY_NAME) ?: song.title
            val size = column(DocumentsContract.Document.COLUMN_SIZE)?.toLongOrNull() ?: 0L
            val modified =
                column(DocumentsContract.Document.COLUMN_LAST_MODIFIED)?.toLongOrNull() ?: 0L
            val format = name.substringAfterLast('.', "").uppercase()

            binding.fileName.text = makeTextWithTitle(context, R.string.label_file_name, name)
            binding.filePath.text = makeTextWithTitle(
                context, R.string.label_file_path, ForcedSongs.path(song.uri) ?: song.data
            )
            if (modified > 0L) {
                binding.dateModified.text = makeTextWithTitle(
                    context, R.string.label_last_modified, MusicUtil.getDateModifiedString(modified)
                )
            }
            binding.fileSize.text =
                makeTextWithTitle(context, R.string.label_file_size, getFileSizeString(size))
            if (format.isNotEmpty()) {
                binding.fileFormat.text =
                    makeTextWithTitle(context, R.string.label_file_format, format)
            }

            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, song.uri)
                val bitrate =
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                        ?.toIntOrNull() ?: 0
                val sampleRate = if (VersionUtils.hasS()) {
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                        ?.toIntOrNull() ?: 0
                } else 0
                binding.trackLength.text = makeTextWithTitle(
                    context, R.string.label_track_length, MusicUtil.getReadableDurationString(song.duration)
                )
                if (bitrate > 0) {
                    binding.bitrate.text = makeTextWithTitle(
                        context, R.string.label_bit_rate, "${bitrate / 1000} kb/s"
                    )
                }
                if (sampleRate > 0) {
                    binding.samplingRate.text = makeTextWithTitle(
                        context, R.string.label_sampling_rate, "$sampleRate Hz"
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "error while reading the song document", e)
                binding.trackLength.text = makeTextWithTitle(
                    context, R.string.label_track_length, MusicUtil.getReadableDurationString(song.duration)
                )
            } finally {
                retriever.release()
            }
        }

        private fun getFileSizeString(sizeInBytes: Long): String {
            val fileSizeInKB = sizeInBytes / 1024
            val fileSizeInMB = fileSizeInKB / 1024
            return "$fileSizeInMB MB"
        }
    }
}