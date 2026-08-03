package slime.core.channel

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonPrimitive
import slime.core.bus.Envelope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** commonTest — JVM·JS 양쪽 실행. 와이어 형식이 플랫폼 간 동일함을 보장한다. */
class EnvelopeCodecTest {

    @Test
    fun roundTripPreservesAllFields() {
        val original = Envelope(
            id = "up-1", type = "slime.ui-plan", source = "hub.variant-planner",
            time = "2026-08-03T10:00:00Z", taskId = "t1", stateVersion = 12,
            data = buildJsonObject { put("planId", JsonPrimitive("up-1")) },
        )
        val decoded = EnvelopeCodec.decode(EnvelopeCodec.encode(original))
        assertEquals(original, decoded)
    }

    @Test
    fun optionalFieldsAreOmittedAndDecodeAsNull() {
        val minimal = Envelope(id = "e1", type = "slime.ping", source = "renderer.web")
        val wire = EnvelopeCodec.encode(minimal)
        assertFalse("slimetaskid" in wire)
        assertTrue("\"specversion\":\"1.0\"" in wire)

        val decoded = EnvelopeCodec.decode(wire)
        assertNull(decoded.taskId)
        assertNull(decoded.stateVersion)
        assertNull(decoded.data)
    }

    @Test
    fun unknownFieldsAreIgnoredForwardCompatibility() {
        val decoded = EnvelopeCodec.decode(
            """{"specversion":"1.0","id":"e1","type":"t","source":"s","futurefield":42}"""
        )
        assertEquals("e1", decoded.id)
    }

    @Test
    fun missingRequiredFieldIsRejected() {
        assertFailsWith<EnvelopeCodec.CodecException> {
            EnvelopeCodec.decode("""{"specversion":"1.0","type":"t","source":"s"}""")
        }
        assertFailsWith<EnvelopeCodec.CodecException> { EnvelopeCodec.decode("not json") }
    }
}

class OutboxTest {

    @Test
    fun queuesWhileClosedAndFlushesInOrderOnOpen() {
        val sent = mutableListOf<String>()
        val outbox = Outbox { sent += it.id }

        outbox.submit(Envelope("e1", "t", "s"))
        outbox.submit(Envelope("e2", "t", "s"))
        assertEquals(2, outbox.pendingCount)
        assertTrue(sent.isEmpty(), "연결 전에는 전송되지 않는다")

        outbox.onState(ChannelState.OPEN)
        assertEquals(listOf("e1", "e2"), sent)
        assertEquals(0, outbox.pendingCount)

        outbox.submit(Envelope("e3", "t", "s"))
        assertEquals(listOf("e1", "e2", "e3"), sent, "연결 후에는 즉시 전송")
    }

    @Test
    fun duplicateIdIsSubmittedOnlyOnce() {
        val sent = mutableListOf<String>()
        val outbox = Outbox { sent += it.id }
        outbox.onState(ChannelState.OPEN)

        assertTrue(outbox.submit(Envelope("e1", "t", "s")))
        assertFalse(outbox.submit(Envelope("e1", "t", "retry")), "재전송은 멱등키로 억제")
        assertEquals(listOf("e1"), sent)
    }

    @Test
    fun reconnectDoesNotResendAlreadyFlushedEnvelopes() {
        val sent = mutableListOf<String>()
        val outbox = Outbox { sent += it.id }

        outbox.submit(Envelope("e1", "t", "s"))
        outbox.onState(ChannelState.OPEN)
        outbox.onState(ChannelState.CLOSED)
        outbox.submit(Envelope("e2", "t", "s"))
        outbox.onState(ChannelState.OPEN)

        assertEquals(listOf("e1", "e2"), sent, "이미 흘려보낸 봉투는 재접속 시 다시 보내지 않는다")
    }
}
