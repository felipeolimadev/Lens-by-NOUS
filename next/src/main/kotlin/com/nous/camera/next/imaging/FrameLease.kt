package com.nous.camera.next.imaging

/** Counts reserved payload bytes, not process PSS or HAL/driver allocations.
 * Admission occurs before allocation. Callers must separately budget those domains.
 */
class BufferLedger(private val budget: MemoryBudget) {
    data class Snapshot(val retainedBytes: Long, val peakBytes: Long, val active: Int)
    private var retained = 0L
    private var peak = 0L
    private var active = 0

    @Synchronized fun snapshot() = Snapshot(retained, peak, active)

    @Synchronized private fun reserve(bytes: Long): Boolean {
        if (!budget.admits(retained, bytes) || active == Int.MAX_VALUE) return false
        retained += bytes
        peak = maxOf(peak, retained)
        active++
        return true
    }

    @Synchronized internal fun release(bytes: Long) {
        check(bytes > 0 && retained >= bytes && active > 0)
        retained -= bytes
        active--
    }

    /** Takes ownership only after successful admission. If allocation throws, reservation is undone.
     * Allocator must clean up its own partial allocation if it throws.
     */
    fun <T : AutoCloseable> allocate(bytes: Long, owner: String, allocator: () -> T): FrameLease<T>? {
        require(bytes > 0 && owner.isNotBlank())
        if (!reserve(bytes)) return null
        val resource = try { allocator() } catch (t: Throwable) {
            release(bytes)
            throw t
        }
        return FrameLease.initial(resource, bytes, owner, this)
    }
}

/** One synchronous owner; use is borrowed only within the supplied callback.
 * Do not retain the resource or return its buffers from the callback. No asynchronous GPU
 * borrowing until an explicit fence-aware adapter exists. transfer invalidates old handle.
 */
class FrameLease<T : AutoCloseable> private constructor(
    private val state: Shared<T>, private val token: Long, val owner: String,
) : AutoCloseable {
    private class Shared<T : AutoCloseable>(val resource: T, val bytes: Long, val ledger: BufferLedger) {
        var token = 0L
        var closed = false
        var borrowed = false
    }

    val bytes: Long get() = state.bytes
    val isActive: Boolean get() = synchronized(state) { !state.closed && state.token == token }

    fun <R> borrow(block: (T) -> R): R = synchronized(state) {
        check(!state.closed && state.token == token && !state.borrowed) { "Lease not available" }
        state.borrowed = true
        try { block(state.resource) } finally { state.borrowed = false }
    }

    fun transfer(newOwner: String): FrameLease<T> = synchronized(state) {
        require(newOwner.isNotBlank())
        check(!state.closed && state.token == token && !state.borrowed) { "Lease not transferable" }
        check(token < Long.MAX_VALUE)
        val next = FrameLease(state, token + 1, newOwner)
        state.token++
        next
    }

    override fun close() {
        synchronized(state) {
            if (state.closed || state.token != token) return
            check(!state.borrowed) { "Cannot close during borrow" }
            state.closed = true
        }
        // No further borrows can begin. Release accounting even if resource close throws.
        try { state.resource.close() } finally { state.ledger.release(state.bytes) }
    }

    companion object {
        internal fun <T : AutoCloseable> initial(resource: T, bytes: Long, owner: String, ledger: BufferLedger) =
            FrameLease(Shared(resource, bytes, ledger), 0, owner)
    }
}
