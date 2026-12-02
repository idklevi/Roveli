package org.koitharu.kotatsu.settings.userdata

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.activity.result.ActivityResultCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.viewModels
import androidx.preference.Preference
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backups.domain.BackupUtils
import org.koitharu.kotatsu.backups.ui.backup.BackupService
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.BasePreferenceFragment
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.tryLaunch

@AndroidEntryPoint
class BackupsSettingsFragment : BasePreferenceFragment(R.string.backup_restore),
    ActivityResultCallback<Uri?> {

    private val viewModel: BackupsSettingsViewModel by viewModels()

    private val backupSelectCall = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
        this,
    )

    private val backupCreateCall = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) {
            val flags = pendingFullBackup
            val started = if (flags == null) {
                BackupService.start(requireContext(), uri)
            } else {
                BackupService.startFull(requireContext(), uri, flags[0], flags[1], flags[2])
            }
            pendingFullBackup = null
            if (!started) {
                Snackbar.make(
                    listView, R.string.operation_not_supported, Snackbar.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private var pendingFullBackup: BooleanArray? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pref_backups)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        bindPeriodicalBackupSummary()
        viewModel.onError.observeEvent(viewLifecycleOwner, SnackbarErrorObserver(listView, this))
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        return when (preference.key) {
            AppSettings.KEY_BACKUP -> {
                if (!backupCreateCall.tryLaunch(BackupUtils.generateFileName(preference.context))) {
                    Snackbar.make(
                        listView, R.string.operation_not_supported, Snackbar.LENGTH_SHORT,
                    ).show()
                }
                true
            }

            "backup_full" -> {
                showFullBackupOptions()
                true
            }

            AppSettings.KEY_RESTORE -> {
                if (!backupSelectCall.tryLaunch(arrayOf("*/*"))) {
                    Snackbar.make(
                        listView, R.string.operation_not_supported, Snackbar.LENGTH_SHORT,
                    ).show()
                }
                true
            }

            else -> super.onPreferenceTreeClick(preference)
        }
    }

    private fun showFullBackupOptions() {
        viewLifecycleOwner.lifecycleScope.launch {
            val sizes = runCatching { withContext(Dispatchers.IO) { viewModel.estimateFullBackupSizes() } }
                .getOrElse {
                    Snackbar.make(listView, R.string.error_occurred, Snackbar.LENGTH_LONG).show()
                    return@launch
                }
            val formatted = listOf(sizes.epub, sizes.manga, sizes.covers).map {
                android.text.format.Formatter.formatShortFileSize(requireContext(), it)
            }
            val selected = booleanArrayOf(true, true, true)
            val labels = listOf(
                "${getString(R.string.full_backup_epub)} · ${formatted[0]}",
                "${getString(R.string.full_backup_manga)} · ${formatted[1]}",
                "${getString(R.string.full_backup_covers)} · ${formatted[2]}",
            )
            fun estimate() = android.text.format.Formatter.formatShortFileSize(
                requireContext(), sizes.data + (if (selected[0]) sizes.epub else 0L) +
                    (if (selected[1]) sizes.manga else 0L) + (if (selected[2]) sizes.covers else 0L),
            )
            fun description() = buildString {
                append(getString(R.string.full_backup_metadata_required))
                append(" · ")
                append(android.text.format.Formatter.formatShortFileSize(requireContext(), sizes.data))
                append('\n')
                append(getString(R.string.full_backup_size_total, estimate()))
                if (sizes.externalContent > 0) {
                    append("\n\n")
                    append(getString(R.string.full_backup_external_content, sizes.externalContent))
                }
            }
            val content = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                val horizontalPadding = (24 * resources.displayMetrics.density).toInt()
                setPadding(horizontalPadding, 0, horizontalPadding, 0)
            }
            val summary = TextView(requireContext()).apply {
                text = description()
                setPadding(0, 0, 0, (8 * resources.displayMetrics.density).toInt())
            }
            content.addView(summary, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            labels.forEachIndexed { index, label ->
                content.addView(CheckBox(requireContext()).apply {
                    text = label
                    isChecked = selected[index]
                    setOnCheckedChangeListener { _, checked ->
                        selected[index] = checked
                        summary.text = description()
                    }
                }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val dialog = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.create_full_backup)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.create_full_backup) { _, _ ->
                    pendingFullBackup = selected.clone()
                    if (!backupCreateCall.tryLaunch(BackupUtils.generateFileName(requireContext()))) {
                        pendingFullBackup = null
                        Snackbar.make(listView, R.string.operation_not_supported, Snackbar.LENGTH_SHORT).show()
                    }
                }
                .create()
            dialog.show()
        }
    }

    override fun onActivityResult(result: Uri?) {
        if (result != null) {
            router.showBackupRestoreDialog(result)
        }
    }

    private fun bindPeriodicalBackupSummary() {
        val preference = findPreference<Preference>(AppSettings.KEY_BACKUP_PERIODICAL_ENABLED) ?: return
        val entries = resources.getStringArray(R.array.backup_frequency)
        val entryValues = resources.getStringArray(R.array.values_backup_frequency)
        viewModel.periodicalBackupFrequency.observe(viewLifecycleOwner) { freq ->
            preference.summary = if (freq == 0L) {
                getString(R.string.disabled)
            } else {
                val index = entryValues.indexOf(freq.toString())
                entries.getOrNull(index)
            }
        }
    }
}
