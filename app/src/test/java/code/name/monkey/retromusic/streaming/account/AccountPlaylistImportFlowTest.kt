package code.name.monkey.retromusic.streaming.account

import code.name.monkey.retromusic.streaming.StreamingTrack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AccountPlaylistImportFlowTest {
    @Test fun importStatusDistinguishesSuccessPartialFailureAndAnEmptyFailure() {
        assertEquals(AccountImportStatus.COMPLETE, AccountImportProgress("PL_test", complete = true).status)
        assertEquals(AccountImportStatus.PARTIAL, AccountImportProgress("PL_test", savedTrackCount = 20,
            pages = 1, failure = AccountFailure.NETWORK).status)
        assertEquals(AccountImportStatus.FAILED, AccountImportProgress("PL_test", failure = AccountFailure.NETWORK).status)
        assertEquals(AccountImportStatus.RUNNING, AccountImportProgress("PL_test", savedTrackCount = 20,
            pages = 1, running = true).status)
    }

    @Test fun preservesTwentyValidTracksWhenOnlyTheSecondPageIsInvalid() = runBlocking {
        val first = (0 until 20).map(::track)
        val tokens = mutableListOf<String?>()
        val result = readAccountPlaylistImport { token ->
            tokens.add(token)
            if (token == null) AccountPlaylistTracksPage(first, "PAGE_TWO")
            else throw AccountAccessException(AccountFailure.INVALID_RESPONSE)
        }
        assertEquals(first, result.tracks)
        assertTrue(result.truncated)
        assertEquals(listOf(null, "PAGE_TWO"), tokens)
    }

    @Test fun neverConvertsFirstPageErrorsOrEmptyPriorPagesIntoSuccessfulImports() = runBlocking {
        val error = AccountAccessException(AccountFailure.INVALID_RESPONSE)
        assertSame(error, captureFailure { readAccountPlaylistImport { throw error } })
        var calls = 0
        assertSame(error, captureFailure {
            readAccountPlaylistImport {
                calls++
                if (calls == 1) AccountPlaylistTracksPage(emptyList(), "PAGE_TWO") else throw error
            }
        })
        assertEquals(2, calls)
    }

    @Test fun propagatesAllOtherSecondPageAccountFailures() = runBlocking {
        for (failure in AccountFailure.entries.filter { it != AccountFailure.INVALID_RESPONSE }) {
            val error = AccountAccessException(failure)
            var calls = 0
            assertSame(error, captureFailure {
                readAccountPlaylistImport {
                    calls++
                    if (calls == 1) AccountPlaylistTracksPage(listOf(track(0)), "PAGE_TWO") else throw error
                }
            })
            assertEquals(2, calls)
        }
    }

    @Test fun propagatesUnexpectedSecondPageExceptions() = runBlocking {
        val error = IOException("Synthetic network failure")
        var calls = 0
        assertSame(error, captureFailure {
            readAccountPlaylistImport {
                calls++
                if (calls == 1) AccountPlaylistTracksPage(listOf(track(0)), "PAGE_TWO") else throw error
            }
        })
    }

    @Test fun callerCancellationCancelsTheSecondRequestWithoutReturningPartialSuccess() = runBlocking {
        val secondRequestStarted = CompletableDeferred<Unit>()
        var requestCancelled = false
        var result: AccountPlaylistImport? = null
        val job = launch {
            result = readAccountPlaylistImport { token ->
                if (token == null) AccountPlaylistTracksPage(listOf(track(0)), "PAGE_TWO") else {
                    secondRequestStarted.complete(Unit)
                    try { awaitCancellation() } finally { requestCancelled = true }
                }
            }
        }
        withTimeout(1_000) { secondRequestStarted.await() }
        job.cancelAndJoin()
        assertTrue(requestCancelled)
        assertNull(result)
    }

    @Test fun mergesNormalPagesInOrderDeduplicatesAndReportsCompleteResults() = runBlocking {
        var calls = 0
        val result = readAccountPlaylistImport {
            calls++
            if (calls == 1) AccountPlaylistTracksPage((0 until 20).map(::track), "PAGE_TWO")
            else AccountPlaylistTracksPage((10 until 30).map(::track), null)
        }
        assertEquals((0 until 30).map(::track), result.tracks)
        assertFalse(result.truncated)
        assertEquals(2, calls)
    }

    @Test fun exactlyOneHundredUniqueTracksAcrossOverlappingPagesAreComplete() = runBlocking {
        var calls = 0
        val result = readAccountPlaylistImport {
            calls++
            if (calls == 1) AccountPlaylistTracksPage((0 until 60).map(::track), "PAGE_TWO")
            else AccountPlaylistTracksPage((40 until 100).map(::track), null)
        }
        assertEquals((0 until 100).map(::track), result.tracks)
        assertFalse(result.truncated)
        assertEquals(2, calls)
    }

    @Test fun respectsExplicitPageTruncationWithoutRequestingMore() = runBlocking {
        var calls = 0
        val result = readAccountPlaylistImport {
            calls++
            AccountPlaylistTracksPage((0 until 20).map(::track), "PAGE_TWO", truncated = true)
        }
        assertEquals(20, result.tracks.size)
        assertTrue(result.truncated)
        assertEquals(1, calls)
    }

    @Test fun capsCombinedImportsAtOneHundredTracksAndTwoRequests() = runBlocking {
        var calls = 0
        val result = readAccountPlaylistImport {
            calls++
            if (calls == 1) AccountPlaylistTracksPage((0 until 60).map(::track), "PAGE_TWO")
            else AccountPlaylistTracksPage((60 until 120).map(::track), "PAGE_THREE")
        }
        assertEquals((0 until 100).map(::track), result.tracks)
        assertTrue(result.truncated)
        assertEquals(2, calls)
    }

    @Test fun stopsAtTheExistingFirstPageTrackLimitAndDistinguishesRemainingPagination() = runBlocking {
        for (next in listOf(null, "PAGE_TWO")) {
            var calls = 0
            val result = readAccountPlaylistImport {
                calls++
                AccountPlaylistTracksPage((0 until 100).map(::track), next)
            }
            assertEquals(100, result.tracks.size)
            assertEquals(next != null, result.truncated)
            assertEquals(1, calls)
        }
    }

    @Test fun remainingPaginationMarksShortImportsAsTruncatedAfterTwoPages() = runBlocking {
        var calls = 0
        val result = readAccountPlaylistImport {
            calls++
            AccountPlaylistTracksPage(listOf(track(calls)), "MORE")
        }
        assertEquals(listOf(track(1), track(2)), result.tracks)
        assertTrue(result.truncated)
        assertEquals(2, calls)
    }

    private suspend fun captureFailure(block: suspend () -> Any): Throwable {
        try { block() } catch (error: Throwable) { return error }
        fail("Expected the original failure to propagate")
        throw AssertionError("Unreachable")
    }

    private fun track(index: Int) = StreamingTrack("%011d".format(index), "Song $index", "Artist $index", 120_000, null)
}
