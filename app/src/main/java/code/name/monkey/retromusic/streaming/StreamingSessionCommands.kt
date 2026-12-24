package code.name.monkey.retromusic.streaming

import android.os.Bundle
import androidx.media3.session.SessionCommand

object StreamingSessionCommands {
    val SET_QUALITY = SessionCommand("streaming.SET_QUALITY", Bundle.EMPTY)
    val SET_SLEEP_TIMER = SessionCommand("streaming.SET_SLEEP_TIMER", Bundle.EMPTY)
    val CLEAR_CACHE = SessionCommand("streaming.CLEAR_CACHE", Bundle.EMPTY)
    val GET_DETAILS = SessionCommand("streaming.GET_DETAILS", Bundle.EMPTY)
    val SET_SHUFFLE_MODE = SessionCommand("streaming.SET_SHUFFLE_MODE", Bundle.EMPTY)
    val RETRY_QUEUE_FEED = SessionCommand("streaming.RETRY_QUEUE_FEED", Bundle.EMPTY)
    val SET_VIDEO_ENABLED = SessionCommand("streaming.SET_VIDEO_ENABLED", Bundle.EMPTY)
    val MOVE_QUEUE_ENTRY = SessionCommand("streaming.MOVE_QUEUE_ENTRY", Bundle.EMPTY)
    val REMOVE_QUEUE_ENTRY = SessionCommand("streaming.REMOVE_QUEUE_ENTRY", Bundle.EMPTY)
    val RESTORE_QUEUE_ENTRY = SessionCommand("streaming.RESTORE_QUEUE_ENTRY", Bundle.EMPTY)
    val PLAY_QUEUE_ENTRY = SessionCommand("streaming.PLAY_QUEUE_ENTRY", Bundle.EMPTY)

    const val KEY_QUALITY = "quality"
    const val KEY_EFFECTIVE_QUALITY = "effective_quality"
    const val KEY_BITRATE_KBPS = "bitrate_kbps"
    const val KEY_MIME_TYPE = "mime_type"
    const val KEY_CODEC = "codec"
    const val KEY_AUDIO_SESSION_ID = "audio_session_id"
    const val KEY_SLEEP_AT = "sleep_at"
    const val KEY_SLEEP_MINUTES = "sleep_minutes"
    const val KEY_SHUFFLE_MODE = "shuffle_mode"
    const val KEY_QUEUE_FEED = "queue_feed"
    const val KEY_QUEUE_FEED_LOADING = "queue_feed_loading"
    const val KEY_QUEUE_FEED_FAILED = "queue_feed_failed"
    const val KEY_QUEUE_FEED_CHANGED = "queue_feed_changed"
    const val KEY_VIDEO_ENABLED = "video_enabled"
    const val KEY_VIDEO_FAILED = "video_failed"
    const val KEY_QUEUE_ORDER = "queue_order"
    const val KEY_QUEUE_READY = "queue_ready"
    const val KEY_QUEUE_HELD = "queue_held"
    const val KEY_ENTRY_ID = "entry_id"
    const val KEY_TARGET_ENTRY_ID = "target_entry_id"
    const val KEY_UNDO_TOKEN = "undo_token"
}
