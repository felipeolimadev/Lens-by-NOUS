package com.nous.camera.next.capture

import com.nous.camera.next.imaging.Dimensions
import org.junit.Assert.*
import org.junit.Test

class CapabilityPlannerTest {
    private val m = CapabilityPlanner.MIB
    private val large = Dimensions(4096,3072)
    private val small = Dimensions(1280,960)
    private val previews = listOf(Dimensions(1920,1080),Dimensions(1600,1200),Dimensions(640,480))
    private val normal = CapabilityPlanner.Resources(256*m,32*m,2048*m,128*m,false)

    @Test fun selectsNativeAdvertisedSizeWithMatchingAspect() {
        val p = CapabilityPlanner.jpegPlans(listOf(small,large),previews,normal).first()
        assertEquals(large,p.jpeg)
        assertEquals(Dimensions(1600,1200),p.preview)
        assertEquals(32*m,p.payloadBudget)
    }

    @Test fun smallHeapChoosesSmallerAdvertisedSize() {
        val r = normal.copy(heapMax=32*m,heapUsed=8*m)
        val p = CapabilityPlanner.jpegPlans(listOf(large,small),previews,r).first()
        assertEquals(small,p.jpeg)
        assertEquals(Dimensions(640,480),p.preview)
        assertEquals(6*m,p.payloadBudget)
    }

    @Test fun lowMemoryReducesWorkloadAndBudget() {
        val p = CapabilityPlanner.jpegPlans(listOf(large,small),previews,normal.copy(lowMemory=true)).first()
        assertEquals(small,p.jpeg)
        assertEquals(Dimensions(640,480),p.preview)
        assertEquals(16*m,p.payloadBudget)
    }

    @Test fun doesNotInventStreamsWhenNoneFit() {
        assertTrue(CapabilityPlanner.jpegPlans(listOf(large),previews,normal.copy(heapUsed=256*m)).isEmpty())
        assertTrue(CapabilityPlanner.jpegPlans(listOf(large),emptyList(),normal).isEmpty())
        assertTrue(CapabilityPlanner.jpegPlans(emptyList(),previews,normal).isEmpty())
    }

    @Test fun differentVendorResolutionIsNotHardcoded() {
        val other = Dimensions(4000,3000)
        assertEquals(other,CapabilityPlanner.jpegPlans(listOf(other),previews,normal).first().jpeg)
    }
}
