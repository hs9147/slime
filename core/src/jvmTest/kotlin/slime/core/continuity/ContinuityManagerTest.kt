package slime.core.continuity

import com.fasterxml.jackson.databind.ObjectMapper
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SchemaLocation
import com.networknt.schema.SpecVersion
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContinuityManagerTest {

    private class TestClock(var now: Long = 1_754_000_000_000) : Clock {
        override fun millis(): Long = now
        fun advance(ms: Long) { now += ms }
    }

    private val watch = "device:watch.a"
    private val foldable = "device:foldable.a"

    @Test
    fun exactlyOneInteractiveHolderPerTask() {
        val cm = ContinuityManager(TestClock())
        cm.issue("t1", watch, stateVersion = 12)

        val e = kotlin.runCatching { cm.issue("t1", foldable, 12) }.exceptionOrNull()
        assertIs<IllegalStateException>(e, "두 번째 interactive 발급은 거부되어야 한다")

        assertEquals(Grant.INTERACTIVE, cm.grantOf("t1", watch))
        assertEquals(Grant.NONE, cm.grantOf("t1", foldable))
        cm.observe("t1", foldable)
        assertEquals(Grant.OBSERVE, cm.grantOf("t1", foldable), "비보유 장치 입력은 렌더러가 OBSERVE로 차단")
    }

    @Test
    fun handoffTransfersTokenAndDemotesPreviousHolder() {
        val cm = ContinuityManager(TestClock())
        cm.issue("t1", watch, 12)

        val result = cm.handoff("t1", to = foldable, reason = "inputComplexityExceeded") { holder ->
            assertEquals(watch, holder)
            PrepareResult.Committed(stateVersion = 13, snapshotRef = "snapshot://task/t1/v13")
        }

        val token = assertIs<HandoffResult.Transferred>(result).token
        assertEquals(foldable, token.holder)
        assertEquals(13, token.stateVersion, "준비 단계의 커밋이 만든 새 버전을 운반")
        assertEquals(HandoffInfo(watch, "inputComplexityExceeded", "snapshot://task/t1/v13"), token.handoff)

        assertEquals(Grant.INTERACTIVE, cm.grantOf("t1", foldable))
        assertEquals(Grant.OBSERVE, cm.grantOf("t1", watch), "원 보유자는 표시 유지·입력 차단으로 강등")
    }

    @Test
    fun handoffCarriesTheLogicalFocusToTheNextDevice() {
        val cm = ContinuityManager(TestClock())
        cm.issue("t1", watch, 12)

        val result = cm.handoff("t1", foldable, "inputComplexityExceeded") {
            PrepareResult.Committed(13, "snapshot://task/t1/v13", focusComponentId = "reply.body")
        }

        val token = assertIs<HandoffResult.Transferred>(result).token
        assertEquals("reply.body", token.handoff?.focusComponentId, "기기가 바뀌어도 자리는 유지된다")
    }

    @Test
    fun anotherSubjectCannotTakeOverTheTask() {
        // 다중 사용자 Hub에서 A의 기기가 B의 작업을 요구하면 막아야 한다
        val cm = ContinuityManager(TestClock())
        cm.issue("t1", watch, 12, subject = "user:alice")

        val stolen = cm.handoff("t1", foldable, "steal", subject = "user:bob") {
            error("주체가 다르면 준비 단계까지 가면 안 된다")
        }
        val failed = assertIs<HandoffResult.Failed>(stolen)
        assertTrue("다른 주체" in failed.reason, failed.reason)
        assertEquals(Grant.INTERACTIVE, cm.grantOf("t1", watch), "원 보유자가 그대로 쥔다")

        val own = cm.handoff("t1", foldable, "ownDevice", subject = "user:alice") {
            PrepareResult.Committed(13, "snapshot://task/t1/v13")
        }
        val token = assertIs<HandoffResult.Transferred>(own).token
        assertEquals("user:alice", token.subject, "토큰이 주체를 운반한다")
    }

    @Test
    fun singleTenantDeploymentsAreUnaffected() {
        // 주체를 쓰지 않는 배치에서는 기존 동작 그대로
        val cm = ContinuityManager(TestClock())
        cm.issue("t1", watch, 12)
        val result = cm.handoff("t1", foldable, "noSubject") {
            PrepareResult.Committed(13, "snapshot://task/t1/v13")
        }
        assertIs<HandoffResult.Transferred>(result)
    }

    @Test
    fun failedPrepareLeavesTokenWithOriginalHolder() {
        val cm = ContinuityManager(TestClock())
        cm.issue("t1", watch, 12)

        val result = cm.handoff("t1", foldable, "userPull") {
            PrepareResult.Failed("commit timeout")
        }

        val failed = assertIs<HandoffResult.Failed>(result)
        assertEquals(watch, failed.currentHolder, "목적지 재시도 UI의 근거")
        assertEquals(Grant.INTERACTIVE, cm.grantOf("t1", watch))
        assertEquals(Grant.NONE, cm.grantOf("t1", foldable))
    }

    @Test
    fun handoffToCurrentHolderIsIdempotent() {
        val cm = ContinuityManager(TestClock())
        val issued = cm.issue("t1", watch, 12)

        val result = cm.handoff("t1", watch, "retry") {
            error("현 보유자로의 인계는 준비 단계를 실행하면 안 된다")
        }
        assertEquals(issued, assertIs<HandoffResult.AlreadyHolder>(result).token)
    }

    @Test
    fun heartbeatExtendsLeaseBeyondOriginalWindow() {
        val clock = TestClock()
        val cm = ContinuityManager(clock, leaseMillis = 30_000)
        val token = cm.issue("t1", watch, 12)

        clock.advance(25_000)
        val renewed = cm.heartbeat(token.tokenId)
        assertNotNull(renewed)
        assertEquals(clock.now + 30_000, renewed.leaseUntilMillis)

        clock.advance(20_000) // 발급 후 총 45초 — 갱신 없었다면 만료
        assertEquals(Grant.INTERACTIVE, cm.grantOf("t1", watch))
    }

    @Test
    fun expiredLeaseIsRevokedTaskSuspendedAndReissuable() {
        val clock = TestClock()
        val expirations = mutableListOf<Pair<String, String>>()
        val cm = ContinuityManager(clock, leaseMillis = 30_000) { taskId, holder ->
            expirations += taskId to holder
        }
        val token = cm.issue("t1", watch, 12)

        clock.advance(30_001)
        assertEquals(Grant.OBSERVE, cm.grantOf("t1", watch), "만료된 보유자는 관찰자로 강등")
        assertEquals(listOf("t1" to watch), expirations, "suspended 처리는 콜백 1회로 통지")
        assertNull(cm.heartbeat(token.tokenId), "만료 토큰의 하트비트는 거부")

        // 재개: 새 interactive 발급 가능
        val reissued = cm.issue("t1", foldable, 12)
        assertEquals(Grant.INTERACTIVE, cm.grantOf("t1", foldable))
        assertTrue(reissued.tokenId != token.tokenId)
    }

    @Test
    fun expirationCallbackFiresOnlyOnce() {
        val clock = TestClock()
        var count = 0
        val cm = ContinuityManager(clock, leaseMillis = 30_000) { _, _ -> count++ }
        cm.issue("t1", watch, 12)

        clock.advance(31_000)
        cm.sweepAll()
        cm.grantOf("t1", watch)
        cm.sweepAll()
        assertEquals(1, count)
    }

    @Test
    fun handoffTokenValidatesAgainstContractSchema() {
        val cm = ContinuityManager(TestClock())
        cm.issue("t1", watch, 12)
        val result = cm.handoff("t1", foldable, "inputComplexityExceeded") {
            PrepareResult.Committed(13, "snapshot://task/t1/v13", focusComponentId = "reply.body")
        }
        val token = assertIs<HandoffResult.Transferred>(result).token

        val contractsDir = File("../contracts").absoluteFile.normalize()
        val factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012) { builder ->
            builder.schemaMappers { mappers ->
                mappers.mapPrefix("https://slime.dev/contracts/v1/", contractsDir.toURI().toString())
            }
        }
        val schema = factory.getSchema(
            SchemaLocation.of("https://slime.dev/contracts/v1/continuity-token.schema.json")
        )
        val json = TokenJson.toJson(token)
        val errors = schema.validate(ObjectMapper().readTree(json))
        assertTrue(errors.isEmpty(), "스키마 위반:\n" + errors.joinToString("\n") + "\nJSON: $json")
    }
}
