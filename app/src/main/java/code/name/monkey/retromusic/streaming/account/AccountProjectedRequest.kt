package code.name.monkey.retromusic.streaming.account

import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/** Remember an unsupported projection for this account client, including subsequent pages. */
internal class AccountProjectedRequests {
    private val unsupported = ConcurrentHashMap.newKeySet<String>()

    suspend fun <T> request(url: HttpUrl, request: suspend (HttpUrl) -> T): T {
        val fields = url.queryParameter("fields") ?: return request(url)
        val key = "${url.host}${url.encodedPath}:$fields"
        val unprojected = url.newBuilder().removeAllQueryParameters("fields").build()
        if (key in unsupported) return request(unprojected)
        return try {
            request(url)
        } catch (failure: AccountAccessException) {
            if (!failure.rejectedProjection) throw failure
            unsupported.add(key)
            request(unprojected)
        }
    }
}
