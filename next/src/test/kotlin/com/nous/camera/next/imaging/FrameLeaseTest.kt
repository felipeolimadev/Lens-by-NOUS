package com.nous.camera.next.imaging

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class FrameLeaseTest {
    private class Resource(private val fail: Boolean = false) : AutoCloseable {
        var closes = 0
        override fun close() { closes++; if (fail) error("close failed") }
    }
    @Test fun rejectsBeforeAllocation() {
        val ledger = BufferLedger(MemoryBudget(100))
        val lease = ledger.allocate(80, "capture") { Resource() }!!
        assertNull(ledger.allocate(21, "capture") { error("must not allocate") })
        assertEquals(80L, ledger.snapshot().retainedBytes)
        lease.close()
        assertEquals(BufferLedger.Snapshot(0,80,0), ledger.snapshot())
    }
    @Test fun transferInvalidatesOldOwner() {
        val ledger = BufferLedger(MemoryBudget(100))
        val resource = Resource()
        val old = ledger.allocate(40, "capture") { resource }!!
        val new = old.transfer("processor")
        old.close()
        assertFalse(old.isActive)
        assertThrows(IllegalStateException::class.java) { old.borrow { Unit } }
        assertTrue(new.isActive)
        assertEquals(0, new.borrow { it.closes })
        new.close(); new.close()
        assertEquals(1, resource.closes)
        assertEquals(0L, ledger.snapshot().retainedBytes)
    }
    @Test fun failedAllocationAndCloseReleaseReservation() {
        val ledger = BufferLedger(MemoryBudget(100))
        assertThrows(IllegalStateException::class.java) { ledger.allocate<Resource>(30, "capture") { error("allocation") } }
        assertEquals(0L, ledger.snapshot().retainedBytes)
        val lease = ledger.allocate(50, "capture") { Resource(true) }!!
        assertThrows(IllegalStateException::class.java) { lease.close() }
        lease.close()
        assertEquals(0, ledger.snapshot().active)
        assertEquals(0L, ledger.snapshot().retainedBytes)
    }
    @Test fun borrowPreventsReentrantCloseAndTransfer() {
        val ledger = BufferLedger(MemoryBudget(10))
        val lease = ledger.allocate(10, "capture") { Resource() }!!
        lease.borrow {
            assertThrows(IllegalStateException::class.java) { lease.close() }
            assertThrows(IllegalStateException::class.java) { lease.transfer("other") }
            assertThrows(IllegalStateException::class.java) { lease.borrow { Unit } }
        }
        lease.close()
    }
    @Test fun randomizedOwnershipAndAdmission() {
        val random = Random(20261210)
        val ledger = BufferLedger(MemoryBudget(1024))
        val active = mutableListOf<FrameLease<Resource>>()
        val resources = mutableListOf<Resource>()
        repeat(5000) {
            when (random.nextInt(3)) {
                0 -> ledger.allocate(random.nextLong(1, 200), "capture") {
                    Resource().also(resources::add)
                }?.let(active::add)
                1 -> if (active.isNotEmpty()) {
                    val i = random.nextInt(active.size)
                    val old = active[i]
                    active[i] = old.transfer("processing")
                    old.close()
                }
                2 -> if (active.isNotEmpty()) active.removeAt(random.nextInt(active.size)).close()
            }
            val s = ledger.snapshot()
            assertEquals(active.sumOf { it.bytes }, s.retainedBytes)
            assertEquals(active.size, s.active)
            assertTrue(s.peakBytes <= 1024)
        }
        active.forEach { it.close() }
        assertTrue(resources.all { it.closes == 1 })
        assertEquals(0L, ledger.snapshot().retainedBytes)
    }
}
