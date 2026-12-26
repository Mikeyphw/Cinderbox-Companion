package com.sdvsync.mods.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Bounded FIFO with exact-file identity; credentials are never in the observable snapshot. */
internal class NxmAdmissionQueue(private val capacity: Int = 32) {
    init { require(capacity in 1..128) }
    enum class Offer { START_WORKER, QUEUED, DUPLICATE, FULL, TRACKING_REFUSED }
    data class Identity(val modId: String, val fileId: String)
    data class Outcome(val identity: Identity, val message: String)
    data class Snapshot(val waiting: List<Identity> = emptyList(),
                        val resolving: Identity? = null,
                        val recent: List<Outcome> = emptyList())
    private val pending = ArrayDeque<NxmUriPolicy.Request>()
    private var active: NxmUriPolicy.Request? = null
    private var running = false
    private val recent = ArrayDeque<Outcome>()
    private val mutableState = MutableStateFlow(Snapshot())
    val state = mutableState.asStateFlow()

    private fun identity(request: NxmUriPolicy.Request) = Identity(request.modId, request.fileId)

    @Synchronized fun offer(request: NxmUriPolicy.Request, beforeEnqueue: () -> Boolean = { true }): Offer {
        val id = identity(request)
        if (active?.let(::identity) == id || pending.any { identity(it) == id }) {
            record(id, "Duplicate: already awaiting admission.")
            publish()
            return Offer.DUPLICATE
        }
        if (pending.size + (if (active == null) 0 else 1) >= capacity) {
            record(id, "Admission queue full; retry this file.")
            publish()
            return Offer.FULL
        }
        if (!beforeEnqueue()) {
            record(id, "Request tracking unavailable or requires attention.")
            publish()
            return Offer.TRACKING_REFUSED
        }
        pending.addLast(request)
        val result = if (running) Offer.QUEUED else {
            running = true
            Offer.START_WORKER
        }
        publish()
        return result
    }

    /** Empty observation and worker release share the same lock as offer. */
    @Synchronized fun next(): NxmUriPolicy.Request? {
        check(running && active == null)
        if (pending.isEmpty()) {
            running = false
            publish()
            return null
        }
        return pending.removeFirst().also { active = it; publish() }
    }

    @Synchronized fun finish(request: NxmUriPolicy.Request, message: String) {
        check(active === request)
        record(identity(request), message)
        active = null
        publish()
    }

    private fun record(id: Identity, message: String) {
        if (recent.size == 32) recent.removeFirst()
        recent.addLast(Outcome(id, message))
    }

    private fun publish() {
        mutableState.value = Snapshot(pending.map(::identity), active?.let(::identity), recent.toList())
    }
}
