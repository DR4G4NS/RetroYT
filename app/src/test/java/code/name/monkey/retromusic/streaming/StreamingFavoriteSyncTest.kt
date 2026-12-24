package code.name.monkey.retromusic.streaming

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class StreamingFavoriteSyncTest {
    @Test fun reopenedFavoriteSurvivesGuestModeAccountAcknowledgementAndRemoteRefresh() = runBlocking {
        for (signedIn in listOf(false, true)) {
            val storage = MemoryStorage()
            val account = FakeAccount().apply { if (!signedIn) selectedAccountKey = null }
            val repository = StreamingLibraryRepository(storage, favoriteAccount = account)
            assertTrue(repository.toggleFavorite(track))
            val reopened = StreamingLibraryRepository(storage, favoriteAccount = account)
            assertTrue(reopened.load().isFavorite(track.id))
            // A remote refresh without this track is additive; it cannot revoke the
            // user's local decision, even after the server acknowledged the pending like.
            reopened.mergeYouTubeFavorites(emptyList(), "a".repeat(64))
            reopened.syncFavorites()
            assertTrue(StreamingLibraryRepository(storage).load().isFavorite(track.id))
            assertEquals(if (signedIn) listOf(track.id to true) else emptyList<Pair<String, Boolean>>(), account.requests)
            assertTrue(reopened.state.value.pendingFavoriteChanges.isEmpty())
        }
    }

    @Test fun guestHeartsKeepPendingIntentsForEveryAccountAndReconnectSyncsTheOriginalIntent() = runBlocking {
        val account = FakeAccount()
        val storage = MemoryStorage()
        val repository = StreamingLibraryRepository(storage, favoriteAccount = account)
        repository.setFavorite(track, true, syncImmediately = false)
        account.selectedAccountKey = "b".repeat(64)
        repository.setFavorite(track, false, syncImmediately = false)
        val pending = repository.state.value.pendingFavoriteChanges
        account.selectedAccountKey = null
        repository.toggleFavorite(track)
        repository.setFavorite(track, false)
        assertEquals(pending, repository.state.value.pendingFavoriteChanges)
        assertEquals(pending, StreamingLibraryRepository(storage).load().pendingFavoriteChanges)
        assertTrue(account.requests.isEmpty())
        account.selectedAccountKey = "a".repeat(64)
        repository.syncFavorites()
        assertEquals(listOf(track.id to true), account.requests)
        assertEquals("b".repeat(64), repository.state.value.pendingFavoriteChanges.single().accountKey)
    }

    @Test fun discardReschedulesANewerHeartWhoseWorkerWasCancelledWithTheOldChanges() = runBlocking {
        assertDiscardScheduleRace(automatic = true)
    }

    @Test fun discardDoesNotResumeAutomaticWorkWhenANewerHeartArrivesUnderManualPolicy() = runBlocking {
        assertDiscardScheduleRace(automatic = false)
    }

    private suspend fun assertDiscardScheduleRace(automatic: Boolean) {
        val storage = MemoryStorage()
        val account = FakeAccount()
        val events = ArrayList<String>()
        var queued = false
        lateinit var repository: StreamingLibraryRepository
        val scheduler = object : StreamingFavoriteSyncScheduler {
            override fun schedule(accountKey: String) {
                assertEquals(account.selectedAccountKey, accountKey)
                events.add("schedule")
                queued = true
            }

            override fun cancel(accountKey: String) {
                events.add("cancel")
                // A download/local heart can commit after the discard captures its cutoff,
                // then its newly scheduled work is removed by this same account cancellation.
                runBlocking { repository.setFavorite(track, false, syncImmediately = false) }
                events.add("cancelled")
                queued = false
            }
        }
        repository = StreamingLibraryRepository(storage, favoriteAccount = account,
            favoriteSyncScheduler = scheduler, automaticFavoriteSync = { automatic })
        repository.setFavorite(track, true, syncImmediately = false)
        val discardedRevision = repository.state.value.pendingFavoriteChanges.single().revision
        events.clear()

        repository.discardPendingFavoriteChanges(requireNotNull(account.selectedAccountKey))

        val pending = repository.state.value.pendingFavoriteChanges.single()
        assertEquals(track.id, pending.videoId)
        assertFalse(pending.favorite)
        assertTrue(pending.revision > discardedRevision)
        assertFalse(repository.state.value.isFavorite(track.id))
        assertEquals(automatic, queued)
        assertEquals(if (automatic) listOf("cancel", "schedule", "cancelled", "schedule")
            else listOf("cancel", "cancelled"), events)
        assertTrue(account.requests.isEmpty())
        assertEquals(pending, StreamingLibraryRepository(storage).load().pendingFavoriteChanges.single())
    }

    @Test fun discardPreventsRemainingUploadsWhileAnEarlierRequestFinishes() = runBlocking {
        val account = FakeAccount()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var automatic = false
        val scheduler = object : StreamingFavoriteSyncScheduler {
            override fun schedule(accountKey: String) { }
            override fun cancel(accountKey: String) { cancelled.complete(Unit) }
        }
        account.request = { _, _ -> started.complete(Unit); release.await(); null }
        val repository = StreamingLibraryRepository(MemoryStorage(), favoriteAccount = account,
            favoriteSyncScheduler = scheduler, automaticFavoriteSync = { automatic })
        repository.setFavorite(track, true)
        repository.setFavorite(track.copy(id = "00000000002"), true)
        automatic = true
        val active = async { repository.syncFavorites() }
        started.await()
        val discard = async { repository.discardPendingFavoriteChanges("a".repeat(64)) }
        cancelled.await()
        release.complete(Unit)
        active.await()
        discard.await()
        assertEquals(1, account.requests.size)
        assertTrue(repository.state.value.pendingFavoriteChanges.isEmpty())
        assertTrue(repository.state.value.isFavorite(track.id))
    }

    @Test fun anOldAccountWorkerCannotSyncANewAccountAfterWaitingForTheMutex() = runBlocking {
        val account = FakeAccount()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        account.request = { _, _ -> started.complete(Unit); release.await(); null }
        val repository = StreamingLibraryRepository(MemoryStorage(), favoriteAccount = account)
        repository.setFavorite(track, true, syncImmediately = false)
        val active = async { repository.syncFavorites() }
        started.await()
        val oldWorker = async { repository.syncFavorites(expectedAccountKey = "a".repeat(64)) }
        account.selectedAccountKey = "b".repeat(64)
        repository.setFavorite(track.copy(id = "00000000002"), true, syncImmediately = false)
        release.complete(Unit)
        active.await()
        oldWorker.await()
        assertEquals(1, account.requests.size)
        assertEquals("b".repeat(64), repository.state.value.pendingFavoriteChanges.single().accountKey)
    }

    @Test fun discardStopsTheNextUploadAndPreservesChangesMadeAfterTheRequest() = runBlocking {
        val account = FakeAccount()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var automatic = false
        val scheduler = object : StreamingFavoriteSyncScheduler {
            override fun schedule(accountKey: String) { }
            override fun cancel(accountKey: String) { cancelled.complete(Unit) }
        }
        account.request = { _, _ -> started.complete(Unit); release.await(); null }
        val repository = StreamingLibraryRepository(MemoryStorage(), favoriteAccount = account,
            favoriteSyncScheduler = scheduler, automaticFavoriteSync = { automatic })
        repository.setFavorite(track, true)
        repository.setFavorite(track.copy(id = "00000000002"), true)
        val active = async { repository.syncFavorites(maxChanges = 1, force = true) }
        started.await()
        val discard = async { repository.discardPendingFavoriteChanges("a".repeat(64)) }
        cancelled.await()
        repository.setFavorite(track, false, syncImmediately = false)
        release.complete(Unit)
        active.await()
        discard.await()
        assertEquals(1, account.requests.size)
        val pending = repository.state.value.pendingFavoriteChanges.single()
        assertEquals(track.id, pending.videoId)
        assertFalse(pending.favorite)
        assertTrue(pending.revision > 2)
        assertFalse(repository.state.value.isFavorite(track.id))
    }

    @Test fun pausingAutomaticSyncKeepsDurableChangesAndManualSyncStillWorks() = runBlocking {
        val storage = MemoryStorage()
        val account = FakeAccount()
        var automatic = false
        val repository = StreamingLibraryRepository(storage, favoriteAccount = account,
            automaticFavoriteSync = { automatic })
        repository.setFavorite(track, true)
        repository.syncFavorites()
        assertTrue(account.requests.isEmpty())
        assertEquals(1, StreamingLibraryCodec.decode(storage.encoded!!)!!.pendingFavoriteChanges.size)
        repository.syncFavorites(force = true)
        assertEquals(listOf(track.id to true), account.requests)
        assertTrue(repository.state.value.pendingFavoriteChanges.isEmpty())
        repository.setFavorite(track, false)
        automatic = true
        repository.syncFavorites()
        assertEquals(listOf(true, false), account.requests.map { it.second })
    }

    @Test fun pausingDuringABatchStopsBeforeTheNextRequest() = runBlocking {
        val account = FakeAccount()
        var automatic = true
        val storage = MemoryStorage().apply { encoded = StreamingLibraryCodec.encode(StreamingLibrarySnapshot(
            pendingFavoriteChanges = listOf(
                StreamingFavoriteChange("00000000002", "a".repeat(64), true, 2),
                StreamingFavoriteChange(track.id, "a".repeat(64), true, 1)))) }
        account.request = { _, _ -> automatic = false; null }
        val repository = StreamingLibraryRepository(storage, favoriteAccount = account,
            automaticFavoriteSync = { automatic })
        repository.syncFavorites()
        assertEquals(1, account.requests.size)
        assertEquals("00000000002", repository.state.value.pendingFavoriteChanges.single().videoId)
    }

    @Test fun discardingOnlyTheSelectedAccountsPendingChangesKeepsLocalHearts() = runBlocking {
        val storage = MemoryStorage()
        val account = FakeAccount()
        val repository = StreamingLibraryRepository(storage, favoriteAccount = account,
            automaticFavoriteSync = { false })
        repository.setFavorite(track, true)
        account.selectedAccountKey = "b".repeat(64)
        repository.setFavorite(track.copy(id = "00000000002"), true)
        repository.discardPendingFavoriteChanges("a".repeat(64))
        assertTrue(repository.state.value.isFavorite(track.id))
        assertEquals("b".repeat(64), repository.state.value.pendingFavoriteChanges.single().accountKey)
        assertTrue(account.requests.isEmpty())
        assertEquals(repository.state.value.pendingFavoriteChanges,
            StreamingLibraryRepository(storage).load().pendingFavoriteChanges)
    }

    @Test fun likeAndUnlikeReachTheSelectedAccountOnlyAfterLocalCommit() = runBlocking {
        val storage = MemoryStorage()
        val account = FakeAccount()
        val repository = StreamingLibraryRepository(storage, favoriteAccount = account)
        account.request = { id, favorite ->
            assertEquals(favorite, StreamingLibraryCodec.decode(storage.encoded!!)!!.isFavorite(id))
            null
        }
        assertTrue(repository.toggleFavorite(track))
        assertFalse(repository.toggleFavorite(track))
        assertEquals(listOf(true, false), account.requests.map { it.second })
        assertTrue(repository.state.value.pendingFavoriteChanges.isEmpty())
    }

    @Test fun failedUnlikeSurvivesRestartAndRetriesWithoutRestoringTheHeart() = runBlocking {
        val storage = MemoryStorage()
        val account = FakeAccount()
        val repository = StreamingLibraryRepository(storage, favoriteAccount = account)
        repository.setFavorite(track, true)
        account.request = { _, _ -> StreamingFavoriteSyncFailure.NETWORK }
        repository.setFavorite(track, false)
        assertFalse(repository.state.value.isFavorite(track.id))
        assertEquals(StreamingFavoriteSyncFailure.NETWORK, repository.state.value.pendingFavoriteChanges.single().failure)
        account.request = { _, _ -> null }
        val reopened = StreamingLibraryRepository(storage, favoriteAccount = account)
        reopened.syncFavorites()
        assertFalse(reopened.state.value.isFavorite(track.id))
        assertTrue(reopened.state.value.pendingFavoriteChanges.isEmpty())
        assertFalse(account.requests.last().second)
    }

    @Test fun cancelledRequestRemainsPendingForAnIdempotentRetry() = runBlocking {
        val account = FakeAccount()
        val started = CompletableDeferred<Unit>()
        val waiting = CompletableDeferred<Unit>()
        account.request = { _, _ -> started.complete(Unit); waiting.await(); null }
        val repository = StreamingLibraryRepository(MemoryStorage(), favoriteAccount = account)
        val operation = async { repository.toggleFavorite(track) }
        started.await()
        operation.cancelAndJoin()
        assertTrue(repository.state.value.isFavorite(track.id))
        assertEquals(1, repository.state.value.pendingFavoriteChanges.size)
        account.request = { _, _ -> null }
        repository.syncFavorites()
        assertTrue(repository.state.value.pendingFavoriteChanges.isEmpty())
    }

    @Test fun anOldLikeConfirmationCannotClearANewerUnlike() = runBlocking {
        val account = FakeAccount()
        val likeStarted = CompletableDeferred<Unit>()
        val releaseLike = CompletableDeferred<Unit>()
        val unlikeStarted = CompletableDeferred<Unit>()
        val releaseUnlike = CompletableDeferred<Unit>()
        account.request = { _, favorite ->
            if (favorite) { likeStarted.complete(Unit); releaseLike.await() }
            else { unlikeStarted.complete(Unit); releaseUnlike.await() }
            null
        }
        val repository = StreamingLibraryRepository(MemoryStorage(), favoriteAccount = account)
        val like = async { repository.toggleFavorite(track) }
        likeStarted.await()
        val unlike = async { repository.toggleFavorite(track) }
        repository.state.collectUntil { !it.isFavorite(track.id) }
        releaseLike.complete(Unit)
        unlikeStarted.await()
        assertFalse(repository.state.value.pendingFavoriteChanges.single().favorite)
        releaseUnlike.complete(Unit)
        like.await()
        unlike.await()
        assertFalse(repository.state.value.isFavorite(track.id))
        assertTrue(repository.state.value.pendingFavoriteChanges.isEmpty())
        assertEquals(listOf(true, false), account.requests.map { it.second })
    }

    @Test fun switchingAccountsCannotSendOldPendingLikesToTheNewAccount() = runBlocking {
        val account = FakeAccount()
        account.request = { _, _ -> StreamingFavoriteSyncFailure.NETWORK }
        val repository = StreamingLibraryRepository(MemoryStorage(), favoriteAccount = account)
        repository.setFavorite(track, true)
        account.selectedAccountKey = "b".repeat(64)
        repository.syncFavorites()
        assertEquals(1, account.requests.size)
        assertEquals("a".repeat(64), repository.state.value.pendingFavoriteChanges.single().accountKey)
        account.selectedAccountKey = "a".repeat(64)
        account.request = { _, _ -> null }
        repository.syncFavorites()
        assertEquals(2, account.requests.size)
        assertTrue(repository.state.value.pendingFavoriteChanges.isEmpty())
    }

    @Test fun failedLocalWriteNeverChangesYouTube() = runBlocking {
        val account = FakeAccount()
        val storage = MemoryStorage().apply { failWrites = true }
        val repository = StreamingLibraryRepository(storage, favoriteAccount = account)
        try { repository.toggleFavorite(track); fail("Expected storage failure") } catch (_: IOException) { }
        assertTrue(account.requests.isEmpty())
        assertFalse(repository.state.value.isFavorite(track.id))
    }

    @Test fun expiredLoginAndPlaylistImportCannotErasePendingFavoriteChanges() = runBlocking {
        val storage = MemoryStorage()
        val account = FakeAccount()
        account.request = { _, _ -> StreamingFavoriteSyncFailure.SESSION_EXPIRED }
        val repository = StreamingLibraryRepository(storage, favoriteAccount = account)
        repository.setFavorite(track, true)
        val pending = repository.state.value.pendingFavoriteChanges.single()
        account.selectedAccountKey = null
        repository.syncFavorites()
        val imported = repository.beginRemoteImport("Saved YouTube list", "PL_import", pending.accountKey)
        repository.appendRemoteImportPage(imported.id, listOf(track), null)
        assertEquals(listOf(pending), repository.state.value.pendingFavoriteChanges)
        assertEquals(listOf(pending), StreamingLibraryRepository(storage).load().pendingFavoriteChanges)
        account.selectedAccountKey = pending.accountKey
        account.request = { _, _ -> null }
        repository.syncFavorites()
        assertTrue(repository.state.value.pendingFavoriteChanges.isEmpty())
        assertTrue(repository.state.value.isFavorite(track.id))
    }

    @Test fun aPermanentFailureDoesNotBlockOtherLikesOrRetryItselfWithinTheBatch() = runBlocking {
        val other = track.copy(id = "00000000002")
        for (reason in listOf(StreamingFavoriteSyncFailure.ACCESS_DENIED, StreamingFavoriteSyncFailure.INVALID_RESPONSE)) {
            val storage = MemoryStorage().apply { encoded = StreamingLibraryCodec.encode(StreamingLibrarySnapshot(
                favorites = listOf(track, other), pendingFavoriteChanges = listOf(
                    StreamingFavoriteChange(other.id, "a".repeat(64), true, 2),
                    StreamingFavoriteChange(track.id, "a".repeat(64), true, 1)
                ))) }
            val account = FakeAccount().apply { request = { id, _ -> if (id == track.id) reason else null } }
            val repository = StreamingLibraryRepository(storage, favoriteAccount = account)
            repository.syncFavorites()
            assertEquals(listOf(track.id, other.id), account.requests.map { it.first })
            assertEquals(reason, repository.state.value.pendingFavoriteChanges.single().failure)
            repository.syncFavorites(retryPermanentFailures = false)
            assertEquals(2, account.requests.size)
            repository.syncFavorites()
            assertEquals(3, account.requests.size) // Explicit user retry tries the blocked item once.
        }
    }

    @Test fun aGlobalNetworkFailureStopsTheBatchUntilTheConnectionRecovers() = runBlocking {
        val storage = MemoryStorage().apply { encoded = StreamingLibraryCodec.encode(StreamingLibrarySnapshot(
            pendingFavoriteChanges = listOf(
                StreamingFavoriteChange("00000000002", "a".repeat(64), true, 2),
                StreamingFavoriteChange(track.id, "a".repeat(64), true, 1)
            ))) }
        val account = FakeAccount().apply { request = { _, _ -> StreamingFavoriteSyncFailure.NETWORK } }
        val repository = StreamingLibraryRepository(storage, favoriteAccount = account)
        repository.syncFavorites()
        assertEquals(listOf(track.id), account.requests.map { it.first })
        assertEquals(2, repository.state.value.pendingFavoriteChanges.size)
        account.request = { _, _ -> null }
        repository.syncFavorites(retryPermanentFailures = false)
        assertTrue(repository.state.value.pendingFavoriteChanges.isEmpty())
    }

    @Test fun backgroundPolicyIgnoresPermanentFailuresAndOtherAccounts() {
        val accountKey = "a".repeat(64)
        val permanent = StreamingFavoriteChange(track.id, accountKey, true, 1, StreamingFavoriteSyncFailure.ACCESS_DENIED)
        assertFalse(favoriteChangesNeedBackgroundSync(listOf(permanent), accountKey))
        assertFalse(favoriteChangesNeedBackgroundSync(listOf(permanent.copy(failure = null)), "b".repeat(64)))
        assertTrue(favoriteChangesNeedBackgroundSync(listOf(permanent.copy(failure = null)), accountKey))
        assertTrue(favoriteChangesNeedBackgroundSync(listOf(permanent.copy(failure = StreamingFavoriteSyncFailure.NETWORK)), accountKey))
    }

    @Test fun backgroundWorkIsEnqueuedAfterCommitAndStartupRecoversTheSameIntent() = runBlocking {
        val storage = MemoryStorage()
        val account = FakeAccount().apply { request = { _, _ -> StreamingFavoriteSyncFailure.NETWORK } }
        val scheduled = ArrayList<String>()
        val scheduler = object : StreamingFavoriteSyncScheduler {
            override fun schedule(accountKey: String) {
                assertEquals(accountKey, StreamingLibraryCodec.decode(storage.encoded!!)!!.pendingFavoriteChanges.single().accountKey)
                scheduled.add(accountKey)
            }
            override fun cancel(accountKey: String) { }
        }
        val repository = StreamingLibraryRepository(storage, favoriteAccount = account, favoriteSyncScheduler = scheduler)
        repository.setFavorite(track, true)
        assertEquals(listOf(account.selectedAccountKey), scheduled)
        val reopened = StreamingLibraryRepository(storage, favoriteSyncScheduler = scheduler)
        reopened.schedulePendingFavoriteSync()
        assertEquals(listOf(account.selectedAccountKey, account.selectedAccountKey), scheduled)
    }

    @Test fun importingRemoteLikesDoesNotWriteAndCannotResurrectAPendingUnlike() = runBlocking {
        val account = FakeAccount()
        val repository = StreamingLibraryRepository(MemoryStorage(), favoriteAccount = account)
        repository.mergeYouTubeFavorites(listOf(track), account.selectedAccountKey!!)
        assertTrue(repository.state.value.isFavorite(track.id))
        assertTrue(account.requests.isEmpty())
        account.request = { _, _ -> StreamingFavoriteSyncFailure.NETWORK }
        repository.setFavorite(track, false)
        repository.mergeYouTubeFavorites(listOf(track), account.selectedAccountKey!!)
        assertFalse(repository.state.value.isFavorite(track.id))
        assertEquals(1, account.requests.size)
    }

    @Test fun codecRejectsInvalidAccountKeysIdsAndNonBooleanDesiredStates() {
        val source = """{"version":1,"pendingFavoriteChanges":[
            {"videoId":"00000000001","accountKey":"${"a".repeat(64)}","favorite":false,"revision":7,"failure":"NETWORK"},
            {"videoId":"00000000001","accountKey":"${"a".repeat(64)}","favorite":true,"revision":8},
            {"videoId":"bad","accountKey":"${"a".repeat(64)}","favorite":true,"revision":9},
            {"videoId":"00000000002","accountKey":"untrusted","favorite":true,"revision":10},
            {"videoId":"00000000003","accountKey":"${"a".repeat(64)}","favorite":"true","revision":11}
        ]}"""
        val decoded = StreamingLibraryCodec.decode(source)!!
        assertEquals(listOf(StreamingFavoriteChange(track.id, "a".repeat(64), false, 7,
            StreamingFavoriteSyncFailure.NETWORK)), decoded.pendingFavoriteChanges)
        assertEquals(decoded, StreamingLibraryCodec.decode(StreamingLibraryCodec.encode(decoded)))
    }

    private class FakeAccount : StreamingFavoriteAccount {
        override var selectedAccountKey: String? = "a".repeat(64)
        val requests = ArrayList<Pair<String, Boolean>>()
        var request: suspend (String, Boolean) -> StreamingFavoriteSyncFailure? = { _, _ -> null }
        override suspend fun setYouTubeFavorite(videoId: String, favorite: Boolean, accountKey: String): StreamingFavoriteSyncFailure? {
            assertEquals(selectedAccountKey, accountKey)
            requests.add(videoId to favorite)
            return request(videoId, favorite)
        }
    }

    private class MemoryStorage : StreamingLibraryStorage {
        var encoded: String? = null
        var failWrites = false
        override fun read(): String? = encoded
        override fun write(encoded: String) {
            if (failWrites) throw IOException("Full disk")
            this.encoded = encoded
        }
    }

    private suspend fun kotlinx.coroutines.flow.StateFlow<StreamingLibrarySnapshot>.collectUntil(
        predicate: (StreamingLibrarySnapshot) -> Boolean
    ) = first(predicate)

    private val track = StreamingTrack("00000000001", "Song", "Artist", 10_000, null)
}
