package com.deckvault.offline.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.deckvault.offline.R
import com.deckvault.offline.data.DeckRepository
import com.deckvault.offline.databinding.ActivityMainBinding
import com.deckvault.offline.databinding.DialogAddDeckBinding
import com.deckvault.offline.databinding.DialogOptimizeDeckBinding
import com.deckvault.offline.model.SavedDeck
import com.deckvault.offline.optimizer.CompressionPreset
import com.deckvault.offline.optimizer.DeckOptimizer
import com.deckvault.offline.service.DeckDownloadService
import com.deckvault.offline.service.DeckOptimizationService
import com.deckvault.offline.service.DownloadStateHolder
import com.deckvault.offline.service.DownloadUiState
import com.deckvault.offline.service.OptimizationStateHolder
import com.deckvault.offline.service.OptimizeUiState
import com.deckvault.offline.util.AppUpdateManager
import com.deckvault.offline.util.AppUpdatePrefs
import com.deckvault.offline.util.DebugLogger
import com.deckvault.offline.util.DeckShareHelper
import com.deckvault.offline.util.GitHubReleaseInfo
import com.deckvault.offline.util.ShortcutHelper
import com.deckvault.offline.util.UpdateCheckResult
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private sealed class FolderFilter {
        data object All : FolderFilter()
        data object Uncategorized : FolderFilter()
        data class Named(val name: String) : FolderFilter()
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var repo: DeckRepository
    private lateinit var adapter: DeckAdapter
    private var currentQueuedCount: Int = 0
    private var isOptimizingNow: Boolean = false
    private var currentFilter: FolderFilter = FolderFilter.All

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Service runs either way */ }

    private val importZipLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runImportDeck(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLogger.init(this)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySystemBarInsets()

        repo = DeckRepository(this)
        adapter = DeckAdapter(
            onOpen = { openDeck(it) },
            onPin = { ShortcutHelper.pinDeckShortcut(this, it) },
            onCategoryClick = { showMoveToFolderDialog(it) },
            onMore = { deck, anchor -> showDeckOptionsMenu(deck, anchor) }
        )

        binding.rvDecks.layoutManager = LinearLayoutManager(this)
        binding.rvDecks.adapter = adapter

        binding.fabAddDeck.setOnClickListener { showAddDeckDialog(prefillUrl = null) }
        binding.btnCancelDownload.setOnClickListener { handleCancelClick() }
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        binding.btnImport.setOnClickListener {
            importZipLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
        }
        binding.btnEditFolder.setOnClickListener {
            val active = currentFilter as? FolderFilter.Named ?: return@setOnClickListener
            showFolderActionsDialog(active.name)
        }

        requestNotificationPermissionIfNeeded()
        observeBackgroundStates()
        refreshList()
        handleIncomingShare(intent)
        maybeCheckUpdatesOnLaunch()
    }

    private fun maybeCheckUpdatesOnLaunch() {
        if (hasCheckedUpdateThisSession) return
        if (!AppUpdatePrefs.isCheckOnLaunchEnabled(this)) return
        hasCheckedUpdateThisSession = true

        val includePre = AppUpdatePrefs.isIncludePreReleases(this)
        lifecycleScope.launch {
            val result = AppUpdateManager.checkForUpdate(includePre)
            if (result is UpdateCheckResult.UpdateAvailable && !isFinishing && !isDestroyed) {
                showLaunchUpdateDialog(result.release)
            }
        }
    }

    private fun showLaunchUpdateDialog(release: GitHubReleaseInfo) {
        val sizeStr = if (release.apkExpectedSize > 0L) {
            " (${DeckRepository.formatBytes(release.apkExpectedSize)})"
        } else {
            ""
        }
        val betaBadge = if (release.isPreRelease) " [Beta]" else ""
        MaterialAlertDialogBuilder(this)
            .setTitle("SiteVault Update ${release.tagName}$betaBadge")
            .setMessage("A newer version$sizeStr is available on GitHub.\n\n${release.notes}")
            .setPositiveButton("Download in Browser") { _, _ ->
                AppUpdateManager.openReleaseDownloadInBrowser(this, release)
            }
            .setNeutralButton("Settings") { _, _ ->
                startActivity(Intent(this, SettingsActivity::class.java))
            }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun handleCancelClick() {
        if (isOptimizingNow) {
            DeckOptimizationService.cancel(this)
            return
        }
        if (currentQueuedCount <= 0) {
            DeckDownloadService.cancelAll(this)
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Download Queue ($currentQueuedCount waiting)")
            .setMessage("Do you want to skip only the current download, or cancel the entire queue?")
            .setPositiveButton("Skip Current") { _, _ ->
                DeckDownloadService.skipCurrent(this)
            }
            .setNegativeButton("Cancel All") { _, _ ->
                DeckDownloadService.cancelAll(this)
            }
            .setNeutralButton("Keep Going", null)
            .show()
    }

    private fun applySystemBarInsets() {
        val baseTop = (12 * resources.displayMetrics.density).toInt()
        val fabBaseMargin = (20 * resources.displayMetrics.density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootCoordinator) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.contentContainer.setPadding(
                bars.left,
                bars.top + baseTop,
                bars.right,
                bars.bottom
            )
            val lp = binding.fabAddDeck.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                lp.bottomMargin = fabBaseMargin + bars.bottom
                lp.marginEnd = fabBaseMargin + bars.right
                binding.fabAddDeck.layoutParams = lp
            }
            insets
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingShare(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshList()
    }

    private fun handleIncomingShare(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val urlRegex = Regex("""https?://\S+""")
            val extractedUrl = urlRegex.find(sharedText)?.value ?: sharedText.trim()
            showAddDeckDialog(prefillUrl = extractedUrl)
            intent.action = ""
        }
    }

    private fun observeBackgroundStates() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    DownloadStateHolder.state.collect { state ->
                        when (state) {
                            is DownloadUiState.Idle -> {
                                currentQueuedCount = 0
                                if (!isOptimizingNow) binding.cardProgress.visibility = View.GONE
                            }

                            is DownloadUiState.Running -> {
                                isOptimizingNow = false
                                currentQueuedCount = state.queuedCount
                                binding.cardProgress.visibility = View.VISIBLE
                                binding.btnCancelDownload.visibility = View.VISIBLE
                                binding.tvProgressTitle.text = if (state.queuedCount > 0) {
                                    "${state.title} (+${state.queuedCount} queued)"
                                } else {
                                    state.title
                                }
                                binding.tvProgressDetail.text = state.detail
                                if (state.totalDiscovered <= 1) {
                                    binding.progressBar.isIndeterminate = true
                                } else {
                                    binding.progressBar.isIndeterminate = false
                                    binding.progressBar.max = state.totalDiscovered
                                    binding.progressBar.progress = state.downloadedFiles
                                }
                            }

                            is DownloadUiState.Completed -> {
                                currentQueuedCount = 0
                                binding.cardProgress.visibility = View.GONE
                                refreshList()
                                Toast.makeText(
                                    this@MainActivity,
                                    "Saved \"${state.title}\" (${state.fileCount} files, ${state.sizeText})",
                                    Toast.LENGTH_LONG
                                ).show()
                                DownloadStateHolder.reset()
                            }

                            is DownloadUiState.Failed -> {
                                currentQueuedCount = 0
                                binding.cardProgress.visibility = View.GONE
                                Toast.makeText(this@MainActivity, state.message, Toast.LENGTH_LONG).show()
                                DownloadStateHolder.reset()
                            }
                        }
                    }
                }

                launch {
                    DownloadStateHolder.notice.collect { notice ->
                        if (notice != null) {
                            refreshList()
                            Toast.makeText(this@MainActivity, notice.message, Toast.LENGTH_SHORT).show()
                            DownloadStateHolder.clearNotice()
                        }
                    }
                }

                launch {
                    OptimizationStateHolder.state.collect { state ->
                        when (state) {
                            is OptimizeUiState.Idle -> {
                                isOptimizingNow = false
                                if (DownloadStateHolder.state.value is DownloadUiState.Idle) {
                                    binding.cardProgress.visibility = View.GONE
                                }
                            }

                            is OptimizeUiState.Running -> {
                                isOptimizingNow = true
                                binding.cardProgress.visibility = View.VISIBLE
                                binding.btnCancelDownload.visibility = View.VISIBLE
                                binding.tvProgressTitle.text = if (state.queuedCount > 0) {
                                    "${state.title} (+${state.queuedCount} queued)"
                                } else {
                                    state.title
                                }
                                binding.tvProgressDetail.text = state.detail
                                if (state.max <= 1) {
                                    binding.progressBar.isIndeterminate = true
                                } else {
                                    binding.progressBar.isIndeterminate = false
                                    binding.progressBar.max = state.max
                                    binding.progressBar.progress = state.progress
                                }
                            }

                            is OptimizeUiState.Completed -> {
                                isOptimizingNow = false
                                binding.cardProgress.visibility = View.GONE
                                refreshList()
                                Toast.makeText(this@MainActivity, state.summary, Toast.LENGTH_LONG).show()
                                OptimizationStateHolder.reset()
                            }

                            is OptimizeUiState.Failed -> {
                                isOptimizingNow = false
                                binding.cardProgress.visibility = View.GONE
                                Toast.makeText(this@MainActivity, state.message, Toast.LENGTH_LONG).show()
                                OptimizationStateHolder.reset()
                            }
                        }
                    }
                }

                launch {
                    OptimizationStateHolder.notice.collect { notice ->
                        if (notice != null) {
                            refreshList()
                            Toast.makeText(this@MainActivity, notice.message, Toast.LENGTH_SHORT).show()
                            OptimizationStateHolder.clearNotice()
                        }
                    }
                }
            }
        }
    }

    private fun refreshList() {
        val allDecks = repo.getAllDecks()
        val folders = repo.getFolders()

        val activeFilter = currentFilter
        if (activeFilter is FolderFilter.Named) {
            val matched = folders.firstOrNull { it.equals(activeFilter.name, ignoreCase = true) }
            currentFilter = if (matched != null) FolderFilter.Named(matched) else FolderFilter.All
        }

        refreshFolderChips(allDecks, folders)

        val filtered = when (val f = currentFilter) {
            is FolderFilter.All -> allDecks
            is FolderFilter.Uncategorized -> allDecks.filter { it.category.isBlank() }
            is FolderFilter.Named -> allDecks.filter { it.category.equals(f.name, ignoreCase = true) }
        }
        adapter.submitList(filtered)

        binding.btnEditFolder.visibility = if (currentFilter is FolderFilter.Named) View.VISIBLE else View.GONE

        if (allDecks.isEmpty()) {
            binding.layoutEmpty.visibility = View.VISIBLE
            binding.tvEmptyTitle.text = getString(R.string.empty_title)
            binding.tvEmptySubtitle.text = getString(R.string.empty_subtitle)
        } else if (filtered.isEmpty()) {
            binding.layoutEmpty.visibility = View.VISIBLE
            binding.tvEmptyTitle.text = "No sites in this folder"
            binding.tvEmptySubtitle.text =
                "Move a saved site here or clone a new website directly into this folder."
        } else {
            binding.layoutEmpty.visibility = View.GONE
        }

        val totalBytes = allDecks.sumOf { it.totalBytes }
        val filteredBytes = filtered.sumOf { it.totalBytes }
        binding.tvStorageSummary.text = when (val f = currentFilter) {
            is FolderFilter.All -> {
                if (allDecks.isEmpty()) {
                    getString(R.string.subtitle_tagline)
                } else {
                    "${allDecks.size} offline site(s) • ${DeckRepository.formatBytes(totalBytes)} total"
                }
            }

            is FolderFilter.Uncategorized -> {
                "${filtered.size} Uncategorized • ${DeckRepository.formatBytes(filteredBytes)} (${DeckRepository.formatBytes(totalBytes)} total)"
            }

            is FolderFilter.Named -> {
                "${filtered.size} in ${f.name} • ${DeckRepository.formatBytes(filteredBytes)} (${DeckRepository.formatBytes(totalBytes)} total)"
            }
        }
    }

    private fun refreshFolderChips(allDecks: List<SavedDeck>, folders: List<String>) {
        val group = binding.chipGroupFolders
        group.removeAllViews()
        val inflater = LayoutInflater.from(this)

        fun addChip(label: String, isChecked: Boolean, isCheckable: Boolean): Chip {
            val chip = inflater.inflate(R.layout.item_folder_chip, group, false) as Chip
            chip.text = label
            chip.isCheckable = isCheckable
            chip.isChecked = isCheckable && isChecked
            group.addView(chip)
            return chip
        }

        val allChip = addChip(
            label = "${getString(R.string.folder_all)} (${allDecks.size})",
            isChecked = currentFilter is FolderFilter.All,
            isCheckable = true
        )
        allChip.setOnClickListener {
            currentFilter = FolderFilter.All
            refreshList()
        }

        folders.forEach { folder ->
            val count = allDecks.count { it.category.equals(folder, ignoreCase = true) }
            val chip = addChip(
                label = "$folder ($count)",
                isChecked = (currentFilter as? FolderFilter.Named)?.name.equals(folder, ignoreCase = true),
                isCheckable = true
            )
            chip.setOnClickListener {
                currentFilter = FolderFilter.Named(folder)
                refreshList()
            }
            chip.setOnLongClickListener {
                showFolderActionsDialog(folder)
                true
            }
        }

        if (folders.isNotEmpty()) {
            val uncatCount = allDecks.count { it.category.isBlank() }
            val uncatChip = addChip(
                label = "${getString(R.string.folder_uncategorized)} ($uncatCount)",
                isChecked = currentFilter is FolderFilter.Uncategorized,
                isCheckable = true
            )
            uncatChip.setOnClickListener {
                currentFilter = FolderFilter.Uncategorized
                refreshList()
            }
        }

        val addFolderChip = addChip(
            label = getString(R.string.folder_add),
            isChecked = false,
            isCheckable = false
        )
        addFolderChip.setOnClickListener {
            showCreateFolderDialog { created ->
                currentFilter = FolderFilter.Named(created)
                refreshList()
            }
        }
    }

    private fun showCreateFolderDialog(onCreated: (String) -> Unit) {
        val container = FrameLayout(this)
        val padH = (24 * resources.displayMetrics.density).toInt()
        val padV = (12 * resources.displayMetrics.density).toInt()
        container.setPadding(padH, padV, padH, padV)

        val input = EditText(this).apply {
            hint = "Folder name (e.g. Work Decks, Flash Games)"
            setSingleLine(true)
        }
        container.addView(input)

        MaterialAlertDialogBuilder(this)
            .setTitle("New Folder")
            .setView(container)
            .setPositiveButton("Create") { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (DeckRepository.isReservedFolderName(raw)) {
                    Toast.makeText(this, "Please choose a different folder name.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val created = repo.addFolder(raw)
                if (created != null) {
                    refreshList()
                    onCreated(created)
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showFolderActionsDialog(folderName: String) {
        val options = arrayOf("Rename Folder", "Delete Folder (keep sites)")
        MaterialAlertDialogBuilder(this)
            .setTitle("Folder: $folderName")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showRenameFolderDialog(folderName)
                    1 -> confirmDeleteFolder(folderName)
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showRenameFolderDialog(oldName: String) {
        val container = FrameLayout(this)
        val padH = (24 * resources.displayMetrics.density).toInt()
        val padV = (12 * resources.displayMetrics.density).toInt()
        container.setPadding(padH, padV, padH, padV)

        val input = EditText(this).apply {
            setText(oldName)
            setSelection(oldName.length)
            hint = getString(R.string.hint_folder)
            setSingleLine(true)
        }
        container.addView(input)

        MaterialAlertDialogBuilder(this)
            .setTitle("Rename Folder")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val newName = input.text?.toString()?.trim().orEmpty()
                if (repo.renameFolder(oldName, newName)) {
                    if ((currentFilter as? FolderFilter.Named)?.name.equals(oldName, ignoreCase = true)) {
                        currentFilter = FolderFilter.Named(newName)
                    }
                    refreshList()
                } else {
                    Toast.makeText(this, "Name is reserved or already exists.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun confirmDeleteFolder(folderName: String) {
        val count = repo.getAllDecks().count { it.category.equals(folderName, ignoreCase = true) }
        val detail = if (count > 0) {
            "$count saved site(s) will be moved to Uncategorized. No downloaded files will be deleted."
        } else {
            "This empty folder will be removed."
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete folder \"$folderName\"?")
            .setMessage(detail)
            .setPositiveButton(R.string.btn_delete) { _, _ ->
                repo.deleteFolder(folderName)
                if ((currentFilter as? FolderFilter.Named)?.name.equals(folderName, ignoreCase = true)) {
                    currentFilter = FolderFilter.All
                }
                refreshList()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showMoveToFolderDialog(deck: SavedDeck) {
        val folders = repo.getFolders()
        val uncatLabel = getString(R.string.folder_uncategorized)
        val labels = (listOf(uncatLabel) + folders).toTypedArray()
        val checkedIdx = if (deck.category.isBlank()) {
            0
        } else {
            val found = folders.indexOfFirst { it.equals(deck.category, ignoreCase = true) }
            if (found >= 0) found + 1 else 0
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Move \"${deck.title}\" to Folder")
            .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                val targetCategory = if (which == 0) "" else folders[which - 1]
                repo.setDeckCategory(deck.id, targetCategory)
                refreshList()
                val label = targetCategory.ifBlank { uncatLabel }
                Toast.makeText(this, "Moved to $label", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNeutralButton("+ New Folder") { _, _ ->
                showCreateFolderDialog { created ->
                    repo.setDeckCategory(deck.id, created)
                    refreshList()
                    Toast.makeText(this, "Moved to $created", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showAddDeckDialog(prefillUrl: String?) {
        val dialogBinding = DialogAddDeckBinding.inflate(LayoutInflater.from(this))
        if (!prefillUrl.isNullOrBlank()) {
            dialogBinding.etUrl.setText(prefillUrl)
        }

        val uncatLabel = getString(R.string.folder_uncategorized)
        val newFolderOption = "+ New Folder…"
        var selectedCategory = (currentFilter as? FolderFilter.Named)?.name.orEmpty()
        var currentOptions: List<String> = emptyList()

        fun populateFolderDropdown() {
            currentOptions = listOf(uncatLabel) + repo.getFolders() + newFolderOption
            val dropdownAdapter = ArrayAdapter(
                this,
                android.R.layout.simple_dropdown_item_1line,
                currentOptions
            )
            dialogBinding.actvFolder.setAdapter(dropdownAdapter)
            dialogBinding.actvFolder.setText(
                selectedCategory.ifBlank { uncatLabel },
                false
            )
        }

        populateFolderDropdown()
        dialogBinding.actvFolder.setOnItemClickListener { _, _, position, _ ->
            when {
                position == 0 -> {
                    selectedCategory = ""
                }

                position == currentOptions.lastIndex -> {
                    dialogBinding.actvFolder.setText(
                        selectedCategory.ifBlank { uncatLabel },
                        false
                    )
                    showCreateFolderDialog { created ->
                        selectedCategory = created
                        populateFolderDropdown()
                    }
                }

                else -> {
                    selectedCategory = currentOptions[position]
                }
            }
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_add_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.btn_save_offline) { _, _ ->
                val url = dialogBinding.etUrl.text?.toString()?.trim().orEmpty()
                val name = dialogBinding.etName.text?.toString()?.trim()
                val includeExt = dialogBinding.switchExternalMedia.isChecked

                if (url.isBlank()) {
                    Toast.makeText(this, "Please enter a valid URL.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                DeckDownloadService.start(
                    context = this,
                    url = url,
                    title = name,
                    includeExternal = includeExt,
                    category = selectedCategory
                )
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showDeckOptionsMenu(deck: SavedDeck, anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, getString(R.string.btn_storage_info))
        popup.menu.add(0, 2, 1, getString(R.string.btn_optimize))
        popup.menu.add(0, 3, 2, getString(R.string.btn_share))
        popup.menu.add(0, 7, 3, getString(R.string.btn_move_folder))
        popup.menu.add(0, 4, 4, getString(R.string.btn_rename))
        popup.menu.add(0, 5, 5, getString(R.string.btn_update))
        popup.menu.add(0, 6, 6, getString(R.string.btn_delete))

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showStorageBreakdown(deck)
                2 -> showOptimizeDialog(deck)
                3 -> shareDeckViaQuickShare(deck)
                7 -> showMoveToFolderDialog(deck)
                4 -> showRenameDialog(deck)
                5 -> confirmResync(deck)
                6 -> confirmDelete(deck)
            }
            true
        }
        popup.show()
    }

    private fun showStorageBreakdown(deck: SavedDeck) {
        Toast.makeText(this, "Scanning \"${deck.title}\"...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val stats = withContext(Dispatchers.IO) {
                DeckOptimizer.analyzeDeckStorage(repo.getDeckDir(deck.id))
            }
            if (isFinishing || isDestroyed) return@launch

            fun pct(part: Long): Int =
                if (stats.totalBytes > 0L) ((part * 100L) / stats.totalBytes).toInt() else 0

            val preset = CompressionPreset.fromId(deck.optimizationPreset)
            val msg = buildString {
                append("Total: ${DeckRepository.formatBytes(stats.totalBytes)} (${stats.totalFiles} files)\n")
                append("Status: ${preset.label}\n")
                if (deck.category.isNotBlank()) {
                    append("Folder: ${deck.category}\n")
                }
                if (deck.originalBytes > stats.totalBytes && deck.originalBytes > 0L) {
                    val saved = deck.originalBytes - stats.totalBytes
                    val savedPct = ((saved * 100L) / deck.originalBytes).toInt()
                    append("Original size: ${DeckRepository.formatBytes(deck.originalBytes)} (Saved $savedPct%)\n")
                }
                append("\n")
                append("• Videos: ${DeckRepository.formatBytes(stats.videos.bytes)} (${stats.videos.fileCount} files, ${pct(stats.videos.bytes)}%)\n")
                append("• Images: ${DeckRepository.formatBytes(stats.images.bytes)} (${stats.images.fileCount} files, ${pct(stats.images.bytes)}%)\n")
                append("• PDFs: ${DeckRepository.formatBytes(stats.pdfs.bytes)} (${stats.pdfs.fileCount} files, ${pct(stats.pdfs.bytes)}%)\n")
                append("• Code/SVG: ${DeckRepository.formatBytes(stats.textCode.bytes)} (${stats.textCode.fileCount} files, ${pct(stats.textCode.bytes)}%)\n")
                append("• Other: ${DeckRepository.formatBytes(stats.other.bytes)} (${stats.other.fileCount} files, ${pct(stats.other.bytes)}%)\n")
                if (stats.webpOptimizedCount > 0 || stats.gzipOptimizedCount > 0) {
                    append("\nOptimized files: ${stats.webpOptimizedCount} WebP images, ${stats.gzipOptimizedCount} GZIP code/SVG")
                }
            }

            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("Storage Breakdown")
                .setMessage(msg)
                .setPositiveButton("Optimize / Compress…") { _, _ ->
                    showOptimizeDialog(deck)
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    private fun showOptimizeDialog(deck: SavedDeck) {
        val dlgBinding = DialogOptimizeDeckBinding.inflate(LayoutInflater.from(this))
        dlgBinding.tvOptimizeSummary.text =
            "\"${deck.title}\" is currently ${DeckRepository.formatBytes(deck.totalBytes)} (${deck.fileCount} files)."

        MaterialAlertDialogBuilder(this)
            .setTitle("Optimize Offline Site")
            .setView(dlgBinding.root)
            .setPositiveButton("Start Optimization") { _, _ ->
                val preset = when (dlgBinding.rgPreset.checkedRadioButtonId) {
                    R.id.rb_compact -> CompressionPreset.COMPACT
                    R.id.rb_lossless -> CompressionPreset.LOSSLESS
                    else -> CompressionPreset.BALANCED
                }
                val keepCopy = dlgBinding.switchKeepCopy.isChecked
                DeckOptimizationService.start(
                    context = this,
                    deckIds = listOf(deck.id),
                    preset = preset,
                    createCopy = keepCopy
                )
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun shareDeckViaQuickShare(deck: SavedDeck) {
        binding.cardProgress.visibility = View.VISIBLE
        binding.btnCancelDownload.visibility = View.GONE
        binding.tvProgressTitle.text = "Packaging \"${deck.title}\"..."
        binding.tvProgressDetail.text = "Preparing bundle for Quick Share..."
        binding.progressBar.isIndeterminate = false
        binding.progressBar.max = deck.fileCount.coerceAtLeast(1)
        binding.progressBar.progress = 0

        lifecycleScope.launch {
            try {
                val zipFile = withContext(Dispatchers.IO) {
                    DeckShareHelper.exportDeckToZip(this@MainActivity, repo, deck) { done, total ->
                        runOnUiThread {
                            binding.progressBar.max = total
                            binding.progressBar.progress = done
                            binding.tvProgressDetail.text = "Packing $done / $total files..."
                        }
                    }
                }
                binding.cardProgress.visibility = View.GONE

                val uri = FileProvider.getUriForFile(
                    this@MainActivity,
                    "com.deckvault.offline.fileprovider",
                    zipFile
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, deck.title)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(shareIntent, "Share \"${deck.title}\" via Quick Share"))
            } catch (e: Exception) {
                binding.cardProgress.visibility = View.GONE
                DebugLogger.error("Share", "Failed to package site", e)
                Toast.makeText(this@MainActivity, "Share failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun runImportDeck(uri: Uri) {
        val defaultCategory = (currentFilter as? FolderFilter.Named)?.name.orEmpty()
        binding.cardProgress.visibility = View.VISIBLE
        binding.btnCancelDownload.visibility = View.GONE
        binding.tvProgressTitle.text = "Importing Offline Site..."
        binding.tvProgressDetail.text = "Extracting files..."
        binding.progressBar.isIndeterminate = true

        lifecycleScope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    DeckShareHelper.importDeckFromUri(
                        context = this@MainActivity,
                        repo = repo,
                        uri = uri,
                        defaultCategory = defaultCategory
                    ) { count ->
                        runOnUiThread {
                            binding.tvProgressDetail.text = "Extracted $count files..."
                        }
                    }
                }
                binding.cardProgress.visibility = View.GONE
                refreshList()
                Toast.makeText(
                    this@MainActivity,
                    "Imported \"${imported.title}\" (${imported.fileCount} files)",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                binding.cardProgress.visibility = View.GONE
                Toast.makeText(this@MainActivity, "Import failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showRenameDialog(deck: SavedDeck) {
        val container = FrameLayout(this)
        val padH = (24 * resources.displayMetrics.density).toInt()
        val padV = (12 * resources.displayMetrics.density).toInt()
        container.setPadding(padH, padV, padH, padV)

        val input = EditText(this).apply {
            setText(deck.title)
            setSelection(deck.title.length)
            hint = getString(R.string.hint_name)
        }
        container.addView(input)

        MaterialAlertDialogBuilder(this)
            .setTitle("Rename Site")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val newName = input.text?.toString()?.trim().orEmpty()
                if (newName.isNotEmpty()) {
                    repo.renameDeck(deck.id, newName)
                    refreshList()
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun openDeck(deck: SavedDeck) {
        val intent = Intent(this, DeckViewerActivity::class.java).apply {
            putExtra(DeckViewerActivity.EXTRA_DECK_ID, deck.id)
        }
        startActivity(intent)
    }

    private fun confirmResync(deck: SavedDeck) {
        if (deck.sourceUrl.startsWith("local://")) {
            Toast.makeText(this, "Imported sites have no remote URL to re-sync.", Toast.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Re-sync \"${deck.title}\"?")
            .setMessage("This will re-download the latest version from the server. Your existing offline copy stays safe if the download fails.")
            .setPositiveButton("Re-sync") { _, _ ->
                DeckDownloadService.start(
                    context = this,
                    url = deck.sourceUrl,
                    title = deck.title,
                    includeExternal = deck.includeExternalMedia,
                    existingDeckId = deck.id,
                    category = deck.category
                )
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun confirmDelete(deck: SavedDeck) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete \"${deck.title}\"?")
            .setMessage("This frees ${DeckRepository.formatBytes(deck.totalBytes)} of offline storage.")
            .setPositiveButton(R.string.btn_delete) { _, _ ->
                repo.deleteDeck(deck.id)
                refreshList()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    companion object {
        private var hasCheckedUpdateThisSession = false
    }
}
