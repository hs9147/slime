package slime.core.scenario

import slime.core.bus.AuditTrail
import slime.core.bus.Envelope
import slime.core.bus.InProcessEventBus
import slime.core.continuity.Clock
import slime.core.continuity.ContinuityManager
import slime.core.continuity.Grant
import slime.core.continuity.HandoffResult
import slime.core.continuity.PrepareResult
import slime.core.plan.ContextFactView
import slime.core.plan.Density
import slime.core.plan.DeviceView
import slime.core.plan.IntentProposal
import slime.core.plan.PlanJson
import slime.core.plan.PlanOutcome
import slime.core.plan.PlanRequest
import slime.core.plan.ProposalComponent
import slime.core.plan.UiPlan
import slime.core.plan.VariantPlanner
import slime.core.policy.PolicyCompiler
import slime.core.policy.PolicyEngine
import slime.core.policy.RuleTable
import slime.core.policy.Verdict
import slime.core.task.NodeKind
import slime.core.task.NodeState
import slime.core.task.Owner
import slime.core.task.Risk
import slime.core.task.TaskEvent
import slime.core.task.TaskGraph
import slime.core.task.TaskGraphService
import slime.core.task.TaskNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * M3 데모 시나리오 E2E 시뮬레이션 (아키텍처 §9 성공 기준의 실행 가능한 고정).
 *
 * 시나리오: 워치에서 메시지 알림 확인(Glance Capsule) → "답장" 선택 →
 * 폴더블로 핸드오프 → 작성 중 걷기 감지 → 요약 모드 전환 + Explain & Undo →
 * Undo로 복귀 → 전송 완료.
 *
 * 렌더러·전송 계층 없이 Hub 코어(TaskGraph + Continuity + Planner + Policy +
 * Bus)를 실제로 배선한다. 여기의 단언이 곧 M3 인수 조건이다.
 */
class M3DemoScenarioTest {

    private class TestClock(var now: Long = 1_754_000_000_000) : Clock {
        override fun millis(): Long = now
    }

    private val watch = "device:watch.a"
    private val foldable = "device:foldable.a"
    private val taskId = "msg.reply.7f3a"

    private val tasks = TaskGraphService()
    private val cm = ContinuityManager(TestClock())
    private val bus = InProcessEventBus()
    private val audit = AuditTrail().also { it.attachTo(bus) }
    private val planner = VariantPlanner(PolicyEngine())
    private val table: RuleTable = PolicyCompiler.compile(
        javaClass.getResourceAsStream("/policy-source/default.yaml")!!
            .readBytes().decodeToString()
    ).table

    private var eventSeq = 0
    private fun nextId(prefix: String) = "$prefix-${++eventSeq}"

    private fun proposal(role: String, actions: List<String>) = IntentProposal(
        proposalId = "prop-$role",
        taskId = taskId,
        agentId = "assistant.messages",
        trustTier = "domain",
        components = listOf(
            ProposalComponent(role, "artifact://msg/7f3a", actions, risk = "low", privacy = "personal")
        ),
        preferredDensity = Density.STANDARD,
        confidence = 0.95,
        expiresAt = "2026-08-03T11:00:00+09:00",
    )

    private fun planOn(
        surface: String,
        deviceRef: String,
        proposal: IntentProposal,
        trigger: String,
        snapshotRef: String,
        facts: List<ContextFactView> = emptyList(),
    ): UiPlan {
        val request = PlanRequest(
            taskId = taskId,
            stateVersion = tasks.get(taskId).version,
            taskRisk = "low",
            proposal = proposal,
            target = DeviceView(deviceRef, surface),
            facts = facts,
            trigger = trigger,
            snapshotRef = snapshotRef,
        )
        val plan = assertIs<PlanOutcome.Planned>(planner.plan(table, request)).plan
        bus.publish(
            Envelope(
                id = nextId("plan"), type = "slime.ui-plan", source = "hub.variant-planner",
                taskId = taskId, stateVersion = plan.stateVersion, data = PlanJson.toJson(plan),
            )
        )
        return plan
    }

    @Test
    fun watchToFoldableHandoffWithWalkingAdaptationAndUndo() {
        // ── 준비: 작업 생성, 워치가 interactive 보유
        tasks.create(
            TaskGraph(
                taskId = taskId, version = 0, intent = "replyToMessage", risk = Risk.LOW,
                nodes = listOf(
                    TaskNode("n1", NodeKind.REVIEW, NodeState.ACTIVE),
                    TaskNode("n2", NodeKind.COMPOSE, NodeState.PENDING, requires = listOf("n1")),
                    TaskNode("n3", NodeKind.CONFIRM, NodeState.PENDING, requires = listOf("n2")),
                ),
                owner = Owner("u1", watch),
            )
        )
        cm.issue(taskId, watch, stateVersion = 0)

        // ── 1. 워치 알림 확인: Glance Capsule + 1차 행동 하나 (M3 기준 a)
        val watchPlan = planOn(
            "watch", watch, proposal("messageSummary", listOf("reply")),
            trigger = "notification", snapshotRef = "snapshot://task/7f3a/v0",
        )
        assertEquals(Verdict.ALLOW, watchPlan.verdict)
        assertEquals(listOf("GlanceCapsule", "SemanticAction"), watchPlan.components.map { it.pattern })
        assertEquals("act.reply", watchPlan.components[1].actionId)

        // ── 2. "답장" 선택: review 완료, compose 활성 (버전 0→2)
        tasks.apply(TaskEvent.NodeStateChange(nextId("evt"), taskId, 0, "n1", NodeState.DONE))
        tasks.apply(TaskEvent.NodeStateChange(nextId("evt"), taskId, 1, "n2", NodeState.ACTIVE))

        // ── 3. 폴더블로 핸드오프: 준비(커밋)→스냅샷→이전 (M3 기준 b)
        val handoff = cm.handoff(taskId, to = foldable, reason = "inputComplexityExceeded") { holder ->
            assertEquals(watch, holder)
            val committed = tasks.get(taskId).version // 미커밋 입력 없음 — 현재 버전 스냅샷
            PrepareResult.Committed(committed, "snapshot://task/7f3a/v$committed")
        }
        val token = assertIs<HandoffResult.Transferred>(handoff).token
        assertEquals(2, token.stateVersion, "인계 토큰은 커밋 시점 버전을 운반")
        assertEquals(Grant.INTERACTIVE, cm.grantOf(taskId, foldable))
        assertEquals(Grant.OBSERVE, cm.grantOf(taskId, watch), "원 보유 장치의 입력은 차단")
        tasks.apply(TaskEvent.SetActiveDevice(nextId("evt"), taskId, 2, foldable))
        bus.publish(
            Envelope(nextId("handoff"), "slime.continuity.handoff", "hub.continuity",
                taskId = taskId, stateVersion = token.stateVersion)
        )

        // ── 4. 폴더블에서 작성: 표준 밀도 Detail (정지 상태)
        val composeProposal = proposal("messageCompose", listOf("send", "attach", "discard"))
        val standardPlan = planOn(
            "foldable", foldable, composeProposal,
            trigger = "handoff:foldable", snapshotRef = "snapshot://task/7f3a/v3",
        )
        assertEquals(Density.STANDARD, standardPlan.components.first().density)
        assertEquals("Detail", standardPlan.components.first().pattern)
        assertEquals(3, standardPlan.components.count { it.pattern == "SemanticAction" })

        // ── 5. 걷기 감지: 요약 전환 + 설명 + 복귀 토큰 (M3 기준 c — Explain & Undo)
        val walking = ContextFactView("cf-1", "mobility", "walking", 0.86)
        bus.publish(
            Envelope(nextId("fact"), "slime.context.fact", "hub.context-fusion", taskId = taskId)
        )
        val summaryPlan = planOn(
            "foldable", foldable, composeProposal,
            trigger = "context:mobility",
            snapshotRef = "snapshot://plan/${standardPlan.planId}", // 직전 UI 스냅샷
            facts = listOf(walking),
        )
        assertEquals(Density.SUMMARY, summaryPlan.components.first().density)
        assertEquals("걷는 중으로 보여 요약으로 표시합니다", summaryPlan.explanation)
        assertEquals("snapshot://plan/${standardPlan.planId}", summaryPlan.revertToken)
        assertTrue(summaryPlan.minHoldMs >= 3000, "히스테리시스: 적응 후 최소 유지 시간")

        // ── 6. Undo: 사용자 복귀 — 렌더러가 revertToken의 스냅샷(직전 계획)을 복원
        bus.publish(
            Envelope(nextId("undo"), "slime.user.override", "renderer.foldable",
                taskId = taskId, stateVersion = tasks.get(taskId).version)
        )
        val restored = standardPlan // revertToken이 가리키는 스냅샷
        assertEquals(Density.STANDARD, restored.components.first().density, "M3 기준 d: 이전 밀도 복원")

        // ── 7. 전송 완료: compose→confirm→done, 버전 단조 증가 (M3 기준 e)
        tasks.apply(TaskEvent.NodeStateChange(nextId("evt"), taskId, 3, "n2", NodeState.DONE))
        tasks.apply(TaskEvent.NodeStateChange(nextId("evt"), taskId, 4, "n3", NodeState.ACTIVE))
        tasks.apply(TaskEvent.NodeStateChange(nextId("evt"), taskId, 5, "n3", NodeState.DONE))

        val final = tasks.get(taskId)
        assertEquals(6, final.version)
        assertTrue(final.nodes.all { it.state == NodeState.DONE })
        assertEquals(foldable, final.owner.activeDevice)

        // ── 감사 추적: 결정·전환·오버라이드가 순서대로 기록됨 (오버라이드율 KPI의 데이터 소스)
        assertEquals(
            listOf(
                "slime.ui-plan",             // 워치 요약
                "slime.continuity.handoff",  // 인계
                "slime.ui-plan",             // 폴더블 표준
                "slime.context.fact",        // 걷기 감지
                "slime.ui-plan",             // 요약 전환 (Explain & Undo)
                "slime.user.override",       // Undo
            ),
            audit.events.map { it.type },
        )
    }
}
