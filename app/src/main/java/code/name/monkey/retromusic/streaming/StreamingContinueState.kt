package code.name.monkey.retromusic.streaming

/** An empty live timeline can mean a held session, an unfinished restore, or an explicit clear. */
internal data class StreamingContinueState(val track: StreamingTrack?, val mode: Mode) {
    enum class Mode { CURRENT, RESUME, REPLAY, LOADING, NONE }

    companion object {
        fun from(currentTrack: StreamingTrack?, controllerConnected: Boolean, queueReady: Boolean,
            queueHeld: Boolean, saved: StreamingPlaybackSnapshot, recentTrack: StreamingTrack?): StreamingContinueState {
            if (currentTrack != null) return StreamingContinueState(currentTrack, Mode.CURRENT)
            val savedTrack = saved.tracks.getOrNull(saved.index)
            if (queueHeld) return StreamingContinueState(savedTrack ?: recentTrack, Mode.RESUME)
            if (!controllerConnected || !queueReady) {
                // A known session can enter the service's resume gate. History alone
                // must wait for restoration before deciding whether to start a new queue.
                return if (savedTrack != null) StreamingContinueState(savedTrack, Mode.RESUME)
                else StreamingContinueState(recentTrack, Mode.LOADING)
            }
            // A confirmed clear wins over the last disk checkpoint, which can lag the UI.
            return StreamingContinueState(recentTrack, if (recentTrack != null) Mode.REPLAY else Mode.NONE)
        }
    }
}
