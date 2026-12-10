package code.name.monkey.retromusic.preferences

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.AttributeSet
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.BlendModeColorFilterCompat
import androidx.core.graphics.BlendModeCompat.SRC_IN
import androidx.core.net.toUri
import androidx.fragment.app.DialogFragment
import androidx.preference.Preference
import code.name.monkey.appthemehelper.common.prefs.supportv7.ATEDialogPreference
import code.name.monkey.retromusic.FORCED_SCAN_DIRECTORIES
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.extensions.accentTextColor
import code.name.monkey.retromusic.extensions.colorButtons
import code.name.monkey.retromusic.extensions.colorControlNormal
import code.name.monkey.retromusic.extensions.materialDialog
import code.name.monkey.retromusic.extensions.showToast
import code.name.monkey.retromusic.fragments.LibraryViewModel
import code.name.monkey.retromusic.fragments.ReloadType
import code.name.monkey.retromusic.fragments.settings.AbsSettingsFragment
import code.name.monkey.retromusic.repository.ForcedSongs
import code.name.monkey.retromusic.util.PreferenceUtil
import org.koin.androidx.viewmodel.ext.android.activityViewModel

class ForcedScanPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = -1,
    defStyleRes: Int = -1,
) : ATEDialogPreference(context, attrs, defStyleAttr, defStyleRes) {

    init {
        icon?.colorFilter =
            BlendModeColorFilterCompat.createBlendModeColorFilterCompat(
                context.colorControlNormal(),
                SRC_IN
            )
    }
}

/**
 * Folders whose songs are shown even though they hold a `.nomedia` file. Each
 * one is granted through the system folder picker, so no extra permission is
 * needed.
 */
class ForcedScanPreferenceDialog : DialogFragment() {

    companion object {
        fun newInstance(): ForcedScanPreferenceDialog {
            return ForcedScanPreferenceDialog()
        }
    }

    private val libraryViewModel by activityViewModel<LibraryViewModel>()

    private val pickFolder =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data
            if (result.resultCode == Activity.RESULT_OK && uri != null) {
                addFolder(uri)
            }
        }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val folders = PreferenceUtil.forcedScanDirectories
        val labels = folders.map {
            val uri = it.toUri()
            // Without write access tags cannot be edited; the user can fix that by re-adding.
            val readOnly = !ForcedSongs.canWrite(requireContext(), uri)
            label(uri) + if (readOnly) " ${getString(R.string.forced_scan_read_only)}" else ""
        }
        val builder = materialDialog(R.string.pref_header_forced_scan)
            .setPositiveButton(R.string.done) { _, _ -> dismiss() }
            .setNegativeButton(R.string.add_action, null)
        if (folders.isEmpty()) {
            builder.setMessage(R.string.forced_scan_empty)
        } else {
            builder.setItems(labels.toTypedArray()) { _, which ->
                confirmRemove(folders.elementAt(which), labels[which])
            }
        }
        return builder.create().apply {
            setOnShowListener {
                getButton(AlertDialog.BUTTON_POSITIVE).accentTextColor()
                // Keep the dialog open while the picker is up, so the result lands here.
                getButton(AlertDialog.BUTTON_NEGATIVE).apply {
                    accentTextColor()
                    setOnClickListener { pickFolder() }
                }
            }
        }
    }

    private fun pickFolder() {
        pickFolder.launch(
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                putExtra("android.content.extra.SHOW_ADVANCED", true)
            }
        )
    }

    private fun addFolder(uri: Uri) {
        val context = requireContext()
        // Tag editing needs write access; a folder that only grants reading is still scanned.
        val granted = persist(context, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                || persist(context, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (!granted) {
            context.showToast(R.string.forced_scan_grant_failed)
            return
        }
        update(PreferenceUtil.forcedScanDirectories + uri.toString())
    }

    private fun persist(context: Context, uri: Uri, flags: Int): Boolean = try {
        context.contentResolver.takePersistableUriPermission(uri, flags)
        true
    } catch (e: SecurityException) {
        false
    }

    private fun confirmRemove(uri: String, label: String) {
        // Picking an item dismisses this dialog, so by the time the user confirms
        // it is detached: what the confirmation needs is taken hold of here.
        val contentResolver = requireContext().contentResolver
        val libraryViewModel = libraryViewModel
        materialDialog(R.string.remove_from_forced_scan)
            .setMessage(getString(R.string.do_you_want_to_remove_from_forced_scan, label))
            .setPositiveButton(R.string.remove_action) { _, _ ->
                // The SD-card write grant is taken on the same kind of URI; leave it alone.
                if (PreferenceUtil.safSdCardUri != uri) {
                    listOf(Intent.FLAG_GRANT_READ_URI_PERMISSION, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        .forEach { flag ->
                            runCatching {
                                contentResolver.releasePersistableUriPermission(uri.toUri(), flag)
                            }
                        }
                }
                update(PreferenceUtil.forcedScanDirectories - uri, libraryViewModel)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .colorButtons()
            .show()
    }

    private fun update(
        directories: Set<String>,
        libraryViewModel: LibraryViewModel = this.libraryViewModel,
    ) {
        PreferenceUtil.forcedScanDirectories = directories
        ForcedSongs.invalidate()
        // Each call runs its own IO job; the first one rescans.
        libraryViewModel.forceReload(ReloadType.Songs)
        libraryViewModel.forceReload(ReloadType.Albums)
        libraryViewModel.forceReload(ReloadType.Artists)
        refresh()
    }

    /** The list is built in onCreateDialog, so reopen the dialog to show the change. */
    private fun refresh() {
        val settings = parentFragment as? AbsSettingsFragment
        val preference = settings?.preferenceScreen
            ?.findPreference<Preference>(FORCED_SCAN_DIRECTORIES)
        dismiss()
        if (settings != null && preference != null) {
            settings.onDisplayPreferenceDialog(preference)
        }
    }

    private fun label(uri: Uri): String =
        ForcedSongs.path(uri) ?: uri.lastPathSegment ?: uri.toString()
}
