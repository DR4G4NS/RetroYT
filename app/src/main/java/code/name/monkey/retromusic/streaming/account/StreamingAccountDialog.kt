package code.name.monkey.retromusic.streaming.account

import android.app.Dialog
import android.app.Activity
import android.accounts.AccountManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.DialogStreamingAccountBinding
import code.name.monkey.retromusic.extensions.accentColor
import code.name.monkey.retromusic.extensions.accentOutlineColor
import code.name.monkey.retromusic.extensions.colorButtons
import code.name.monkey.retromusic.extensions.materialDialog
import code.name.monkey.retromusic.streaming.StreamingLibraryRepository
import code.name.monkey.retromusic.streaming.StreamingSettings
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.combine
import org.koin.android.ext.android.inject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Connects through GmsCore and distinguishes account library access from NewPipe audio playback. */
class StreamingAccountDialog : DialogFragment() {
    private val accountProvider: GmsCoreCompanion by inject()
    private val localLibrary: StreamingLibraryRepository by inject()
    private val settings: StreamingSettings by inject()
    private val syncScheduler: StreamingFavoriteWorkScheduler by inject()
    private var binding: DialogStreamingAccountBinding? = null
    private var refreshJob: Job? = null
    private var operation: Job? = null
    private var syncJob: Job? = null
    private var collectionJob: Job? = null
    private var playlistActions: androidx.appcompat.app.AlertDialog? = null
    private var installation: GmsCoreInstallation? = null
    private var importing = false
    private var authorizationContinuation: CancellableContinuation<Unit>? = null
    private val playlists = AccountPlaylistAdapter(::showPlaylistActions)

    private val authorizeAccount = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // GmsCore sends auth results through AccountAuthenticatorResponse, not Activity.resultCode.
        // Resume on every return and let the provider confirm whether it actually granted a token.
        val continuation = authorizationContinuation
        authorizationContinuation = null
        if (continuation?.isActive == true) continuation.resume(Unit)
    }

    private val chooseAccount = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val name = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
            val type = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_TYPE)
            if (type == GmsCoreCompanion.ACCOUNT_TYPE && !name.isNullOrBlank()) {
                operation?.cancel()
                operation = lifecycleScope.launch {
                    accountProvider.connect(name, ::requestAuthorization)
                    localLibrary.syncFavorites()
                }
            }
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val view = DialogStreamingAccountBinding.inflate(layoutInflater)
        binding = view
        view.accountPrimary.accentColor()
        view.accountManage.accentOutlineColor()
        view.accountRefresh.accentOutlineColor()
        view.accountMore.accentOutlineColor()
        view.accountFavoriteSyncRetry.accentOutlineColor()
        view.accountPlaylists.layoutManager = LinearLayoutManager(requireContext())
        view.accountPlaylists.adapter = playlists
        view.accountRefresh.setOnClickListener {
            operation?.cancel()
            operation = lifecycleScope.launch {
                accountProvider.refreshLibrary(authorize = ::requestAuthorization)
                localLibrary.syncFavorites()
            }
        }
        view.accountFavoriteSyncRetry.setOnClickListener {
            operation?.cancel()
            operation = lifecycleScope.launch {
                accountProvider.restore(::requestAuthorization, retry = true)
                localLibrary.syncFavorites(force = true)
            }
        }
        view.accountAutomaticSync.setOnCheckedChangeListener { _, enabled ->
            if (enabled == settings.automaticFavoriteSync.value) return@setOnCheckedChangeListener
            settings.setAutomaticFavoriteSync(enabled)
            syncJob?.cancel()
            val key = accountProvider.accountState.value.accountKey
            if (!enabled) key?.let(syncScheduler::cancel)
            else syncJob = lifecycleScope.launch {
                localLibrary.schedulePendingFavoriteSync()
                localLibrary.syncFavorites()
            }
        }
        view.accountSwitch.setOnClickListener { startAccountSelection() }
        view.accountDiscardPending.setOnClickListener {
            val key = accountProvider.accountState.value.accountKey ?: return@setOnClickListener
            playlistActions?.dismiss()
            playlistActions = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.streaming_account_discard_pending)
                .setMessage(R.string.streaming_account_discard_description)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.streaming_account_discard_pending) { _, _ ->
                    operation?.cancel()
                    operation = lifecycleScope.launch {
                        try { localLibrary.discardPendingFavoriteChanges(key) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) {
                            context?.let { Toast.makeText(it, R.string.streaming_account_change_failed, Toast.LENGTH_SHORT).show() }
                        }
                    }
                }.show()
        }
        view.accountMore.setOnClickListener {
            operation?.cancel()
            operation = lifecycleScope.launch { accountProvider.refreshLibrary(more = true, authorize = ::requestAuthorization) }
        }
        view.accountDisconnect.setOnClickListener {
            operation?.cancel()
            operation = lifecycleScope.launch { accountProvider.disconnect() }
        }
        view.accountImportCancel.setOnClickListener { operation?.cancel() }
        view.accountManage.setOnClickListener {
            launchExternal(
                GmsCoreCompanion.settingsIntent(),
                GmsCoreCompanion.appDetailsIntent()
            )
        }
        collectionJob?.cancel()
        collectionJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(accountProvider.accountState, localLibrary.state, settings.automaticFavoriteSync) { account, _, _ -> account }
                    .collect(::renderAccount)
            }
        }
        return materialDialog(R.string.account_title)
            .setView(view.root)
            .setNegativeButton(R.string.account_close, null)
            .create()
            .colorButtons()
    }

    override fun onResume() {
        super.onResume()
        // AskPermissionActivity pauses this dialog. Its result resumes requestAuthorization, so
        // cancelling the owning restore here aborts authentication just after the user accepts.
        refreshJob = resumeAccountRefresh(lifecycleScope, refreshJob) {
            binding?.accountPrimary?.isEnabled = false
            localLibrary.load()
            installation = accountProvider.inspect()
            render(installation!!)
            if (installation?.state == GmsCoreState.READY) {
                accountProvider.restore(::requestAuthorization)
                localLibrary.syncFavorites()
            }
        }
    }

    private fun render(installation: GmsCoreInstallation) {
        val view = binding ?: return
        view.accountProviderStatus.text = when (installation.state) {
            GmsCoreState.READY -> installation.version?.takeIf(String::isNotBlank)?.let {
                getString(R.string.account_gmscore_ready_version, it)
            } ?: getString(R.string.account_gmscore_ready)
            GmsCoreState.NOT_INSTALLED -> getString(R.string.account_gmscore_missing)
            GmsCoreState.DISABLED -> getString(R.string.account_gmscore_disabled)
            GmsCoreState.AUTHENTICATOR_UNAVAILABLE -> getString(R.string.account_gmscore_unavailable)
            GmsCoreState.UNAVAILABLE -> getString(R.string.account_gmscore_check_failed)
        }
        view.accountManage.isVisible = installation.state == GmsCoreState.READY
        view.accountPrimary.isEnabled = !accountProvider.accountState.value.loading
        view.accountPrimary.setText(
            when (installation.state) {
                GmsCoreState.READY -> R.string.account_connect_gmscore
                GmsCoreState.DISABLED -> R.string.account_enable_gmscore
                GmsCoreState.AUTHENTICATOR_UNAVAILABLE -> R.string.account_manage_gmscore
                GmsCoreState.NOT_INSTALLED, GmsCoreState.UNAVAILABLE -> R.string.account_get_gmscore
            }
        )
        view.accountPrimary.setOnClickListener {
            when (installation.state) {
                // The chooser renews Android account visibility and lets the user replace a
                // removed/renamed account instead of retrying the stale saved name indefinitely.
                GmsCoreState.READY -> startAccountSelection()
                GmsCoreState.DISABLED -> launchExternal(GmsCoreCompanion.appDetailsIntent())
                GmsCoreState.AUTHENTICATOR_UNAVAILABLE -> launchExternal(
                    GmsCoreCompanion.settingsIntent(),
                    GmsCoreCompanion.appDetailsIntent()
                )
                GmsCoreState.NOT_INSTALLED, GmsCoreState.UNAVAILABLE ->
                    launchExternal(GmsCoreCompanion.releasesIntent())
            }
        }
        renderAccount(accountProvider.accountState.value)
    }

    private fun startAccountSelection() {
        try {
            chooseAccount.launch(AccountManager.newChooseAccountIntent(
                null, null, arrayOf(GmsCoreCompanion.ACCOUNT_TYPE),
                getString(R.string.account_choose_description), null, null, null
            ))
        } catch (_: ActivityNotFoundException) {
            showLaunchError()
        } catch (_: SecurityException) {
            showLaunchError()
        }
    }

    private suspend fun requestAuthorization(intent: Intent): Unit = suspendCancellableCoroutine { continuation ->
        authorizationContinuation = continuation
        continuation.invokeOnCancellation {
            if (authorizationContinuation === continuation) authorizationContinuation = null
        }
        if (!continuation.isActive) return@suspendCancellableCoroutine
        try {
            authorizeAccount.launch(intent)
        } catch (_: ActivityNotFoundException) {
            authorizationContinuation = null
            continuation.resumeWithException(AccountAccessException(AccountFailure.PROVIDER))
        } catch (_: SecurityException) {
            authorizationContinuation = null
            continuation.resumeWithException(AccountAccessException(AccountFailure.PROVIDER))
        }
    }

    private fun showPlaylistActions(playlist: AccountPlaylist) {
        if (accountProvider.accountState.value.loading || importing) return
        playlistActions?.dismiss()
        playlistActions = MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (playlist.kind == AccountPlaylistKind.LIKED_MUSIC) getString(R.string.account_liked_music) else playlist.title)
            .setItems(arrayOf(
                getString(R.string.retro_yt_account_open),
                getString(if (localLibrary.state.value.playlists.any {
                    it.remoteImport?.remotePlaylistId == playlist.id &&
                        it.remoteImport.accountKey == accountProvider.accountState.value.accountKey &&
                        !it.remoteImport.complete
                }) R.string.import_resume else R.string.account_import_playlist),
                getString(R.string.import_restart)
            )) { _, selected ->
                if (selected == 0) {
                    parentFragmentManager.setFragmentResult(OPEN_RESULT, bundleOf("playlistId" to playlist.id))
                    dismiss()
                } else importPlaylist(playlist, restart = selected == 2)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun importPlaylist(playlist: AccountPlaylist, restart: Boolean = false) {
        operation?.cancel()
        importing = true
        renderAccount(accountProvider.accountState.value)
        operation = lifecycleScope.launch {
            try {
                val saved = accountProvider.importPlaylist(playlist, localLibrary, ::requestAuthorization, restart) ?: return@launch
                if (saved.trackCount == 0) {
                    Toast.makeText(requireContext(), if (saved.remoteImport?.complete == true)
                        R.string.account_import_empty else R.string.import_status_failed, Toast.LENGTH_LONG).show()
                    return@launch
                }
                parentFragmentManager.setFragmentResult(IMPORTED_RESULT, bundleOf("playlistId" to saved.id))
                Toast.makeText(requireContext(), getString(
                    if (saved.remoteImport?.complete != true) R.string.account_import_paused
                    else R.string.account_import_complete,
                    saved.trackCount, saved.name
                ), Toast.LENGTH_LONG).show()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                context?.let { Toast.makeText(it, R.string.account_import_failed, Toast.LENGTH_LONG).show() }
            } finally {
                importing = false
                renderAccount(accountProvider.accountState.value)
            }
        }
    }

    private fun renderAccount(state: StreamingAccountState) {
        val view = binding ?: return
        val loading = state.loading || importing
        val progress = state.importProgress
        view.accountImportStatus.isVisible = progress != null
        progress?.let { view.accountImportStatus.text = when (it.status) {
            AccountImportStatus.RUNNING -> getString(R.string.account_import_progress, it.savedTrackCount, it.pages)
            AccountImportStatus.COMPLETE -> getString(R.string.import_status_complete, it.savedTrackCount)
            AccountImportStatus.PARTIAL -> getString(R.string.import_status_partial, it.savedTrackCount)
            AccountImportStatus.FAILED -> getString(R.string.import_status_failed)
        } }
        view.accountImportCancel.isVisible = progress?.running == true
        view.accountGuestTitle.setText(
            if (state.connected) R.string.account_connected_title else R.string.account_guest_title
        )
        view.accountGuestDescription.setText(
            if (state.connected) R.string.streaming_account_connected_sync else R.string.account_guest_description
        )
        val pending = localLibrary.state.value.pendingFavoriteChanges.filter { it.accountKey == state.accountKey }
        view.accountAutomaticSync.isVisible = state.connected || state.accountKey != null
        view.accountAutomaticSync.isChecked = settings.automaticFavoriteSync.value
        view.accountFavoriteSyncStatus.isVisible = state.connected || pending.isNotEmpty()
        view.accountFavoriteSyncRetry.isVisible = pending.isNotEmpty()
        view.accountFavoriteSyncRetry.isEnabled = !loading
        view.accountDiscardPending.isVisible = pending.isNotEmpty()
        view.accountDiscardPending.isEnabled = !loading
        view.accountFavoriteSyncStatus.text = when {
            pending.isNotEmpty() -> getString(if (pending.any { it.failure != null })
                R.string.streaming_account_sync_failed else R.string.streaming_account_sync_pending, pending.size)
            !settings.automaticFavoriteSync.value -> getString(R.string.streaming_account_sync_manual)
            else -> getString(R.string.streaming_account_sync_current)
        }
        view.accountProgress.isVisible = loading
        view.accountPrimary.isVisible = !state.connected
        view.accountPrimary.isEnabled = installation != null && !loading
        if (installation?.state == GmsCoreState.READY) view.accountPrimary.setText(
            if (state.accountKey != null) R.string.account_reconnect_gmscore else R.string.account_connect_gmscore)
        view.accountRefresh.isVisible = state.connected
        view.accountRefresh.isEnabled = !loading
        view.accountDisconnect.isVisible = state.connected || state.accountKey != null
        view.accountSwitch.isVisible = state.connected
        view.accountSwitch.isEnabled = !loading && installation?.state == GmsCoreState.READY
        val failure = state.failure ?: progress?.failure
        view.accountError.isVisible = failure != null
        failure?.let {
            view.accountError.setText(when (it) {
                AccountFailure.CANCELLED -> R.string.account_error_cancelled
                AccountFailure.PROVIDER -> R.string.account_error_provider
                AccountFailure.NETWORK -> R.string.account_error_network
                AccountFailure.TIMEOUT -> R.string.account_error_timeout
                AccountFailure.ACCESS_DENIED -> R.string.account_error_access
                AccountFailure.SESSION_EXPIRED -> R.string.account_error_expired
                AccountFailure.INVALID_RESPONSE -> R.string.account_error_response
            })
        }
        view.accountLibraryTitle.isVisible = state.connected && state.libraryLoaded
        view.accountLibraryNotice.isVisible = state.connected && state.libraryLoaded
        view.accountLibraryEmpty.isVisible = state.connected && state.libraryLoaded && state.playlists.isEmpty()
        view.accountPlaylists.isVisible = state.connected && state.playlists.isNotEmpty()
        view.accountMore.isVisible = state.connected && state.nextPageToken != null
        view.accountMore.isEnabled = !loading
        playlists.submitList(state.playlists)
    }

    private fun launchExternal(intent: Intent, fallback: Intent? = null) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            if (fallback != null) launchExternal(fallback) else showLaunchError()
        } catch (_: SecurityException) {
            if (fallback != null) launchExternal(fallback) else showLaunchError()
        }
    }

    private fun showLaunchError() {
        context?.let { Toast.makeText(it, R.string.account_launch_failed, Toast.LENGTH_LONG).show() }
    }

    override fun onDestroyView() {
        refreshJob?.cancel()
        refreshJob = null
        operation?.cancel()
        operation = null
        syncJob?.cancel()
        syncJob = null
        collectionJob?.cancel()
        collectionJob = null
        playlistActions?.dismiss()
        playlistActions = null
        binding?.accountPlaylists?.adapter = null
        binding = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "streaming_account"
        const val IMPORTED_RESULT = "streaming_account_playlist_imported"
        const val OPEN_RESULT = "streaming_account_playlist_open"
    }
}
