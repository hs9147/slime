package slime.core.plan

import slime.core.bus.AuditTrail
import slime.core.bus.Envelope
import slime.core.bus.InProcessEventBus
import slime.core.policy.PolicyCompiler
import slime.core.policy.PolicyEngine
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 파이프라인 통합: Proposal 이벤트 → Planner → 승인/차단 이벤트.
 * 아키텍처 §3의 Agent → VP → PE → Renderer 데이터 흐름의 Hub 내부 구간.
 */
class PipelineTest {

    @Test
    fun proposalEventFlowsToApprovedPlanAndDuplicateIsIgnored() {
        val table = PolicyCompiler.compile(
            javaClass.getResourceAsStream("/policy-source/default.yaml")!!
                .readBytes().decodeToString()
        ).table
        val planner = VariantPlanner(PolicyEngine())
        val bus = InProcessEventBus()
        val audit = AuditTrail().also { it.attachTo(bus) }

        val request = PlanRequest(
            taskId = "trip.plan.seoul", stateVersion = 12, taskRisk = "low",
            proposal = IntentProposal(
                proposalId = "01J6TEST", taskId = "trip.plan.seoul",
                agentId = "mentor.travel", trustTier = "domain",
                components = listOf(
                    ProposalComponent("optionComparison", "artifact://travel/options/7",
                        actions = listOf("select"), privacy = "personal")
                ),
                preferredDensity = Density.STANDARD,
                confidence = 0.91, expiresAt = "2026-08-02T10:15:00+09:00",
            ),
            target = DeviceView("device:watch.a", "watch"),
            facts = listOf(ContextFactView("cf-91", "mobility", "walking", 0.86)),
            trigger = "context:mobility", snapshotRef = "snapshot://task/seoul/v12",
        )

        // Hub 배선: 제안 수신 → 계획 → 결과 발행
        bus.subscribe("slime.ui-intent") { event ->
            when (val outcome = planner.plan(table, request)) {
                is PlanOutcome.Planned -> bus.publish(
                    Envelope(
                        id = outcome.plan.planId,
                        type = "slime.ui-plan",
                        source = "hub.variant-planner",
                        taskId = event.taskId,
                        stateVersion = outcome.plan.stateVersion,
                        data = PlanJson.toJson(outcome.plan),
                    )
                )
                is PlanOutcome.Blocked -> bus.publish(
                    Envelope(
                        id = "${event.id}-blocked",
                        type = "slime.ui-blocked",
                        source = "hub.policy-gate",
                        taskId = event.taskId,
                    )
                )
            }
        }

        val proposalEvent = Envelope(
            id = "01J6TEST", type = "slime.ui-intent",
            source = "agent:mentor.travel", taskId = "trip.plan.seoul",
        )
        bus.publish(proposalEvent)
        bus.publish(proposalEvent) // 재전송 — 멱등키로 무시되어야 한다

        val types = audit.events.map { it.type }
        assertEquals(listOf("slime.ui-intent", "slime.ui-plan"), types)
        assertEquals("up-01J6TEST-watch", audit.events[1].id)
        assertEquals(12L, audit.events[1].stateVersion)
    }
}
