package com.nous.camera.next.imaging

import org.junit.Assert.*
import org.junit.Test

class ContractsTest {
    @Test fun dimensionsRejectInvalid() {
        assertThrows(IllegalArgumentException::class.java) { Dimensions(0, 5) }
        assertEquals(Int.MAX_VALUE.toLong() * Int.MAX_VALUE, Dimensions(Int.MAX_VALUE, Int.MAX_VALUE).pixels)
    }

    @Test fun raw16RespectsPaddingAndLastRow() {
        val layout = Raw16Layout(Dimensions(3, 2), 8, 2, 14)
        assertEquals(14L, layout.minimumReadableBytes)
        assertThrows(IllegalArgumentException::class.java) { Raw16Layout(Dimensions(3, 2), 8, 2, 13) }
        assertThrows(IllegalArgumentException::class.java) { Raw16Layout(Dimensions(3, 2), 5, 2, 20) }
        assertThrows(IllegalArgumentException::class.java) { Raw16Layout(Dimensions(3, 2), 8, 1, 20) }
    }

    @Test fun largeWidthCannotOverflowStrideCheck() {
        assertThrows(IllegalArgumentException::class.java) {
            Raw16Layout(Dimensions(Int.MAX_VALUE, 1), Int.MAX_VALUE, 2, Long.MAX_VALUE)
        }
    }

    @Test fun unknownMetadataIsNotReadyForDevelopment() {
        val m = FrameMetadata("0", 0, 1, TimestampSource.UNKNOWN, null, null, null, Cfa.UNKNOWN, 90, null, null)
        assertFalse(m.hasBasicRawMetadata())
        assertTrue(m.copy(cfa = Cfa.RGGB, exposureTimeNs = 1000, sensitivityIso = 100, whiteLevel = 4095).hasBasicRawMetadata())
        assertThrows(IllegalArgumentException::class.java) { m.copy(sensorOrientationDegrees = 45) }
        assertThrows(IllegalArgumentException::class.java) { m.copy(sensorTimestampNs = 0) }
    }

    @Test fun cropBounds() {
        val c = Crop(1, 1, 4, 3)
        assertTrue(c.inside(Dimensions(4, 3)))
        assertFalse(c.inside(Dimensions(3, 3)))
    }

    @Test fun budgetDoesNotOverflow() {
        val b = MemoryBudget(Long.MAX_VALUE)
        assertFalse(b.admits(Long.MAX_VALUE - 1, 2))
        assertTrue(b.admits(Long.MAX_VALUE - 1, 1))
        assertFalse(b.admits(-1, 1))
        assertFalse(b.admits(0, 0))
    }
}
