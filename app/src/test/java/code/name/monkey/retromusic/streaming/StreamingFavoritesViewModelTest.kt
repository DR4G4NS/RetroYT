package code.name.monkey.retromusic.streaming

import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class StreamingFavoritesViewModelTest {
    @Test fun dismissingThePlayerDuringDiskReadDoesNotCancelTheCommittedHeart() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val storage = object : StreamingLibraryStorage {
            @Volatile private var encoded: String? = null
            override fun read(): String? {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS)) { "Test never released storage" }
                return encoded
            }
            override fun write(encoded: String) { this.encoded = encoded }
        }
        try {
            val library = StreamingLibraryRepository(storage)
            val model = StreamingFavoritesViewModel(library).also { store.put("favorites", it) }
            val track = StreamingTrack("00000000001", "Song", "Artist", 10_000, null)
            lateinit var operation: Deferred<Unit>
            val sheet = launch {
                operation = model.toggle(track)
                operation.await()
            }
            runCurrent()
            started.await()
            sheet.cancelAndJoin()
            assertTrue(operation.isActive)
            release.countDown()
            operation.await()
            assertTrue(library.state.value.isFavorite(track.id))
            assertTrue(StreamingLibraryRepository(storage).load().isFavorite(track.id))
        } finally {
            release.countDown()
            store.clear()
            Dispatchers.resetMain()
        }
    }
}
