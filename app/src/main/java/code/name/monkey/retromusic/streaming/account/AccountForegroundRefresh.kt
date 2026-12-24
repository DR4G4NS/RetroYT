package code.name.monkey.retromusic.streaming.account

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Returning from provider consent resumes the same request; it must not cancel its owner. */
internal fun resumeAccountRefresh(
    scope: CoroutineScope,
    previous: Job?,
    refresh: suspend () -> Unit
): Job = previous?.takeIf { it.isActive } ?: scope.launch { refresh() }
