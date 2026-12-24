package code.name.monkey.retromusic.streaming.jam

import android.app.Dialog
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.SheetJamBinding
import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.util.theme.LiquidGlass
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestManager
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.combine
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import org.koin.androidx.viewmodel.ext.android.viewModel
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider

class JamSheet : BottomSheetDialogFragment() {
    private val jam: JamRepository by inject()
    private val discovery: JamDiscoveryViewModel by activityViewModel()
    private val search: JamSearchViewModel by viewModel()
    private val nearbyAdapter = JamNearbyAdapter { jam.joinNearby(it) }
    private var manualInvitation = false
    private var _binding: SheetJamBinding? = null
    private val binding get() = _binding!!
    private var adapter: JamQueueAdapter? = null
    private var searchAdapter: JamSearchAdapter? = null
    private var memberAdapter: JamMemberAdapter? = null
    private var actionDialog: AlertDialog? = null
    private var rendering = false
    private var managing = false
    private var searching = false
    private var lastRenderedState: JamState? = null
    private var seeking = false
    private var seekEntry = ""
    private var seekRevision = -1L
    private var sheetInsets: JamSheetInsets? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog = BottomSheetDialog(requireContext(), theme).apply {
        window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setOnShowListener {
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.skipCollapsed = true
            findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.updateLayoutParams {
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = SheetJamBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        LiquidGlass.applyContent(binding.root)
        ViewCompat.setAccessibilityHeading(binding.jamEveryone, true)
        ViewCompat.setAccessibilityHeading(binding.nearbyHeading, true)
        ViewCompat.setAccessibilityHeading(binding.membersHeading, true)
        ViewCompat.setAccessibilityHeading(binding.queueTitle, true)
        binding.toolbar.setNavigationOnClickListener { if (searching) showSearch(false) else dismiss() }
        (dialog as? BottomSheetDialog)?.onBackPressedDispatcher?.addCallback(viewLifecycleOwner,
            object : androidx.activity.OnBackPressedCallback(false) {
                override fun handleOnBackPressed() { showSearch(false) }
            }.also { searchBack = it })
        binding.host.setOnClickListener { jam.host() }
        manualInvitation = savedInstanceState?.getBoolean("manualInvitation") ?: false
        updateInvitation()
        binding.useInvitation.setOnClickListener {
            manualInvitation = !manualInvitation
            updateInvitation()
            if (!manualInvitation) hideKeyboard()
        }
        binding.invitation.doAfterTextChanged { binding.invitationInput.error = null }
        binding.invitation.setOnEditorActionListener { _, action, _ ->
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) false
            else binding.join.isEnabled && binding.join.performClick()
        }
        binding.pasteInvitation.setOnClickListener {
            val value = requireContext().getSystemService(ClipboardManager::class.java).primaryClip
                ?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.text?.toString().orEmpty()
            val invite = JamInvite.parse(value)
            if (invite == null) binding.invitationInput.error = getString(R.string.jam_invalid_invitation)
            else {
                binding.invitation.setText(invite.toString())
                hideKeyboard()
            }
        }
        binding.retryDiscovery.setOnClickListener { discovery.retry() }
        binding.nearbySessions.layoutManager = LinearLayoutManager(requireContext())
        binding.nearbySessions.adapter = nearbyAdapter
        binding.join.setOnClickListener {
            binding.invitationInput.error = if (jam.join(binding.invitation.text.toString())) {
                hideKeyboard()
                null
            } else getString(R.string.jam_invalid_invitation)
        }
        binding.copy.setOnClickListener {
            requireContext().getSystemService(ClipboardManager::class.java).setPrimaryClip(
                ClipData.newPlainText(getString(R.string.jam_title), jam.state.value.invitation))
            Toast.makeText(requireContext(), R.string.jam_copied, Toast.LENGTH_SHORT).show()
        }
        binding.share.setOnClickListener {
            val invitation = jam.state.value.invitation
            if (invitation.isNotEmpty()) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND)
                .setType("text/plain").putExtra(Intent.EXTRA_TEXT, invitation), getString(R.string.jam_invite)))
        }
        binding.stop.setOnClickListener {
            if (jam.state.value.role == JamRole.HOST) confirm(R.string.jam_stop_confirm, R.string.jam_stop, jam::stop)
            else jam.stop()
        }
        binding.previous.setOnClickListener { jam.previous() }
        binding.playPause.setOnClickListener { jam.playPause() }
        binding.next.setOnClickListener { jam.next() }
        managing = savedInstanceState?.getBoolean("managing") ?: false
        searching = savedInstanceState?.getBoolean("searching") ?: false
        binding.manage.setOnClickListener { managing = !managing; render(jam.state.value, force = true) }
        binding.acceptGuests.setOnCheckedChangeListener { _, enabled ->
            if (!rendering && enabled != jam.state.value.acceptingGuests) jam.acceptingGuests(enabled)
        }
        listOf(binding.allowAdd, binding.allowEdit, binding.allowControls).forEach { control ->
            control.setOnCheckedChangeListener { _, _ ->
                if (!rendering) jam.defaults(JamPermissions(binding.allowAdd.isChecked, binding.allowEdit.isChecked,
                    binding.allowControls.isChecked))
            }
        }
        binding.removeAll.setOnClickListener {
            confirm(R.string.jam_remove_all_confirm, R.string.jam_remove_all, jam::removeAllMembers)
        }
        binding.addMusic.setOnClickListener { showSearch(true) }
        binding.progress.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                val state = jam.state.value
                seeking = true
                seekEntry = state.entries.getOrNull(state.index)?.key.orEmpty()
                seekRevision = state.queueRevision
            }
            override fun onStopTrackingTouch(slider: Slider) {
                seeking = false
                if (seekEntry.isNotEmpty()) jam.seek((slider.value * 1_000).toLong(), seekEntry, seekRevision)
                renderPosition(jam.state.value)
            }
        })
        binding.progress.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                binding.position.text = android.text.format.DateUtils.formatElapsedTime(value.toLong())
                // Keyboard and accessibility actions do not dispatch touch tracking callbacks.
                if (!seeking) {
                    val state = jam.state.value
                    val entry = state.entries.getOrNull(state.index)?.key
                    if (entry != null) jam.seek((value * 1_000).toLong(), entry, state.queueRevision)
                }
            }
        }
        if (search.state.value.query.isNotEmpty()) binding.search.setText(search.state.value.query)
        if (search.state.value.query.isNotEmpty() && search.state.value.tracks.isEmpty() && !search.state.value.failed)
            search.search(search.state.value.query, immediate = true)
        binding.search.doAfterTextChanged { search.search(it?.toString().orEmpty()) }
        binding.search.setOnEditorActionListener { _, action, _ ->
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                search.search(binding.search.text.toString(), immediate = true)
                hideKeyboard()
                true
            } else false
        }
        binding.searchMore.setOnClickListener {
            if (search.state.value.failed) search.retry() else search.more()
        }
        binding.queue.layoutManager = LinearLayoutManager(requireContext())
        adapter = JamQueueAdapter(Glide.with(this), ::queueActions) { row ->
            if (jam.state.value.canControlPlayback) jam.select(row.key)
        }.also { binding.queue.adapter = it }
        binding.searchResults.layoutManager = LinearLayoutManager(requireContext())
        searchAdapter = JamSearchAdapter(Glide.with(this), jam::add).also { binding.searchResults.adapter = it }
        binding.members.layoutManager = LinearLayoutManager(requireContext(), RecyclerView.HORIZONTAL, false)
        memberAdapter = JamMemberAdapter(Glide.with(this), ::memberPermissions).also { binding.members.adapter = it }
        sheetInsets = JamSheetInsets(binding.root).also { it.attach() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { search.state.collect(::renderSearch) }
                try {
                    combine(jam.state, discovery.state) { session, nearby -> session to nearby }.collect { (session, nearby) ->
                        if (session.active || session.connecting) discovery.stop() else discovery.start()
                        render(session)
                        renderDiscovery(nearby, session.connecting)
                    }
                } finally { discovery.stop() }
            }
        }
    }

    private var searchBack: androidx.activity.OnBackPressedCallback? = null

    private fun updateInvitation() {
        binding.manualJoin.isVisible = manualInvitation
        binding.useInvitation.setText(if (manualInvitation) R.string.jam_invitation_hide else R.string.jam_use_invitation)
        if (!manualInvitation) {
            binding.invitation.text?.clear()
            binding.invitationInput.error = null
            binding.invitation.clearFocus()
        }
    }

    private fun hideKeyboard() {
        dialog?.window?.let { WindowCompat.getInsetsController(it, binding.root).hide(WindowInsetsCompat.Type.ime()) }
    }

    private fun showSearch(show: Boolean) {
        searching = show && jam.state.value.active && jam.state.value.canAdd
        if (!searching) {
            binding.search.clearFocus()
            hideKeyboard()
        }
        render(jam.state.value, force = true)
        if (searching) {
            binding.search.requestFocus()
            dialog?.window?.let { WindowCompat.getInsetsController(it, binding.search).show(WindowInsetsCompat.Type.ime()) }
        }
    }

    private fun renderDiscovery(state: JamDiscoveryState, connecting: Boolean) {
        binding.nearbyProgress.isVisible = state.searching && !connecting
        binding.nearbyStatus.isVisible = state.sessions.isEmpty()
        binding.nearbyStatus.setText(when {
            connecting -> R.string.jam_connecting
            state.failed -> R.string.jam_discovery_failed
            !state.wifiAvailable -> R.string.jam_wifi_required
            state.searching -> R.string.jam_discovery_searching
            else -> R.string.jam_discovery_empty
        })
        binding.retryDiscovery.isVisible = !connecting && (state.failed ||
            (state.wifiAvailable && !state.searching && state.sessions.isEmpty()))
        binding.useInvitation.isEnabled = !connecting
        nearbyAdapter.submitList(state.sessions)
    }

    private fun render(state: JamState, force: Boolean = false) {
        // Position updates never rebind the roster, artwork, queue, or identical text every second.
        val structural = state.copy(positionMs = 0)
        if (!force && structural == lastRenderedState) { renderPosition(state); return }
        lastRenderedState = structural
        rendering = true
        try {
        binding.setup.isVisible = !state.active
        binding.session.isVisible = state.active
        binding.loading.isVisible = state.connecting
        binding.host.isEnabled = !state.connecting
        binding.join.isEnabled = !state.connecting
        binding.pasteInvitation.isEnabled = !state.connecting
        binding.invitation.isEnabled = !state.connecting
        val feedback = state.error ?: state.message
        binding.feedback.isVisible = feedback != null
        binding.feedback.text = feedback?.let(::getString).orEmpty()
        val host = state.role == JamRole.HOST
        if (state.active && manualInvitation) {
            manualInvitation = false
            updateInvitation()
            hideKeyboard()
        }
        binding.hostAccess.isVisible = host
        binding.hostAccess.setText(if (state.acceptingGuests) R.string.jam_host_open else R.string.jam_host_closed)
        binding.status.setText(if (host) R.string.jam_host_status else R.string.jam_guest_status)
        binding.guests.text = resources.getQuantityString(R.plurals.jam_guests, state.guests, state.guests)
        memberAdapter?.submitList(state.members)
        memberAdapter?.host = host
        binding.inviteActions.isVisible = host
        val canInvite = host && state.acceptingGuests && state.invitation.isNotEmpty()
        binding.share.isEnabled = canInvite
        binding.copy.isEnabled = canInvite
        binding.inviteActions.alpha = if (canInvite) 1f else .45f
        binding.manage.isVisible = host
        binding.guestSettings.isVisible = host && managing
        binding.acceptGuests.isChecked = state.acceptingGuests
        binding.allowAdd.isChecked = state.defaultPermissions.add
        binding.allowEdit.isChecked = state.defaultPermissions.editQueue
        binding.allowControls.isChecked = state.defaultPermissions.playback
        binding.removeAll.isEnabled = state.guests > 0
        binding.guestPermissions.isVisible = !host
        val capabilities = buildList {
            if (state.permissions.add) add(getString(R.string.jam_permission_add))
            if (state.permissions.editQueue) add(getString(R.string.jam_permission_edit))
            if (state.permissions.playback) add(getString(R.string.jam_permission_playback))
        }
        binding.guestPermissions.text = if (capabilities.isEmpty()) getString(R.string.jam_listener)
            else getString(R.string.jam_your_permissions, capabilities.joinToString(" · "))
        binding.addMusic.isEnabled = state.canAdd
        if (searching && (!state.active || !state.canAdd)) {
            searching = false
            binding.search.clearFocus()
            hideKeyboard()
        }
        binding.searchPanel.isVisible = searching
        binding.sessionScroll.isVisible = !searching
        searchBack?.isEnabled = searching
        binding.toolbar.setTitle(if (searching) R.string.jam_add_music else R.string.jam_title)
        binding.toolbar.setNavigationIcon(if (searching) R.drawable.ic_arrow_back else R.drawable.ic_keyboard_arrow_down)
        binding.toolbar.setNavigationContentDescription(if (searching) R.string.jam_return_session else R.string.streaming_close_queue)
        searchAdapter?.enabled = state.canAdd
        binding.stop.setText(if (host) R.string.jam_stop else R.string.jam_leave)
        val current = state.tracks.getOrNull(state.index)
        binding.nowPlaying.text = current?.title ?: getString(R.string.jam_empty)
        binding.nowArtwork.isVisible = current != null
        if (binding.nowArtwork.tag != current?.thumbnailUrl || binding.nowArtwork.drawable == null) {
            binding.nowArtwork.tag = current?.thumbnailUrl
            Glide.with(this).load(current?.thumbnailUrl).override(168, 168).centerCrop()
                .placeholder(R.drawable.default_audio_art).error(R.drawable.default_audio_art).into(binding.nowArtwork)
        }
        binding.playPause.setIconResource(if (state.playWhenReady) R.drawable.ic_pause else R.drawable.ic_play_arrow)
        binding.playPause.contentDescription = getString(if (state.playWhenReady) R.string.streaming_pause else R.string.streaming_play)
        ViewCompat.setStateDescription(binding.playPause, getString(when {
            state.buffering -> R.string.jam_playback_buffering
            state.playing -> R.string.jam_playback_playing
            else -> R.string.jam_playback_paused
        }))
        val contributor = state.entries.getOrNull(state.index)?.name?.takeIf { it.isNotBlank() }
        binding.nowArtist.text = listOfNotNull(current?.artist?.takeIf { it.isNotBlank() },
            contributor?.let { getString(R.string.jam_added_by, it) },
            getString(R.string.jam_playback_buffering).takeIf { state.buffering }).joinToString(" · ")
        binding.nowArtist.isVisible = binding.nowArtist.text.isNotEmpty()
        val controls = state.canControlPlayback && state.tracks.isNotEmpty()
        binding.previous.isEnabled = controls && state.index >= 0
        binding.playPause.isEnabled = controls
        // Shuffle and repeat can continue from the last displayed slot; the host decides availability.
        binding.next.isEnabled = controls
        binding.playPause.alpha = if (controls) 1f else .45f
        adapter?.submitList(state.tracks.mapIndexed { index, track ->
            val entry = state.entries.getOrNull(index)
            JamQueueRow(entry?.key.orEmpty(), track, entry?.name.orEmpty(), index == state.index,
                state.canEditQueue, state.canControlPlayback)
        })
        binding.queue.isVisible = state.tracks.isNotEmpty()
        binding.queueEmpty.isVisible = state.tracks.isEmpty()
        val count = getString(R.string.jam_queue_count, state.tracks.size)
        binding.queueTitle.text = if (state.tracks.isEmpty() || state.tracks.any { it.durationMs <= 0 }) count
            else getString(R.string.jam_queue_time, count,
                android.text.format.DateUtils.formatElapsedTime(state.tracks.sumOf { it.durationMs / 1000 }))
        renderPosition(state)
        } finally { rendering = false }
    }

    private fun renderPosition(state: JamState) {
        val duration = state.tracks.getOrNull(state.index)?.durationMs?.coerceAtLeast(0) ?: 0
        binding.progress.isEnabled = state.canControlPlayback && duration > 0 && state.entries.getOrNull(state.index) != null
        if (!seeking) {
            val maximum = (duration / 1_000f).coerceAtLeast(1f)
            if (binding.progress.valueTo != maximum) {
                binding.progress.value = 0f
                binding.progress.valueTo = maximum
            }
            val value = (state.positionMs / 1_000f).coerceIn(0f, maximum)
            if (binding.progress.value != value) binding.progress.value = value
            val position = android.text.format.DateUtils.formatElapsedTime(state.positionMs / 1_000)
            if (binding.position.text.toString() != position) binding.position.text = position
        }
        val total = android.text.format.DateUtils.formatElapsedTime(duration / 1_000)
        if (binding.duration.text.toString() != total) binding.duration.text = total
    }

    private fun renderSearch(state: JamSearchState) {
        binding.searchProgress.isVisible = state.loading
        binding.searchResults.isVisible = state.tracks.isNotEmpty()
        binding.searchStatus.isVisible = true
        binding.searchStatus.text = when {
            state.failed -> getString(R.string.jam_search_failed)
            state.loading -> getString(R.string.jam_searching)
            state.query.isEmpty() -> getString(R.string.jam_search_intro)
            state.tracks.isEmpty() -> getString(R.string.jam_search_empty)
            else -> getString(R.string.jam_search_results, state.tracks.size)
        }
        binding.searchMore.isVisible = state.failed || state.next != null
        binding.searchMore.isEnabled = !state.loading
        binding.searchMore.setText(if (state.failed) R.string.streaming_retry else R.string.jam_more)
        searchAdapter?.submitList(state.tracks)
    }

    private fun memberPermissions(person: JamMember) {
        if (person.host || jam.state.value.role != JamRole.HOST) return
        val checked = booleanArrayOf(person.permissions.add, person.permissions.editQueue, person.permissions.playback)
        actionDialog?.dismiss()
        actionDialog = MaterialAlertDialogBuilder(requireContext()).setTitle(person.name)
            .setMultiChoiceItems(arrayOf(getString(R.string.jam_permission_add), getString(R.string.jam_permission_edit),
                getString(R.string.jam_permission_playback)), checked) { _, which, selected -> checked[which] = selected }
            .setPositiveButton(R.string.jam_saving_permissions) { _, _ ->
                jam.permissions(person.id, JamPermissions(checked[0], checked[1], checked[2]))
            }.setNeutralButton(R.string.jam_remove_member) { _, _ -> jam.removeMember(person.id) }
            .setNegativeButton(android.R.string.cancel, null).show()
        LiquidGlass.configureDialog(actionDialog?.window)
    }

    private fun confirm(message: Int, action: Int, execute: () -> Unit) {
        actionDialog?.dismiss()
        actionDialog = MaterialAlertDialogBuilder(requireContext()).setTitle(message)
            .setNegativeButton(android.R.string.cancel, null).setPositiveButton(action) { _, _ -> execute() }.show()
        LiquidGlass.configureDialog(actionDialog?.window)
    }

    private fun queueActions(anchor: View, row: JamQueueRow) {
        val state = jam.state.value
        val index = state.entries.indexOfFirst { it.key == row.key }
        if (index < 0) return
        val popup = PopupMenu(requireContext(), anchor)
        fun action(label: Int, execute: () -> Unit) {
            popup.menu.add(label).setOnMenuItemClickListener { execute(); true }
        }
        if (state.canControlPlayback) {
            action(R.string.jam_play_song) { jam.select(row.key, state.queueRevision) }
            if (row.current) action(R.string.jam_restart_song) { jam.seek(0, row.key, state.queueRevision) }
        }
        if (state.canEditQueue) {
            if (index > 0) action(R.string.jam_move_up) {
                jam.move(row.key, state.entries[index - 1].key, state.queueRevision)
            }
            if (index < state.entries.lastIndex) action(R.string.jam_move_down) {
                jam.move(row.key, state.entries.getOrNull(index + 2)?.key.orEmpty(), state.queueRevision)
            }
            if (state.index >= 0 && index != state.index && index != state.index + 1) action(R.string.jam_play_next) {
                val remaining = state.entries.filterNot { it.key == row.key }
                val current = remaining.indexOfFirst { it.key == state.entries[state.index].key }
                jam.move(row.key, remaining.getOrNull(current + 1)?.key.orEmpty(), state.queueRevision)
            }
            action(R.string.jam_remove_song) { jam.remove(row.key, state.queueRevision) }
        }
        if (popup.menu.size() > 0) popup.show()
    }

    override fun onStart() { super.onStart(); LiquidGlass.configureDialog(dialog?.window) }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("manualInvitation", manualInvitation)
        outState.putBoolean("managing", managing)
        outState.putBoolean("searching", searching)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroyView() {
        sheetInsets?.detach()
        sheetInsets = null
        searchBack?.remove()
        searchBack = null
        discovery.stop()
        search.stop()
        actionDialog?.dismiss()
        actionDialog = null
        lastRenderedState = null
        seeking = false
        binding.nearbySessions.adapter = null
        binding.queue.adapter = null
        binding.members.adapter = null
        binding.searchResults.adapter = null
        adapter = null
        searchAdapter = null
        memberAdapter = null
        Glide.with(this).clear(binding.nowArtwork)
        _binding = null
        super.onDestroyView()
    }

    companion object {
        fun show(manager: FragmentManager) {
            if (!manager.isStateSaved && manager.findFragmentByTag("retroyt_jam") == null)
                JamSheet().show(manager, "retroyt_jam")
        }
    }
}

private class JamNearbyAdapter(private val join: (JamNearbySession) -> Unit) :
    ListAdapter<JamNearbySession, JamNearbyAdapter.Holder>(object : DiffUtil.ItemCallback<JamNearbySession>() {
        override fun areItemsTheSame(old: JamNearbySession, new: JamNearbySession) = old.id == new.id
        override fun areContentsTheSame(old: JamNearbySession, new: JamNearbySession) = old == new
    }) {
    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val name: TextView = view.findViewById(R.id.nearbyName)
        val join: MaterialButton = view.findViewById(R.id.joinNearby)
    }
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        LayoutInflater.from(parent.context).inflate(R.layout.item_jam_nearby, parent, false))
    override fun onBindViewHolder(holder: Holder, position: Int) {
        val session = getItem(position)
        holder.name.text = holder.itemView.context.getString(R.string.jam_nearby_name, session.name)
        holder.join.contentDescription = holder.itemView.context.getString(R.string.jam_nearby_join, session.name)
        holder.join.setOnClickListener { join(session) }
    }
}

private class JamMemberAdapter(private val images: RequestManager, private val manage: (JamMember) -> Unit) :
    ListAdapter<JamMember, JamMemberAdapter.Holder>(object : DiffUtil.ItemCallback<JamMember>() {
        override fun areItemsTheSame(old: JamMember, new: JamMember) = old.id == new.id
        override fun areContentsTheSame(old: JamMember, new: JamMember) = old == new
    }) {
    var host: Boolean = false
    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val avatar: ImageView = view.findViewById(R.id.memberAvatar)
        val name: TextView = view.findViewById(R.id.memberName)
        val role: TextView = view.findViewById(R.id.memberRole)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        LayoutInflater.from(parent.context).inflate(R.layout.item_jam_member, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val member = getItem(position)
        holder.name.text = member.name
        holder.role.isVisible = member.host || host
        holder.role.setText(if (member.host) R.string.jam_host_member else R.string.jam_member_permissions)
        holder.itemView.contentDescription = when {
            member.host -> "${member.name}, ${holder.itemView.context.getString(R.string.jam_host_member)}"
            host -> holder.itemView.context.getString(R.string.jam_manage_member, member.name)
            else -> member.name
        }
        holder.itemView.setOnClickListener(if (host && !member.host) View.OnClickListener { manage(member) } else null)
        holder.itemView.isClickable = host && !member.host
        images.load(member.avatar.takeIf { it.isNotEmpty() })
            .override(JAM_AVATAR_SIZE, JAM_AVATAR_SIZE).circleCrop()
            .placeholder(R.drawable.ic_account).error(R.drawable.ic_account)
            .into(holder.avatar)
    }

    override fun onViewRecycled(holder: Holder) {
        images.clear(holder.avatar)
        super.onViewRecycled(holder)
    }
}

private data class JamQueueRow(val key: String, val track: StreamingTrack, val addedBy: String, val current: Boolean,
                               val editable: Boolean, val playable: Boolean)

private class JamQueueAdapter(private val images: RequestManager, private val options: (View, JamQueueRow) -> Unit,
                              private val play: (JamQueueRow) -> Unit) :
    ListAdapter<JamQueueRow, JamQueueAdapter.Holder>(object : DiffUtil.ItemCallback<JamQueueRow>() {
    override fun areItemsTheSame(old: JamQueueRow, new: JamQueueRow) = old.key == new.key
    override fun areContentsTheSame(old: JamQueueRow, new: JamQueueRow) = old == new
}) {
    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.queueTrackTitle)
        val artist: TextView = view.findViewById(R.id.queueArtist)
        val artwork: ImageView = view.findViewById(R.id.queueArtwork)
        val addedBy: TextView = view.findViewById(R.id.queueAddedBy)
        val options: View = view.findViewById(R.id.queueOptions)
    }
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        LayoutInflater.from(parent.context).inflate(R.layout.item_jam_queue, parent, false))
    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = getItem(position)
        holder.title.text = row.track.title
        holder.title.setTypeface(null, if (row.current) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        holder.artist.text = row.track.artist
        holder.addedBy.text = holder.itemView.context.getString(R.string.jam_added_by, row.addedBy)
        holder.addedBy.isVisible = row.addedBy.isNotEmpty()
        holder.options.isVisible = row.editable || row.playable
        holder.options.setOnClickListener { options(it, row) }
        holder.itemView.setOnClickListener { if (row.playable) play(row) }
        holder.itemView.isClickable = row.playable
        holder.itemView.isSelected = row.current
        images.load(row.track.thumbnailUrl).override(96, 96).centerCrop()
            .placeholder(R.drawable.default_audio_art).error(R.drawable.default_audio_art).into(holder.artwork)
    }

    override fun onViewRecycled(holder: Holder) {
        images.clear(holder.artwork)
        super.onViewRecycled(holder)
    }
}

private class JamSearchAdapter(private val images: RequestManager, private val add: (StreamingTrack) -> Unit) :
    ListAdapter<StreamingTrack, JamSearchAdapter.Holder>(object : DiffUtil.ItemCallback<StreamingTrack>() {
        override fun areItemsTheSame(old: StreamingTrack, new: StreamingTrack) = old.id == new.id
        override fun areContentsTheSame(old: StreamingTrack, new: StreamingTrack) = old == new
    }) {
    var enabled = true
    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.queueTrackTitle)
        val artist: TextView = view.findViewById(R.id.queueArtist)
        val artwork: ImageView = view.findViewById(R.id.queueArtwork)
        val addedBy: View = view.findViewById(R.id.queueAddedBy)
        val add: ImageView = view.findViewById(R.id.queueOptions)
    }
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        LayoutInflater.from(parent.context).inflate(R.layout.item_jam_queue, parent, false))
    override fun onBindViewHolder(holder: Holder, position: Int) {
        val track = getItem(position)
        holder.title.text = track.title
        holder.artist.text = track.artist
        holder.addedBy.isVisible = false
        holder.add.setImageResource(R.drawable.ic_jam_add)
        holder.add.contentDescription = holder.itemView.context.getString(R.string.jam_add_track, track.title)
        holder.add.setOnClickListener { if (enabled) add(track) }
        // Only the explicit add action mutates the shared queue; scrolling a row cannot add it.
        holder.itemView.setOnClickListener(null)
        holder.itemView.isClickable = false
        images.load(track.thumbnailUrl).override(96, 96).centerCrop()
            .placeholder(R.drawable.default_audio_art).error(R.drawable.default_audio_art).into(holder.artwork)
    }
    override fun onViewRecycled(holder: Holder) {
        images.clear(holder.artwork)
        super.onViewRecycled(holder)
    }
}
