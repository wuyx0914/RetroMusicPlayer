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

package code.name.monkey.retromusic.dialogs

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.format.DateUtils
import android.util.Log
import android.view.WindowManager
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.findNavController
import code.name.monkey.appthemehelper.util.VersionUtils
import code.name.monkey.retromusic.EXTRA_SONG
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.activities.tageditor.TagWriter
import code.name.monkey.retromusic.databinding.DialogGenerateLyricsBinding
import code.name.monkey.retromusic.extensions.extraNotNull
import code.name.monkey.retromusic.extensions.isForceScanned
import code.name.monkey.retromusic.extensions.materialDialog
import code.name.monkey.retromusic.extensions.showToast
import code.name.monkey.retromusic.extensions.uri
import code.name.monkey.retromusic.fragments.settings.SettingsFragmentArgs
import code.name.monkey.retromusic.lyrics.SpeechLyricsGenerator
import code.name.monkey.retromusic.lyrics.SpeechModel
import code.name.monkey.retromusic.model.AudioTagInfo
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.util.LyricUtil
import code.name.monkey.retromusic.util.UriUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jaudiotagger.tag.FieldKey
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.File

/** Shows the progress of [SpeechLyricsGenerator] and saves the result as the song's synced lyrics. */
class GenerateLyricsDialog : DialogFragment(), KoinComponent {

    private val generator by inject<SpeechLyricsGenerator>()
    private val speechModel by inject<SpeechModel>()
    private val song: Song by extraNotNull(EXTRA_SONG)
    private val replacesLyrics: Boolean by extraNotNull(EXTRA_REPLACES_LYRICS)
    private var views: DialogGenerateLyricsBinding? = null
    private var job: Job? = null
    /** True while this dialog only points the user at the settings, where the model is downloaded. */
    private var needsModel = false
    private var last: SpeechLyricsGenerator.Event? = null
    private var lineCount = 0
    private var cacheFile: File? = null

    /** Runs once Android has let the app write; null while nothing waits for that. */
    private var pendingWrite: (suspend (Context) -> Boolean)? = null

    private val writeLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val write = pendingWrite
        pendingWrite = null
        lifecycleScope.launch {
            val context = context
            val written = result.resultCode == Activity.RESULT_OK && context != null &&
                write != null && withContext(Dispatchers.IO) { write(context) }
            cacheFile?.delete()
            cacheFile = null
            if (written) {
                saved()
            } else {
                context?.showToast(R.string.generate_lyrics_not_saved)
            }
            dismiss()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The recognition lived in the lost process; there is nothing left to show.
        if (savedInstanceState != null && job == null) dismissAllowingStateLoss()
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        // The model is downloaded from the settings, on the user's own initiative.
        if (!speechModel.isReady) {
            needsModel = true
            return needsModelDialog()
        }
        val binding = DialogGenerateLyricsBinding.inflate(layoutInflater)
        views = binding
        binding.song.text = song.title
        binding.warning.isVisible = replacesLyrics
        val dialog = materialDialog(R.string.action_generate_lyrics)
            .setView(binding.root)
            .setCancelable(false)
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                job?.cancel()
                dismiss()
            }
            .create()
        // Long audio takes minutes; a screen that goes to sleep must not hide the progress.
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        return dialog
    }

    override fun onStart() {
        super.onStart()
        if (needsModel) return
        if (job == null) start() else render(last)
    }

    private fun needsModelDialog(): Dialog =
        materialDialog(R.string.speech_model_title)
            .setMessage(R.string.speech_model_needed)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.speech_model_go_to_settings) { _, _ ->
                requireActivity().findNavController(R.id.fragment_container).navigate(
                    R.id.settings_fragment,
                    SettingsFragmentArgs(openOtherSettings = true).toBundle(),
                )
            }
            .create()

    private fun start() {
        job = lifecycleScope.launch {
            try {
                generator.generate(song).collect { event ->
                    if (event is SpeechLyricsGenerator.Event.Done) {
                        save(event.lrc)
                    } else {
                        last = event
                        render(event)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Generating lyrics failed", e)
                context?.showToast(R.string.generate_lyrics_failed)
                dismiss()
            }
        }
    }

    private fun render(event: SpeechLyricsGenerator.Event?) {
        val binding = views ?: return
        val running = event as? SpeechLyricsGenerator.Event.Running
        if (running == null) {
            binding.status.setText(R.string.generate_lyrics_preparing)
            binding.progress.isIndeterminate = true
            binding.remaining.isVisible = false
            return
        }
        val known = running.totalMs > 0
        binding.status.text = if (known) {
            getString(R.string.speech_model_progress, elapsed(running.processedMs), elapsed(running.totalMs))
        } else {
            elapsed(running.processedMs)
        }
        binding.progress.isIndeterminate = !known
        if (known) {
            binding.progress.max = 1000
            binding.progress.progress = (running.processedMs * 1000 / running.totalMs).toInt()
        }
        binding.remaining.text =
            running.remainingMs?.let { getString(R.string.generate_lyrics_eta, elapsed(it)) }
        binding.remaining.isVisible = running.remainingMs != null
    }

    private fun elapsed(ms: Long) = DateUtils.formatElapsedTime(ms / 1000)

    /**
     * Stores the lyrics where the lyrics screen looks first: in an existing .lrc file, else in
     * the song's LYRICS tag.
     */
    private fun save(lrc: String) {
        if (lrc.isEmpty()) {
            context?.showToast(R.string.generate_lyrics_no_speech)
            dismiss()
            return
        }
        lineCount = lrc.lineSequence().count { it.isNotBlank() }
        val current = song
        val lrcFile = LyricUtil.getSyncedLyricsFile(current)
        val info = AudioTagInfo(listOf(current.data), mapOf(FieldKey.LYRICS to lrc), null)
        val context = requireContext()
        when {
            // A .lrc file beats the tag on the lyrics screen, so it is the one to replace.
            lrcFile != null && VersionUtils.hasR() -> {
                val uri = UriUtil.getUriFromPath(context, lrcFile.absolutePath)
                requestWrite(listOf(uri)) { c -> writeText(c, uri, lrc) }
            }
            lrcFile != null -> {
                LyricUtil.writeLrc(current, lrc)
                saved()
                dismiss()
            }
            // The document tree is already granted, so there is no consent step to wait for.
            current.isForceScanned -> lifecycleScope.launch {
                if (TagWriter.writeTagsToDocuments(context, listOf(current.uri), info)) {
                    saved()
                } else {
                    context.showToast(R.string.forced_scan_write_failed)
                }
                dismiss()
            }
            // The song is edited in the cache; Android asks before the copy goes back over it.
            VersionUtils.hasR() -> lifecycleScope.launch {
                val file = TagWriter.writeTagsToFilesR(context, info).firstOrNull()
                if (file == null) {
                    context.showToast(R.string.could_not_write_tags_to_file)
                    dismiss()
                    return@launch
                }
                cacheFile = file
                // Never write back a copy that could not be read or edited: it would empty the song.
                requestWrite(listOf(current.uri)) { c ->
                    file.length() > 0L && TagWriter.copyBack(c, current.uri, file)
                }
            }
            else -> {
                LyricUtil.writeLrc(current, lrc)
                saved()
                dismiss()
            }
        }
    }

    /** Asks the user for leave to overwrite [uris]; [write] runs once it is given. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun requestWrite(uris: List<Uri>, write: suspend (Context) -> Boolean) {
        val request = try {
            MediaStore.createWriteRequest(requireContext().contentResolver, uris)
        } catch (e: Exception) {
            Log.e(TAG, "Requesting write access failed", e)
            context?.showToast(R.string.generate_lyrics_not_saved)
            dismiss()
            return
        }
        pendingWrite = write
        writeLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
    }

    private fun writeText(context: Context, uri: Uri, text: String): Boolean = try {
        // "wt" truncates first, so a shorter text never keeps the tail of the old one.
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } != null
    } catch (e: Exception) {
        Log.e(TAG, "Writing the lyrics file failed", e)
        false
    }

    private fun saved() {
        LyricUtil.announceLyricsChanged()
        context?.showToast(getString(R.string.generate_lyrics_saved, lineCount))
    }

    companion object {
        private const val TAG = "GenerateLyrics"
        private const val EXTRA_REPLACES_LYRICS = "replaces_lyrics"

        fun create(song: Song, replacesLyrics: Boolean) = GenerateLyricsDialog().apply {
            arguments = bundleOf(EXTRA_SONG to song, EXTRA_REPLACES_LYRICS to replacesLyrics)
        }
    }
}
