package code.name.monkey.retromusic.streaming.downloads

import android.Manifest
import android.app.Dialog
import android.content.ContentUris
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.fragment.app.FragmentManager
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.delay
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.findNavController
import androidx.navigation.navOptions
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import androidx.work.WorkInfo
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.activities.MainActivity
import code.name.monkey.retromusic.databinding.ItemStreamingDownloadBinding
import code.name.monkey.retromusic.databinding.SheetStreamingDownloadsBinding
import code.name.monkey.retromusic.fragments.streaming.StreamingPlayerSheet
import code.name.monkey.retromusic.helper.MusicPlayerRemote
import code.name.monkey.retromusic.repository.SongRepository
import code.name.monkey.retromusic.streaming.StreamingSessionViewModel
import code.name.monkey.retromusic.streaming.StreamingPlaybackService
import code.name.monkey.retromusic.util.StreamingTypography
import code.name.monkey.retromusic.util.theme.LiquidGlass
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel

/** MediaStore videos and scheduled downloads share the app's background-capable player. */
class StreamingDownloadsSheet : BottomSheetDialogFragment() {
    private val downloads: StreamingDownloadsRepository by inject()
    private val songs: SongRepository by inject()
    private val session: StreamingSessionViewModel by activityViewModel()
    private var _binding: SheetStreamingDownloadsBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: DownloadAdapter
    private var infos = emptyList<WorkInfo>()
    private var records = emptyList<StreamingDownloadRecord>()
    private var loadedStates = emptyMap<java.util.UUID, WorkInfo.State>()
    private var loadJob: Job? = null
    private var local = false
    private var allRows = emptyList<Row>()
    private var filterJob: Job? = null
    private var downloadQuery = ""
    private var videoQuery = ""
    private var selectedType = R.id.allFiles
    private var cancellation: androidx.appcompat.app.AlertDialog? = null
    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { loadVideos() }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog = BottomSheetDialog(requireContext(), theme).apply {
        setOnShowListener {
            findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.updateLayoutParams {
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
            behavior.skipCollapsed = true
            behavior.isDraggable = false
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.let { window ->
            val surface = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSurface)
            @Suppress("DEPRECATION")
            window.navigationBarColor = surface
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
            WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars =
                ColorUtils.calculateLuminance(surface) > 0.5
        }
        LiquidGlass.configureDialog(dialog?.window)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetStreamingDownloadsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        local = savedInstanceState?.getBoolean(STATE_LOCAL) ?: local
        downloadQuery = savedInstanceState?.getString("downloadQuery").orEmpty()
        videoQuery = savedInstanceState?.getString("videoQuery").orEmpty()
        selectedType = savedInstanceState?.getInt("downloadType", R.id.allFiles) ?: R.id.allFiles
        LiquidGlass.applyContent(view)
        // Keep the sheet's material behind gesture navigation while allowing the last
        // row to scroll above it. Insets belong to scroll content, not an empty footer.
        val listBottomPadding = binding.list.paddingBottom
        val emptyBottomPadding = binding.emptyState.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(view) { root, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout())
            val gestures = insets.getInsets(WindowInsetsCompat.Type.systemGestures())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottomInset = maxOf(safe.bottom, gestures.bottom, keyboard.bottom)
            root.updatePadding(left = safe.left, right = safe.right, bottom = 0)
            binding.list.updatePadding(bottom = listBottomPadding + bottomInset)
            binding.emptyState.updatePadding(bottom = emptyBottomPadding + bottomInset)
            insets
        }
        view.doOnAttach { ViewCompat.requestApplyInsets(it) }
        binding.toolbar.setNavigationOnClickListener { dismiss() }
        binding.toolbar.menu.add(R.string.streaming_download_refresh).apply {
            setIcon(R.drawable.ic_refresh)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            setOnMenuItemClickListener { if (local) loadVideos() else loadDownloads(force = true); true }
        }
        val accessItem = binding.toolbar.menu.add(R.string.streaming_local_videos_manage_access).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            isVisible = local
            setOnMenuItemClickListener { requestVideoAccess(); true }
        }
        binding.tabs.addTab(binding.tabs.newTab().setText(R.string.streaming_downloads_tab))
        binding.tabs.addTab(binding.tabs.newTab().setText(R.string.streaming_local_videos_tab))
        binding.tabs.getTabAt(if (local) 1 else 0)?.select()
        binding.types.check(selectedType)
        binding.types.setOnCheckedStateChangeListener { _, selected ->
            if (selected.isNotEmpty()) {
                selectedType = selected.first()
                if (!local) filterRows(resetPosition = true)
            }
        }
        updateSearch()
        binding.query.doAfterTextChanged {
            if (local) videoQuery = it.toString() else downloadQuery = it.toString()
            filterRows(resetPosition = true, typing = true)
        }
        binding.reset.setOnClickListener {
            binding.query.text?.clear()
            if (!local) binding.types.check(R.id.allFiles)
        }
        binding.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                filterJob?.cancel()
                allRows = emptyList()
                local = tab.position == 1
                updateSearch()
                binding.list.scrollToPosition(0)
                accessItem.isVisible = local
                if (local) loadVideos() else loadDownloads(force = true)
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = Unit
        })
        binding.allowAccess.setOnClickListener { requestVideoAccess() }
        adapter = DownloadAdapter(::act)
        binding.list.layoutManager = LinearLayoutManager(requireContext())
        binding.list.adapter = adapter
        // Progress should move smoothly without fading artwork/text on every update.
        (binding.list.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        downloads.work.observe(viewLifecycleOwner) { work ->
            infos = work.orEmpty()
            if (!local) loadDownloads()
        }
        if (local) loadVideos() else loadDownloads(force = true)
    }

    private fun updateSearch() {
        binding.query.setHint(if (local) R.string.videos_find else R.string.downloads_find)
        binding.query.setText(if (local) videoQuery else downloadQuery)
        binding.filterScroll.isVisible = !local
    }

    private fun loadDownloads(force: Boolean = false) {
        if (_binding == null || local) return
        binding.allowAccess.isVisible = false
        val states = infos.associate { it.id to it.state }
        if (!force && states == loadedStates && records.isNotEmpty()) { renderDownloads(); return }
        loadJob?.cancel()
        if (force || records.isEmpty()) showLoading()
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                records = withContext(Dispatchers.IO) {
                    downloads.records().sortedWith(compareBy<StreamingDownloadRecord> {
                        states[it.workId]?.isFinished != false
                    }.thenByDescending { it.createdAt })
                }
                loadedStates = states
                if (!local && _binding != null) renderDownloads()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (!local && _binding != null) {
                    if (records.isEmpty()) render(emptyList(), R.string.streaming_downloads_load_failed)
                    else { renderDownloads(); message(R.string.streaming_downloads_load_failed) }
                }
            }
        }
    }

    private fun renderDownloads() {
        val byId = infos.associateBy { it.id }
        val rows = records.map { record ->
            val info = byId[record.workId]
            val active = record.uri == null && !record.cancelled && info?.state?.isFinished == false
            val percent = info?.progress?.getInt(StreamingDownloadsRepository.KEY_PERCENT, -1) ?: -1
            val status = when {
                record.uri != null -> getString(R.string.streaming_download_saved)
                record.cancelled || info?.state == WorkInfo.State.CANCELLED -> getString(R.string.streaming_download_cancelled)
                info?.state == WorkInfo.State.RUNNING -> {
                    val stage = getString(StreamingDownloadWorker.stageString(info.progress.getString(StreamingDownloadsRepository.KEY_STAGE)))
                    val status = if (percent >= 0) getString(R.string.streaming_download_progress, stage, percent) else stage
                    val bytes = info.progress.getLong(StreamingDownloadsRepository.KEY_BYTES, 0)
                    val total = info.progress.getLong(StreamingDownloadsRepository.KEY_TOTAL_BYTES, -1)
                    val speed = info.progress.getLong(StreamingDownloadsRepository.KEY_BYTES_PER_SECOND, 0)
                    val size = if (bytes > 0) if (total > 0) getString(R.string.streaming_download_transferred,
                        Formatter.formatShortFileSize(requireContext(), bytes), Formatter.formatShortFileSize(requireContext(), total))
                        else Formatter.formatShortFileSize(requireContext(), bytes) else null
                    val rate = speed.takeIf { it > 0 }?.let { getString(R.string.streaming_download_rate,
                        Formatter.formatShortFileSize(requireContext(), it)) }
                    listOfNotNull(status, listOfNotNull(size, rate).joinToString(" · ").takeIf { it.isNotEmpty() }).joinToString("\n")
                }
                active && info.runAttemptCount > 0 -> getString(R.string.streaming_download_resuming)
                active -> getString(if (record.wifiOnly) R.string.streaming_download_waiting_wifi else R.string.streaming_download_waiting)
                else -> getString(errorString(info?.outputData?.getString(StreamingDownloadsRepository.KEY_ERROR)))
            }
            Row(record.workId.toString(), record.track.title,
                listOf(record.track.artist, StreamingDownloadDialogs.label(requireContext(), record.choice)
                    .replace(' ', '\u00a0')).filter { it.isNotBlank() }.joinToString(" · "),
                status, record.artworkUri ?: record.track.thumbnailUrl, percent, active, record = record)
        }
        render(rows, R.string.streaming_downloads_empty)
    }

    private fun loadVideos() {
        if (_binding == null || !local) return
        loadJob?.cancel()
        if (!hasVideoAccess()) {
            render(emptyList(), R.string.streaming_local_videos_permission)
            binding.allowAccess.isVisible = true
            return
        }
        binding.allowAccess.isVisible = false
        showLoading()
        loadJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val rows = withContext(Dispatchers.IO) {
                    downloads.localVideos().map { video ->
                        Row(video.uri, video.title, duration(video.durationMs), "",
                            video.uri, -1, false, video = video)
                    }
                }
                if (local && _binding != null) render(rows, R.string.streaming_local_videos_empty)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: SecurityException) {
                if (_binding != null && local) { render(emptyList(), R.string.streaming_local_videos_permission); binding.allowAccess.isVisible = true }
            } catch (_: Exception) {
                if (_binding != null && local) render(emptyList(), R.string.streaming_local_videos_load_failed)
            }
        }
    }

    private fun hasVideoAccess(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(requireContext(), permission) == PackageManager.PERMISSION_GRANTED ||
            (Build.VERSION.SDK_INT >= 34 && ContextCompat.checkSelfPermission(requireContext(),
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED)
    }

    private fun requestVideoAccess() {
        permission.launch(if (Build.VERSION.SDK_INT >= 34) arrayOf(Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        else arrayOf(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE))
    }

    private fun render(rows: List<Row>, empty: Int) {
        binding.loading.isVisible = false
        binding.filters.isVisible = rows.isNotEmpty()
        binding.emptyIcon.setImageResource(if (local) R.drawable.ic_play_circle else R.drawable.ic_retro_yt_download)
        binding.emptyTitle.setText(if (local) R.string.videos_empty_title else R.string.downloads_empty_title)
        allRows = rows
        if (rows.isEmpty()) {
            filterJob?.cancel()
            binding.empty.setText(empty)
            binding.emptyState.isVisible = true
            binding.reset.isVisible = false
            binding.list.isVisible = false
            adapter.submitList(emptyList())
        } else {
            if (!local) {
                val active = rows.count { it.active }
                binding.inProgress.isVisible = active > 0 || selectedType == R.id.inProgress
                binding.inProgress.text = getString(R.string.downloads_active, active)
                binding.problems.isVisible = rows.any { it.needsAttention } || selectedType == R.id.problems
            }
            filterRows()
        }
    }

    private fun filterRows(resetPosition: Boolean = false, typing: Boolean = false) {
        val rows = allRows
        if (rows.isEmpty()) return
        val term = (if (local) videoQuery else downloadQuery).trim()
        val type = if (local) R.id.allFiles else selectedType
        filterJob?.cancel()
        filterJob = viewLifecycleOwner.lifecycleScope.launch {
            if (typing) delay(120)
            val result = withContext(Dispatchers.Default) {
                if (term.isEmpty() && type == R.id.allFiles) rows
                else rows.filter { it.matches(type, term) }
            }
            binding.resultsCount.text = getString(R.string.downloads_counts, result.size, rows.size)
            binding.empty.setText(R.string.downloads_no_match)
            binding.reset.isVisible = result.isEmpty()
            binding.emptyState.isVisible = result.isEmpty()
            binding.list.isVisible = result.isNotEmpty()
            adapter.submitList(result) {
                if (resetPosition && _binding != null) binding.list.scrollToPosition(0)
            }
        }
    }

    private fun showLoading() {
        filterJob?.cancel()
        allRows = emptyList()
        binding.filters.isVisible = false
        binding.loading.isVisible = true
        binding.emptyState.isVisible = false
        binding.list.isVisible = false
    }

    private fun act(row: Row) {
        if (!row.active) {
            performAction(row)
            return
        }
        cancellation?.dismiss()
        cancellation = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.downloads_cancel_title).setMessage(row.title)
            .setNegativeButton(R.string.downloads_continue, null)
            .setPositiveButton(R.string.streaming_download_cancel) { _, _ ->
                allRows.firstOrNull { it.id == row.id && it.active }?.let(::performAction)
            }.show()
    }

    private fun performAction(row: Row) {
        row.video?.let { video ->
            viewLifecycleOwner.lifecycleScope.launch {
                val own = try {
                    downloads.records().firstOrNull { it.uri == video.uri && it.choice.isVideo && it.finished }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null }
                session.playLocalVideo(Uri.parse(video.uri), video.title, own?.track?.artist.orEmpty(), video.durationMs,
                    own?.artworkUri?.let(Uri::parse), own?.track?.id, own?.track?.thumbnailUrl)
                dismiss()
                StreamingPlayerSheet.show(parentFragmentManager, openVideo = true)
            }
            return
        }
        val record = row.record ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                when {
                    row.active -> { downloads.cancel(record.workId); loadDownloads(force = true) }
                    record.uri != null -> {
                        val uri = Uri.parse(record.uri)
                        val exists = withContext(Dispatchers.IO) {
                            runCatching { requireContext().contentResolver.openFileDescriptor(uri, "r")?.use { true } == true }.getOrDefault(false)
                        }
                        if (!exists) {
                            _binding?.let { Snackbar.make(it.root, R.string.streaming_download_missing_file, Snackbar.LENGTH_LONG)
                                .setAction(R.string.streaming_download_retry) {
                                    viewLifecycleOwner.lifecycleScope.launch {
                                        try { downloads.retry(record); loadDownloads(force = true) }
                                        catch (cancelled: CancellationException) { throw cancelled }
                                        catch (_: Exception) { message(R.string.streaming_download_failed) }
                                    }
                                }.show() }
                            return@launch
                        }
                        if (record.choice.isVideo) {
                            session.playLocalVideo(uri, record.track.title, record.track.artist, record.track.durationMs,
                                record.artworkUri?.let(Uri::parse), record.track.id, record.track.thumbnailUrl)
                            dismiss()
                            StreamingPlayerSheet.show(parentFragmentManager, openVideo = true)
                        } else {
                            val song = withContext(Dispatchers.IO) { songs.songForPlayback(ContentUris.parseId(uri)) }
                            if (song.id < 0) message(R.string.streaming_download_missing_file)
                            else {
                                val mainActivity = activity as? MainActivity ?: return@launch
                                if (parentFragmentManager.isStateSaved || mainActivity.supportFragmentManager.isStateSaved)
                                    return@launch
                                // Show the selected local file and its controls immediately, even
                                // while its decoder prepares and the retained online queue is paused.
                                StreamingPlaybackService.pauseForLocalPlayback(mainActivity)
                                MusicPlayerRemote.openQueue(listOf(song), 0, true)
                                listOf(parentFragmentManager, mainActivity.supportFragmentManager).distinct().forEach { manager ->
                                    (manager.findFragmentByTag(StreamingPlayerSheet.TAG) as? StreamingPlayerSheet)?.dismiss()
                                }
                                dismiss()
                                // Keep each library tab's saved stack separate, as for a tap
                                // on the navigation bar. A plain navigate() nests Songs in
                                // the current tab and can restore it as the RetroYT screen.
                                if (mainActivity.navigationView.menu.findItem(R.id.action_song) != null) {
                                    mainActivity.navigationView.selectedItemId = R.id.action_song
                                } else {
                                    val navigation = mainActivity.findNavController(R.id.fragment_container)
                                    navigation.navigate(R.id.action_song, null, navOptions {
                                        launchSingleTop = true
                                        restoreState = true
                                        popUpTo(navigation.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                    })
                                }
                                mainActivity.expandPanel()
                            }
                        }
                    }
                    else -> { downloads.retry(record); loadDownloads(force = true) }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message(R.string.streaming_download_failed) }
        }
    }

    private fun message(resource: Int) { _binding?.let { Snackbar.make(it.root, resource, Snackbar.LENGTH_LONG).show() } }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_LOCAL, local)
        outState.putString("videoQuery", videoQuery)
        outState.putString("downloadQuery", downloadQuery)
        outState.putInt("downloadType", selectedType)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        loadJob?.cancel()
        filterJob?.cancel()
        cancellation?.dismiss()
        cancellation = null
        allRows = emptyList()
        binding.list.adapter = null
        _binding = null
        super.onDestroyView()
    }

    internal data class Row(val id: String, val title: String, val subtitle: String, val status: String,
        val artwork: String?, val percent: Int, val active: Boolean,
        val record: StreamingDownloadRecord? = null, val video: StreamingLocalVideo? = null) {
        val needsAttention get() = record != null && !active && record.uri == null
        val movie get() = video != null || record?.choice?.isVideo == true

        fun matches(type: Int, query: String): Boolean {
            val show = when (type) {
                R.id.inProgress -> active
                R.id.musicFiles -> !movie
                R.id.videoFiles -> movie
                R.id.problems -> needsAttention
                else -> true
            }
            return show && (query.isBlank() || title.contains(query, ignoreCase = true) ||
                subtitle.contains(query, ignoreCase = true))
        }
    }

    private class DownloadAdapter(private val act: (Row) -> Unit) : ListAdapter<Row, Holder>(object : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(old: Row, new: Row) = old.id == new.id
        override fun areContentsTheSame(old: Row, new: Row) = old == new
        override fun getChangePayload(old: Row, new: Row): Any? =
            if (new.copy(status = old.status, percent = old.percent) == old) PROGRESS_PAYLOAD else null
    }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemStreamingDownloadBinding.inflate(LayoutInflater.from(parent.context), parent, false), act)
        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))
        override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it == PROGRESS_PAYLOAD }) holder.bindProgress(getItem(position))
            else holder.bind(getItem(position))
        }
        override fun onViewRecycled(holder: Holder) { holder.clear(); super.onViewRecycled(holder) }

        companion object { private const val PROGRESS_PAYLOAD = "progress" }
    }

    private class Holder(private val binding: ItemStreamingDownloadBinding, private val act: (Row) -> Unit) : RecyclerView.ViewHolder(binding.root) {
        private val artwork = Glide.with(binding.root)
        init { StreamingTypography.configureCard(binding.title, binding.subtitle) }
        fun bind(row: Row) {
            binding.title.text = row.title
            val context = binding.root.context
            val mediaWidth = if (row.movie && context.resources.configuration.screenWidthDp >= 350) 90 else 60
            val pixels = (mediaWidth * context.resources.displayMetrics.density).toInt()
            if (binding.thumbnail.layoutParams.width != pixels) binding.thumbnail.updateLayoutParams { width = pixels }
            binding.videoTime.isVisible = row.movie && (row.video?.durationMs ?: row.record?.track?.durationMs ?: 0) > 0
            binding.videoTime.text = duration(row.video?.durationMs ?: row.record?.track?.durationMs ?: 0)
            binding.subtitle.text = if (row.video != null) context.getString(R.string.local_movie) else row.subtitle
            bindProgress(row)
            val action = when { row.active -> R.string.streaming_download_cancel
                row.record?.uri != null || row.video != null -> R.string.streaming_download_play
                else -> R.string.streaming_download_retry }
            val tint = MaterialColors.getColor(binding.root, if (row.active || row.needsAttention)
                com.google.android.material.R.attr.colorError else com.google.android.material.R.attr.colorOnSurface)
            binding.action.backgroundTintList = android.content.res.ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(tint, 30))
            binding.action.iconTint = android.content.res.ColorStateList.valueOf(tint)
            androidx.appcompat.widget.TooltipCompat.setTooltipText(binding.action, context.getString(action))
            binding.action.contentDescription = binding.root.context.getString(
                R.string.streaming_download_item_action, binding.root.context.getString(action), row.title)
            binding.action.setIconResource(when (action) { R.string.streaming_download_cancel -> R.drawable.ic_close
                R.string.streaming_download_retry -> R.drawable.ic_refresh; else -> R.drawable.ic_play_arrow })
            binding.action.setOnClickListener { act(row) }
            binding.root.setOnClickListener(if (row.active) null else View.OnClickListener { act(row) })
            binding.root.isClickable = !row.active
            artwork.load(row.artwork).placeholder(R.drawable.default_audio_art).error(R.drawable.default_audio_art).into(binding.artwork)
        }
        fun bindProgress(row: Row) {
            binding.status.text = row.status
            binding.status.isVisible = row.active || row.needsAttention
            binding.status.setTextColor(MaterialColors.getColor(binding.root, if (row.needsAttention)
                com.google.android.material.R.attr.colorError else com.google.android.material.R.attr.colorOnSurface))
            binding.root.contentDescription = listOf(row.title, row.subtitle, row.status).joinToString(", ")
            // Material does not allow switching a visible determinate indicator to
            // indeterminate: stages without a known length must hide it first.
            val indeterminate = row.percent < 0
            if (binding.progress.isIndeterminate != indeterminate) {
                binding.progress.visibility = View.INVISIBLE
                binding.progress.isIndeterminate = indeterminate
            }
            if (row.percent >= 0) binding.progress.setProgressCompat(row.percent.coerceIn(0, 100), false)
            binding.progress.isVisible = row.active
        }
        fun clear() { artwork.clear(binding.artwork) }
    }

    companion object {
        const val TAG = "streaming_downloads"
        private const val STATE_LOCAL = "local_videos"
        fun show(manager: FragmentManager) {
            if (!manager.isStateSaved && manager.findFragmentByTag(TAG) == null) StreamingDownloadsSheet().show(manager, TAG)
        }
        private fun duration(ms: Long) = android.text.format.DateUtils.formatElapsedTime(ms.coerceAtLeast(0) / 1000)
        private fun errorString(error: String?): Int = when (error) {
            "storage" -> R.string.streaming_download_storage_failed
            "unavailable" -> R.string.streaming_download_unavailable
            "conversion" -> R.string.streaming_download_conversion_failed
            "network" -> R.string.streaming_download_network_failed
            "timeout" -> R.string.streaming_download_timeout_failed
            else -> R.string.streaming_download_failed
        }
    }
}
