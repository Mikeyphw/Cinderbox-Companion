package com.sdvsync.mods

/** Notification actions are capabilities scoped to a process-local transfer attempt,
 * not to the durable exact-file job alone. No controls are issued during commit. */
internal object TransferNotificationPolicy {
    enum class Action { PAUSE, RESUME, CANCEL }
    enum class Phase { TRANSFER, STOPPING, PAUSED, PROTECTED, IDLE }
    data class Target(val jobId: String, val token: String, val phase: Phase)

    fun actions(phase: Phase): Set<Action> = when (phase) {
        Phase.TRANSFER -> linkedSetOf(Action.PAUSE, Action.CANCEL)
        Phase.PAUSED -> linkedSetOf(Action.RESUME, Action.CANCEL)
        else -> emptySet()
    }
    fun permits(target: Target?, jobId: String, token: String, action: Action): Boolean =
        target != null && target.jobId == jobId && target.token == token && action in actions(target.phase)

    fun promoted(phase: Phase): Boolean = phase == Phase.TRANSFER || phase == Phase.PROTECTED
}
