package code.name.monkey.retromusic.fragments.streaming

import android.app.Dialog
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Build
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.ItemStreamingQueueBinding
import code.name.monkey.retromusic.databinding.SheetStreamingQueueBinding
import code.name.monkey.retromusic.extensions.accentOutlineColor
import code.name.monkey.retromusic.streaming.StreamingLibraryRepository
import code.name.monkey.retromusic.streaming.StreamingSessionViewModel
import code.name.monkey.retromusic.streaming.StreamingSessionCommands
import code.name.monkey.retromusic.streaming.StreamingQueueOrder
import code.name.monkey.retromusic.streaming.STREAMING_QUEUE_ENTRY_ID
import code.name.monkey.retromusic.streaming.toLibraryTrack
import code.name.monkey.retromusic.util.theme.LiquidGlass
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textview.MaterialTextView
import androidx.media3.session.SessionResult
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import java.text.NumberFormat

/** The displayed order and mutations use the service's per-occurrence identities. */
class StreamingQueueSheet : BottomSheetDialogFragment() {
    private val session: StreamingSessionViewModel by activityViewModel()
    private val library: StreamingLibraryRepository by inject()
    private var _binding: SheetStreamingQueueBinding? = null
    private val binding get() = _binding!!
    private val player: MediaController? get() = session.controller.value
    private lateinit var queueAdapter: QueueAdapter
    private var confirmDialog: androidx.appcompat.app.AlertDialog? = null
    private var scrolledToCurrent = false

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog = BottomSheetDialog(requireContext(), theme).apply {
        setOnShowListener {
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.skipCollapsed = true
            findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.updateLayoutParams { height = ViewGroup.LayoutParams.MATCH_PARENT }
        }
    }
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetStreamingQueueBinding.inflate(inflater, container, false)
        return binding.root
    }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        LiquidGlass.applyContent(binding.root)
        binding.toolbar.setNavigationOnClickListener { dismiss() }
        binding.toolbar.menu.add(R.string.streaming_queue_saved).apply {
            setIcon(R.drawable.ic_playlist_add)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            setOnMenuItemClickListener {
                val current = player
                val tracks = current?.let { p -> (0 until p.mediaItemCount).mapNotNull { p.getMediaItemAt(it).toLibraryTrack() } }.orEmpty()
                if (tracks.isNotEmpty()) StreamingLibraryDialogs.editPlaylist(this@StreamingQueueSheet, library, tracksToAdd = tracks)
                true
            }
        }
        binding.toolbar.menu.add(R.string.streaming_queue_clear).apply {
            setIcon(R.drawable.ic_delete)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            setOnMenuItemClickListener {
                confirmDialog?.dismiss()
                confirmDialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.streaming_queue_clear)
                    .setMessage(R.string.streaming_queue_clear_message).setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.streaming_clear) { _, _ -> player?.run { stop(); clearMediaItems() } }.show()
                true
            }
        }
        // BottomSheetStyle disables Material's bottom inset. Keep the last row and
        // its remove action above gesture navigation and landscape display cutouts.
        val bottomPadding = binding.queue.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { root, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val gestures = insets.getInsets(WindowInsetsCompat.Type.systemGestures())
            root.updatePadding(left = safe.left, right = safe.right)
            binding.queue.updatePadding(bottom = bottomPadding + maxOf(safe.bottom, gestures.bottom))
            insets
        }
        ViewCompat.requestApplyInsets(binding.root)
        session.connect()
        queueAdapter = QueueAdapter()
        binding.queue.layoutManager = LinearLayoutManager(requireContext())
        binding.queue.adapter = queueAdapter
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            ItemTouchHelper.START or ItemTouchHelper.END) {
            override fun getMovementFlags(recyclerView: RecyclerView, holder: RecyclerView.ViewHolder): Int {
                val row = queueAdapter.rows.getOrNull(holder.bindingAdapterPosition)
                return if (row?.item == null) 0 else makeMovementFlags(
                    if (row.section == QueueSection.NEXT) ItemTouchHelper.UP or ItemTouchHelper.DOWN else 0,
                    ItemTouchHelper.START or ItemTouchHelper.END)
            }
            override fun onMove(recyclerView: RecyclerView, source: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean =
                move(source.bindingAdapterPosition, target.bindingAdapterPosition)
            override fun onSwiped(holder: RecyclerView.ViewHolder, direction: Int) {
                val index = holder.bindingAdapterPosition
                if (!remove(index)) renderQueue()
            }
        }).attachToRecyclerView(binding.queue)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                session.revision.collect { renderQueue() }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onStart() {
        super.onStart()
        dialog?.window?.let { window ->
            val surface = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorSurface)
            window.navigationBarColor = surface
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
            WindowCompat.getInsetsController(window, binding.root).isAppearanceLightNavigationBars =
                ColorUtils.calculateLuminance(surface) > 0.5
        }
        LiquidGlass.configureDialog(dialog?.window)
    }
    private fun renderQueue() {
        if (_binding == null) return
        val current = player
        val items = current?.let { p -> (0 until p.mediaItemCount).map(p::getMediaItemAt) }.orEmpty()
        val byId = items.mapNotNull { item -> item.entryId()?.let { it to item } }.toMap()
        val published = current?.sessionExtras?.getStringArrayList(StreamingSessionCommands.KEY_QUEUE_ORDER).orEmpty()
        val order = published.filter(byId::containsKey) + byId.keys.filterNot(published::contains)
        val sections = StreamingQueueOrder.sections(order, current?.currentMediaItem?.entryId(),
            current?.repeatMode == androidx.media3.common.Player.REPEAT_MODE_ALL)
        val rows = buildList {
            fun section(section: QueueSection, ids: List<String>) {
                if (ids.isEmpty()) return
                add(QueueRow(section, null))
                ids.forEachIndexed { index, id -> add(QueueRow(section, byId.getValue(id), index + 1)) }
            }
            section(QueueSection.NOW, listOfNotNull(sections.now))
            section(QueueSection.NEXT, sections.next)
            section(QueueSection.HISTORY, sections.history)
        }
        queueAdapter.submit(rows)
        binding.empty.isVisible = items.isEmpty()
        binding.hint.isVisible = items.isNotEmpty()
        binding.toolbar.menu.getItem(0).isEnabled = items.any { it.toLibraryTrack() != null }
        binding.toolbar.menu.getItem(1).isEnabled = items.isNotEmpty()
        if (!scrolledToCurrent && items.isNotEmpty()) {
            binding.queue.scrollToPosition(0)
            scrolledToCurrent = true
        }
    }

    private fun MediaItem.entryId(): String? = mediaMetadata.extras?.getString(STREAMING_QUEUE_ENTRY_ID)

    private fun remove(index: Int): Boolean {
        val item = queueAdapter.rows.getOrNull(index)?.item ?: return false
        val entryId = item.entryId() ?: return false
        session.editQueue(StreamingSessionCommands.REMOVE_QUEUE_ENTRY, entryId) { result ->
            if (_binding == null) return@editQueue
            renderQueue()
            if (result?.resultCode != SessionResult.RESULT_SUCCESS) {
                // ItemTouchHelper keeps a swiped holder translated until it is rebound.
                // An unchanged queue still needs that rebind when the command was rejected.
                queueAdapter.notifyDataSetChanged()
                return@editQueue
            }
            val token = result.extras.getString(StreamingSessionCommands.KEY_UNDO_TOKEN)
            Snackbar.make(binding.root, getString(R.string.streaming_queue_removed, item.mediaMetadata.title),
                Snackbar.LENGTH_LONG).apply {
                if (token != null) setAction(R.string.history_undo_button) {
                    session.editQueue(StreamingSessionCommands.RESTORE_QUEUE_ENTRY, undoToken = token)
                }
            }.show()
        }
        return true
    }
    private fun move(from: Int, to: Int): Boolean {
        val source = queueAdapter.rows.getOrNull(from) ?: return false
        val target = queueAdapter.rows.getOrNull(to) ?: return false
        if (source.section != QueueSection.NEXT || target.section != QueueSection.NEXT || from == to) return false
        val entryId = source.item?.entryId() ?: return false
        val targetId = target.item?.entryId() ?: return false
        queueAdapter.moveRows(from, to)
        session.editQueue(StreamingSessionCommands.MOVE_QUEUE_ENTRY, entryId, targetId) { renderQueue() }
        return true
    }

    private enum class QueueSection(val title: Int) {
        NOW(R.string.streaming_queue_now), NEXT(R.string.streaming_queue_next), HISTORY(R.string.streaming_queue_history)
    }
    private data class QueueRow(val section: QueueSection, val item: MediaItem?, val position: Int = 0)

    private inner class QueueAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var rows: List<QueueRow> = emptyList()
            private set
        private val numbers = NumberFormat.getIntegerInstance()
        fun submit(next: List<QueueRow>) {
            if (rows == next) return
            rows = next
            notifyDataSetChanged()
        }
        fun moveRows(from: Int, to: Int) {
            var nextPosition = 0
            rows = rows.toMutableList().apply { add(to, removeAt(from)) }.map {
                if (it.section == QueueSection.NEXT && it.item != null) it.copy(position = ++nextPosition) else it
            }
            notifyItemMoved(from, to)
            notifyItemRangeChanged(minOf(from, to), kotlin.math.abs(from - to) + 1)
        }
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position].item == null) 0 else 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            if (viewType == 0) HeaderHolder(MaterialTextView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                val inset = (16 * resources.displayMetrics.density).toInt()
                setPadding(inset, inset, inset, inset / 2)
                setTextAppearance(R.style.TextViewSubtitle1)
                ViewCompat.setAccessibilityHeading(this, true)
            }) else Holder(ItemStreamingQueueBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val value = rows[position]
            when (holder) {
                is HeaderHolder -> holder.title.setText(value.section.title)
                is Holder -> holder.bind(value, position)
            }
        }
        inner class HeaderHolder(val title: MaterialTextView) : RecyclerView.ViewHolder(title)
        inner class Holder(private val row: ItemStreamingQueueBinding) : RecyclerView.ViewHolder(row.root) {
            private var upAction = 0
            private var downAction = 0
            init {
                row.remove.accentOutlineColor()
                TextViewCompat.setCompoundDrawableTintList(row.position, ColorStateList.valueOf(
                    MaterialColors.getColor(row.position, com.google.android.material.R.attr.colorOnSurface)))
                row.remove.setOnClickListener { remove(bindingAdapterPosition) }
                row.root.setOnClickListener {
                    rows.getOrNull(bindingAdapterPosition)?.item?.entryId()?.let {
                        session.editQueue(StreamingSessionCommands.PLAY_QUEUE_ENTRY, it)
                    }
                }
            }
            fun bind(value: QueueRow, index: Int) {
                val item = requireNotNull(value.item)
                val context = row.root.context
                row.position.text = numbers.format(value.position)
                row.title.text = item.mediaMetadata.title
                row.artist.text = item.mediaMetadata.artist
                val selected = value.section == QueueSection.NOW
                row.position.setCompoundDrawablesRelativeWithIntrinsicBounds(0,
                    if (selected) R.drawable.ic_play_arrow else 0, 0, 0)
                row.title.setTextColor(MaterialColors.getColor(row.title, if (selected)
                    com.google.android.material.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurface))
                row.root.isSelected = selected
                row.remove.contentDescription = context.getString(R.string.streaming_remove_queue_track, item.mediaMetadata.title)
                ViewCompat.setStateDescription(row.root, if (selected) context.getString(R.string.streaming_now_playing) else null)
                ViewCompat.removeAccessibilityAction(row.root, upAction)
                ViewCompat.removeAccessibilityAction(row.root, downAction)
                upAction = 0
                downAction = 0
                if (value.section == QueueSection.NEXT && rows.getOrNull(index - 1)?.item != null &&
                    rows.getOrNull(index - 1)?.section == QueueSection.NEXT) upAction = ViewCompat.addAccessibilityAction(row.root, context.getString(R.string.streaming_move_up)) { _, _ ->
                    val slot = bindingAdapterPosition
                    this@StreamingQueueSheet.move(slot, slot - 1)
                }
                if (value.section == QueueSection.NEXT && rows.getOrNull(index + 1)?.item != null &&
                    rows.getOrNull(index + 1)?.section == QueueSection.NEXT) downAction = ViewCompat.addAccessibilityAction(row.root, context.getString(R.string.streaming_move_down)) { _, _ ->
                    val slot = bindingAdapterPosition
                    this@StreamingQueueSheet.move(slot, slot + 1)
                }
            }
        }
    }
    override fun onDestroyView() {
        confirmDialog?.dismiss()
        binding.queue.adapter = null
        _binding = null
        scrolledToCurrent = false
        super.onDestroyView()
    }
    companion object {
        const val TAG = "streaming_queue"
        fun show(manager: FragmentManager) {
            if (!manager.isStateSaved && manager.findFragmentByTag(TAG) == null) StreamingQueueSheet().show(manager, TAG)
        }
    }
}
