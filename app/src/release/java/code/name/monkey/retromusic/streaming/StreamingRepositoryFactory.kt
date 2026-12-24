package code.name.monkey.retromusic.streaming

import android.content.Context

/** Production builds contain only the real provider; debug fixture code is excluded by source set. */
object StreamingRepositoryFactory {
    @Suppress("UNUSED_PARAMETER")
    fun create(context: Context, settings: StreamingSettings): StreamingRepository =
        NewPipeStreamingRepository(settings)
}
