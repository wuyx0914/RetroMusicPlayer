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

import android.app.Dialog
import android.os.Bundle
import android.text.format.Formatter
import android.util.Log
import android.view.WindowManager
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.lifecycleScope
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.DialogDownloadModelBinding
import code.name.monkey.retromusic.extensions.materialDialog
import code.name.monkey.retromusic.extensions.showToast
import code.name.monkey.retromusic.lyrics.SpeechModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.IOException

/** Downloads the speech model with a progress bar. Only the settings offer it. */
class SpeechModelDialog : DialogFragment(), KoinComponent {

    private val speechModel by inject<SpeechModel>()
    private var views: DialogDownloadModelBinding? = null
    private var job: Job? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val binding = DialogDownloadModelBinding.inflate(layoutInflater)
        views = binding
        val dialog = materialDialog(R.string.speech_model_downloading)
            .setView(binding.root)
            .setCancelable(false)
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                job?.cancel()
                dismiss()
            }
            .create()
        // 240 MB take minutes; a screen that goes to sleep must not hide the progress.
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        return dialog
    }

    override fun onStart() {
        super.onStart()
        if (job != null) return
        job = lifecycleScope.launch {
            try {
                speechModel.download().collect(::render)
                context?.showToast(R.string.speech_model_downloaded)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Downloading the speech model failed", e)
                // "HTTP 429" from a rate-limited mirror is the one cause the user can act on.
                val status = e.message?.takeIf { e is IOException && it.startsWith("HTTP ") }
                context?.showToast(
                    getString(R.string.speech_model_download_failed) + (status?.let { " ($it)" } ?: "")
                )
            }
            // Tells the settings to read the model's state again.
            setFragmentResult(SpeechModel.RESULT, Bundle.EMPTY)
            dismiss()
        }
    }

    private fun render(bytes: Long) {
        val binding = views ?: return
        val context = binding.root.context
        binding.status.text = getString(
            R.string.speech_model_progress,
            Formatter.formatShortFileSize(context, bytes),
            Formatter.formatShortFileSize(context, SpeechModel.TOTAL_BYTES),
        )
        binding.progress.isIndeterminate = false
        binding.progress.max = 1000
        binding.progress.progress = (bytes * 1000 / SpeechModel.TOTAL_BYTES).toInt()
    }

    companion object {
        private const val TAG = "SpeechModelDialog"
    }
}
