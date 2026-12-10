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

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup
import android.widget.EditText
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import code.name.monkey.appthemehelper.util.ToolbarContentTintHelper
import code.name.monkey.appthemehelper.util.VersionUtils
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.activities.tageditor.BatchTagWriter
import code.name.monkey.retromusic.activities.tageditor.MatchedSong
import code.name.monkey.retromusic.activities.tageditor.PendingTagWrite
import code.name.monkey.retromusic.adapter.BatchMatchAdapter
import code.name.monkey.retromusic.databinding.FragmentBatchTagEditorBinding
import code.name.monkey.retromusic.extensions.accentColor
import code.name.monkey.retromusic.extensions.colorButtons
import code.name.monkey.retromusic.extensions.dip
import code.name.monkey.retromusic.extensions.showToast
import code.name.monkey.retromusic.fragments.base.AbsMainActivityFragment
import code.name.monkey.retromusic.interfaces.IScrollHelper
import code.name.monkey.retromusic.model.ArtworkInfo
import code.name.monkey.retromusic.repository.SongRepository
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.chrisbanes.insetter.applyInsetter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jaudiotagger.tag.FieldKey
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import java.io.ByteArrayOutputStream
import java.util.EnumMap

/**
 * A library tab that changes the tags of many songs at once. The user picks
 * the songs with a pattern matched against their file paths, sees the result,
 * and every field that is filled in is written into all of them. See [BatchTagWriter].
 *
 * Everything typed here is kept in [BatchTagEditorViewModel], which outlives
 * the fragment: switching tabs does not lose the work in progress.
 */
class BatchTagEditorFragment : AbsMainActivityFragment(R.layout.fragment_batch_tag_editor),
    IScrollHelper {

    private var _binding: FragmentBatchTagEditorBinding? = null
    private val binding get() = _binding!!

    private val songRepository by inject<SongRepository>()
    private val model: BatchTagEditorViewModel by activityViewModel()
    private val adapter = BatchMatchAdapter()

    /** [BatchTagEditorViewModel.cover] decoded for as long as this view shows it. */
    private var coverBitmap: Bitmap? = null

    /** Edited copies that have not been copied over their songs yet. */
    private var pending = listOf<PendingTagWrite>()

    private val pickArtwork =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) loadArtwork(uri)
        }

    private val consent =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) writeBack() else discardPending()
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = FragmentBatchTagEditorBinding.inflate(inflater, container, false)
        .also { _binding = it }.root

    // The list's touch listener only watches the gesture to hold it for the list;
    // it never consumes events, so there is no click to perform.
    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // The app bar of a library tab: its title, and the search icon every tab carries.
        binding.appBarLayout.title = getString(R.string.batch_tag_editor)
        binding.appBarLayout.toolbar.setNavigationOnClickListener {
            findNavController().navigate(R.id.action_search, null, navOptions)
        }
        // Before the tint below, which colors every icon the toolbar holds.
        addRefreshButton()
        ToolbarContentTintHelper.colorBackButton(binding.appBarLayout.toolbar)

        binding.matchedList.layoutManager = LinearLayoutManager(requireContext())
        binding.matchedList.adapter = adapter
        // The list is its own scroll area inside the page. Left to coordinate
        // with the page, the page's scroll view ends up taking most drags that
        // start on the list, so nothing in the list could be reached.
        binding.matchedList.isNestedScrollingEnabled = false
        binding.matchedList.setOnTouchListener { list, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> list.parent.requestDisallowInterceptTouchEvent(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    list.parent.requestDisallowInterceptTouchEvent(false)
            }
            false
        }
        // The tab is laid out behind the bottom bar: without its inset the Save
        // button ends up under the bar's touch area.
        binding.scrollView.applyInsetter {
            type(navigationBars = true) { padding(bottom = true) }
        }

        // Every edit goes straight to the view model, so the views can be
        // rebuilt from it whenever the tab is shown again.
        binding.pattern.doAfterTextChanged { model.pattern = it?.toString().orEmpty() }
        fields().forEach { (key, field) ->
            field.doAfterTextChanged {
                model.fields[key] = it?.toString().orEmpty()
                if (key == FieldKey.TITLE) adapter.titleTemplate = it?.toString().orEmpty()
            }
        }
        binding.preview.setOnClickListener { preview() }
        binding.editorImage.setOnClickListener { chooseCover() }
        binding.save.setOnClickListener { save() }

        binding.save.accentColor()
        binding.preview.accentColor()
        binding.progress.accentColor()
        containers().forEach { it.accentColor() }
        binding.editorImage.clipToOutline = true
        binding.editorImage.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(
                    0, 0, view.width, view.height,
                    dip(R.dimen.m3_card_large_radius).toFloat()
                )
            }
        }
        restore()
    }

    override fun onDestroyView() {
        // Copies that never reached their songs are of no use to anyone.
        pending.forEach { it.cacheFile.delete() }
        pending = emptyList()
        Glide.with(this).clear(artworkTarget)
        coverBitmap = null
        _binding = null
        super.onDestroyView()
    }

    override fun scrollToTop() {
        _binding?.scrollView?.scrollTo(0, 0)
    }

    override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) = Unit

    override fun onMenuItemSelected(menuItem: MenuItem): Boolean = false

    /**
     * The refresh icon goes beside the search icon, which is the toolbar's
     * navigation icon. The slot next in line is the toolbar's logo: a plain
     * child view would end up after the title instead. The toolbar exposes no
     * view for its logo, so it is looked up among the children to make it
     * clickable.
     */
    private fun addRefreshButton() {
        val toolbar = binding.appBarLayout.toolbar
        toolbar.logo = AppCompatResources.getDrawable(requireContext(), R.drawable.ic_refresh)
        val description = getString(R.string.refresh_all_audio)
        toolbar.logoDescription = description
        // Found by its description, which no other view in this toolbar carries.
        val logo = (0 until toolbar.childCount).map(toolbar::getChildAt)
            .firstOrNull { it.contentDescription == description }
            ?: return
        val padding = (12 * resources.displayMetrics.density).toInt()
        logo.setPadding(padding, padding, padding, padding)
        // The toolbar tint colors the icon; the ripple comes from the theme's borderless style.
        logo.background = TypedValue().let {
            requireContext().theme.resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, it, true
            )
            ContextCompat.getDrawable(requireContext(), it.resourceId)
        }
        logo.setOnClickListener { refreshAll() }
    }

    /**
     * Makes the library reread every song's tags. Nothing does this on its own
     * after a batch is saved, so that saving never starts a scan.
     */
    private fun refreshAll() {
        showToast(R.string.refresh_all_audio_started)
        model.matches = emptyList()
        showMatches(emptyList(), countIfEmpty = false)
        viewLifecycleOwner.lifecycleScope.launch {
            val songs = withContext(Dispatchers.IO) { songRepository.songs() }
            BatchTagWriter.rescanAll(requireContext(), songs)
        }
    }

    /** Puts what an earlier visit left in the view model back on screen. */
    private fun restore() {
        binding.pattern.setText(model.pattern)
        fields().forEach { (key, field) -> field.setText(model.fields[key] ?: "") }
        when {
            model.removeCover -> showRemovedCover()
            model.cover != null -> {
                coverBitmap = BitmapFactory.decodeByteArray(model.cover, 0, model.cover!!.size)
                binding.editorImage.setImageBitmap(coverBitmap)
                binding.coverLabel.text = ""
            }
        }
        // A count is only meaningful once a preview ran, which is what filled the list.
        showMatches(model.matches, countIfEmpty = false)
    }

    private fun showMatches(matches: List<MatchedSong>, countIfEmpty: Boolean = true) {
        adapter.submit(matches)
        binding.matchCount.text = when {
            model.pattern.isEmpty() -> ""
            matches.isEmpty() && !countIfEmpty -> ""
            else -> getString(R.string.batch_match_count, matches.size)
        }
    }

    /** The tag fields of the form and the key each one writes. */
    private fun fields(): Map<FieldKey, EditText> = mapOf(
        FieldKey.TITLE to binding.titleText,
        FieldKey.ALBUM to binding.albumText,
        FieldKey.ARTIST to binding.artistText,
        FieldKey.ALBUM_ARTIST to binding.albumArtistText,
        FieldKey.COMPOSER to binding.composerText,
        FieldKey.GENRE to binding.genreText,
        FieldKey.YEAR to binding.yearText,
        FieldKey.TRACK to binding.trackText,
    )

    private fun containers() = with(binding) {
        listOf(
            patternContainer, titleContainer, albumContainer, artistContainer, albumArtistContainer,
            composerContainer, genreContainer, yearContainer, trackContainer,
        )
    }

    private fun preview() {
        val pattern = pattern() ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val matches = match(pattern)
            model.matches = matches
            showMatches(matches)
        }
    }

    private fun save() {
        val pattern = pattern() ?: return
        val templates = templates()
        val artworkInfo = artworkInfo()
        if (templates.isEmpty() && artworkInfo == null) {
            showToast(R.string.batch_nothing_to_change)
            return
        }
        showBusy(true)
        viewLifecycleOwner.lifecycleScope.launch {
            // Matched again instead of reusing the preview: the songs may have changed since.
            val matches = match(pattern)
            val writes = BatchTagWriter.write(requireContext(), matches, templates, artworkInfo) { done, total ->
                withContext(Dispatchers.Main) {
                    _binding?.progressText?.text = getString(R.string.batch_processing, done, total)
                }
            }
            pending = writes
            when {
                writes.isEmpty() -> {
                    showBusy(false)
                    showMatches(matches)
                }
                // MediaStore songs on Android 11+ may only be overwritten after the user agreed.
                VersionUtils.hasR() && writes.any { it.needsConsent } -> requestConsent()
                else -> writeBack()
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun requestConsent() {
        val uris = pending.filter { it.needsConsent }.map { it.uri }
        val request = MediaStore.createWriteRequest(requireContext().contentResolver, uris)
        consent.launch(IntentSenderRequest.Builder(request).build())
    }

    private fun writeBack() {
        val writes = pending
        pending = emptyList()
        viewLifecycleOwner.lifecycleScope.launch {
            val written = BatchTagWriter.writeBack(requireContext(), writes)
            showToast(getString(R.string.batch_result, written, writes.size))
            // The tab stays open: another batch may follow, and what was typed is kept.
            model.matches = emptyList()
            showMatches(emptyList())
            showBusy(false)
        }
    }

    /** The user declined to let the songs be modified: keep the page so the batch can start over. */
    private fun discardPending() {
        pending.forEach { it.cacheFile.delete() }
        pending = emptyList()
        showBusy(false)
    }

    /** The pattern field as a regex, or null after clearing the matches and saying why not. */
    private fun pattern(): Regex? {
        val text = _binding?.pattern?.text?.toString().orEmpty()
        if (text.isEmpty()) {
            model.matches = emptyList()
            showMatches(emptyList())
            return null
        }
        return try {
            Regex(text)
        } catch (e: Exception) {
            showToast(R.string.batch_invalid_pattern)
            null
        }
    }

    private suspend fun match(pattern: Regex) = withContext(Dispatchers.IO) {
        BatchTagWriter.match(songRepository.songs(), pattern)
    }

    /** The filled-in fields as [FieldKey] to pattern. A blank field is left out and keeps its value. */
    private fun templates(): Map<FieldKey, String> {
        val templates = EnumMap<FieldKey, String>(FieldKey::class.java)
        for ((key, field) in fields()) {
            field.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { templates[key] = it }
        }
        return templates
    }

    /** The album id is unused here: a batch spans albums, so the cover is only embedded. */
    private fun artworkInfo(): ArtworkInfo? = when {
        model.removeCover -> ArtworkInfo(0, null)
        coverBitmap != null -> ArtworkInfo(0, coverBitmap)
        else -> null
    }

    private fun chooseCover() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.update_image)
            .setItems(
                arrayOf(
                    getString(R.string.pick_from_local_storage),
                    getString(R.string.remove_cover)
                )
            ) { _, which ->
                if (which == 0) {
                    pickArtwork.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                } else {
                    model.cover = null
                    model.removeCover = true
                    coverBitmap = null
                    showRemovedCover()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .colorButtons()
            .show()
    }

    private fun showRemovedCover() {
        binding.editorImage.setImageResource(R.drawable.default_audio_art)
        binding.coverLabel.setText(R.string.remove_cover)
    }

    private var artworkTarget: CustomTarget<Bitmap>? = null

    private fun loadArtwork(uri: Uri) {
        val target = object : CustomTarget<Bitmap>() {
            override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                // Kept compressed in the view model; decoded again whenever the tab comes back.
                val jpeg = ByteArrayOutputStream().let { out ->
                    resource.compress(Bitmap.CompressFormat.JPEG, 100, out)
                    out.toByteArray()
                }
                model.cover = jpeg
                model.removeCover = false
                if (_binding == null) return
                coverBitmap = resource
                binding.editorImage.setImageBitmap(resource)
                binding.coverLabel.text = ""
            }

            override fun onLoadCleared(placeholder: Drawable?) = Unit
        }
        artworkTarget = target
        Glide.with(this).asBitmap().load(uri).override(2048, 2048).into(target)
    }

    private fun showBusy(busy: Boolean) {
        _binding?.progress?.isVisible = busy
        _binding?.progressText?.isVisible = busy
        _binding?.save?.isEnabled = !busy
        _binding?.preview?.isEnabled = !busy
    }
}
