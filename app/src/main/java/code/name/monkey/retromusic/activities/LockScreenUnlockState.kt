package code.name.monkey.retromusic.activities

/** A second swipe/back/tap must not cancel or duplicate the operating system's authentication. */
internal class LockScreenUnlockState {
    enum class Action { REQUEST_DISMISS, FINISH, WAIT }

    var isPending = false
        private set

    fun request(keyguardShowing: Boolean): Action {
        if (!keyguardShowing) return Action.FINISH
        if (isPending) return Action.WAIT
        isPending = true
        return Action.REQUEST_DISMISS
    }

    fun cancelled() {
        isPending = false
    }
}
