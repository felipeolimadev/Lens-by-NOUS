package com.nous.camera.next.capture

import org.junit.Assert.*
import org.junit.Test

class GuidedProtocolTest {
    @Test fun exactSceneAndStressCounts() {
        assertEquals(100,GuidedProtocol.steps.size)
        assertEquals(20,GuidedProtocol.steps.count { !it.stress })
        assertEquals(10,GuidedProtocol.steps.count { it.orientation == "portrait" })
        assertEquals(10,GuidedProtocol.steps.count { it.orientation == "landscape" })
        assertEquals(100,GuidedProtocol.steps.map { it.id }.toSet().size)
    }
    @Test fun resumeAndNoDuplicateProgress() {
        val first=GuidedProtocol.steps.first()
        assertEquals(first,GuidedProtocol.next(emptySet()))
        assertEquals(GuidedProtocol.steps[1],GuidedProtocol.next(setOf(first.id)))
        assertNull(GuidedProtocol.next(GuidedProtocol.steps.map { it.id }.toSet()))
    }
    @Test fun percentilesUseNearestRankAndEmptyIsUnknown() {
        assertNull(GuidedProtocol.percentile(emptyList(),0.95))
        assertEquals(3.0,GuidedProtocol.percentile(listOf(3.0,1.0,2.0),0.95)!!,0.0)
    }
}
