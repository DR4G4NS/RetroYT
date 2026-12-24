package code.name.monkey.retromusic.streaming

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** One dispatcher and connection pool for extraction and audio, avoiding duplicate TLS handshakes. */
internal object StreamingHttpClient {
    val audio: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }
    val extractor: OkHttpClient by lazy {
        audio.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()
    }
}
