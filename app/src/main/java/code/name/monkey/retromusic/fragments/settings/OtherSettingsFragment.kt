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
package code.name.monkey.retromusic.fragments.settings

import android.annotation.SuppressLint
import android.os.Bundle
import android.text.InputType
import android.text.format.Formatter
import android.view.View
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.preference.Preference
import code.name.monkey.appthemehelper.common.prefs.supportv7.ATEListPreference
import code.name.monkey.retromusic.LANGUAGE_NAME
import code.name.monkey.retromusic.LAST_ADDED_CUTOFF
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.dialogs.SpeechModelDialog
import code.name.monkey.retromusic.extensions.installLanguageAndRecreate
import code.name.monkey.retromusic.extensions.materialDialog
import code.name.monkey.retromusic.fragments.LibraryViewModel
import code.name.monkey.retromusic.fragments.ReloadType.HomeSections
import code.name.monkey.retromusic.lyrics.SpeechModel
import code.name.monkey.retromusic.util.PreferenceUtil
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import com.afollestad.materialdialogs.input.input

/**
 * @author Hemanth S (h4h13).
 */

class OtherSettingsFragment : AbsSettingsFragment(), KoinComponent {
    private val libraryViewModel by activityViewModel<LibraryViewModel>()
    private val speechModel by inject<SpeechModel>()

    override fun invalidateSettings() {
        val languagePreference: ATEListPreference? = findPreference(LANGUAGE_NAME)
        languagePreference?.setOnPreferenceChangeListener { _, _ ->
            restartActivity()
            return@setOnPreferenceChangeListener true
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        PreferenceUtil.languageCode =
            AppCompatDelegate.getApplicationLocales().toLanguageTags().ifEmpty { "auto" }
        addPreferencesFromResource(R.xml.pref_advanced)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val preference: Preference? = findPreference(LAST_ADDED_CUTOFF)
        preference?.setOnPreferenceChangeListener { lastAdded, newValue ->
            setSummary(lastAdded, newValue)
            libraryViewModel.forceReload(HomeSections)
            true
        }
        val languagePreference: Preference? = findPreference(LANGUAGE_NAME)
        languagePreference?.setOnPreferenceChangeListener { prefs, newValue ->
            setSummary(prefs, newValue)
            if (newValue as? String == "auto") {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
            } else {
                // Install the languages from Play Store first and then set the application locale
                requireActivity().installLanguageAndRecreate(newValue.toString()) {
                    AppCompatDelegate.setApplicationLocales(
                        LocaleListCompat.forLanguageTags(
                            newValue as? String
                        )
                    )
                }
            }
            true
        }
        setUpSpeechModel()
    }

    /** The speech model is downloaded from here and nowhere else. */
    @SuppressLint("CheckResult")
    private fun setUpSpeechModel() {
        findPreference<Preference>(SPEECH_MODEL)?.setOnPreferenceClickListener {
            SpeechModelDialog().show(childFragmentManager, SPEECH_MODEL)
            true
        }
        findPreference<Preference>(SPEECH_MODEL_SOURCE)?.setOnPreferenceClickListener {
            materialDialog().show {
                title(R.string.speech_model_source_title)
                input(
                    hint = SpeechModel.DEFAULT_SOURCE,
                    prefill = speechModel.source,
                    inputType = InputType.TYPE_TEXT_VARIATION_URI,
                ) { _, text -> speechModel.source = text.toString() }
                positiveButton(R.string.save) { showSpeechModelState() }
                negativeButton(android.R.string.cancel)
            }
            true
        }
        // The download reports back on this key once it ends.
        childFragmentManager.setFragmentResultListener(SpeechModel.RESULT, viewLifecycleOwner) { _, _ ->
            showSpeechModelState()
        }
        showSpeechModelState()
    }

    private fun showSpeechModelState() {
        findPreference<Preference>(SPEECH_MODEL_SOURCE)?.summary = speechModel.source
        findPreference<Preference>(SPEECH_MODEL)?.summary = getString(
            if (speechModel.isReady) R.string.speech_model_summary_ready
            else R.string.speech_model_summary_missing,
            Formatter.formatShortFileSize(requireContext(), SpeechModel.TOTAL_BYTES),
        )
    }

    companion object {
        private const val SPEECH_MODEL = "speech_model"
        private const val SPEECH_MODEL_SOURCE = "speech_model_source"
    }
}
