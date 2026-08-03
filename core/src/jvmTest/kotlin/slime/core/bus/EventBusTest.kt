package slime.core.bus

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EventBusTest {

    @Test
    fun deliversInPublishOrderToTypedAndWildcardSubscribers() {
        val bus = InProcessEventBus()
        val typed = mutableListOf<String>()
        val audit = AuditTrail().also { it.attachTo(bus) }
        bus.subscribe("slime.ui-intent") { typed += it.id }

        bus.publish(Envelope("e1", "slime.ui-intent", "test"))
        bus.publish(Envelope("e2", "slime.ui-plan", "test"))
        bus.publish(Envelope("e3", "slime.ui-intent", "test"))

        assertEquals(listOf("e1", "e3"), typed)
        assertEquals(listOf("e1", "e2", "e3"), audit.events.map { it.id })
    }

    @Test
    fun duplicateEventIdIsDroppedForAllSubscribers() {
        val bus = InProcessEventBus()
        val audit = AuditTrail().also { it.attachTo(bus) }

        assertTrue(bus.publish(Envelope("e1", "slime.ui-intent", "test")))
        assertFalse(bus.publish(Envelope("e1", "slime.ui-intent", "retry")))

        assertEquals(1, audit.events.size)
        assertEquals("test", audit.events.single().source)
    }
}
