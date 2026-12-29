package net.syncthing.java.bep.index

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import net.syncthing.java.bep.BlockExchangeProtos.Device

class IndexHandlerTest {
    @Test
    fun acceptsUnsignedIndexIdsAcrossTheSignBoundary() {
        for (id in listOf(0L, Long.MAX_VALUE, Long.MIN_VALUE, -1L)) {
            val device = Device.newBuilder().setIndexId(id).setMaxSequence(1L).build()
            val decoded = Device.parseFrom(device.toByteArray())
            assertEquals(id, decoded.indexId)
            assertTrue(decoded.hasUsableIndexInfo(), "Rejected index ID ${id.toULong()}")
        }
    }

    @Test
    fun skipsNegativeSequences() {
        assertFalse(Device.newBuilder().setMaxSequence(-1L).build().hasUsableIndexInfo())
    }
}
