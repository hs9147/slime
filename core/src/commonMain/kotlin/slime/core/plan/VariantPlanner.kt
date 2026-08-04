package slime.core.plan

import slime.core.policy.FactView
import slime.core.policy.PolicyEngine
import slime.core.policy.PolicyInput
import slime.core.policy.RuleTable
import slime.core.policy.Verdict

/**
 * UI Variant Planner (M2 규칙 기반 — 실험 조건 C).
 *
 * 후보 생성은 결정적 규칙으로만 한다. 모델 훅은 이후 단계(조건 D)에서
 * 후보 "제안"에만 연결되며, 정책 게이트는 그대로 유지된다.
 *
 * 알고리즘:
 * 1. 맥락 제약으로 밀도 상한을 정한다 (Split Attention Guard:
 *    걷기 신뢰도 >= 0.8이면 summary로 상한).
 * 2. 선호 밀도부터 가벼운 쪽으로 후보를 생성한다.
 * 3. 각 후보의 adaptation 집합을 도출해 Policy Engine에 묻는다.
 * 4. ALLOW 후보를 우선 채택, 없으면 REQUIRE_CONFIRMATION 후보(Propose 경로),
 *    전부 DENY면 Blocked — 기존 UI를 유지한다.
 *
 * 후보→정책 어휘 매핑 (adaptation 도출):
 * - 밀도가 선호와 다르면 densityChange
 * - detail 밀도는 longText를 함께 요청 (주행 HUD 등에서 차단 지점)
 * - 개인·제한 콘텐츠를 publicDisplay에 올리면 exposePersonal
 */
class VariantPlanner(private val engine: PolicyEngine) {

    fun plan(table: RuleTable, request: PlanRequest): PlanOutcome {
        val cap = densityCap(request)
        val candidates = candidateDensities(request.proposal.preferredDensity, cap)

        var confirmFallback: Pair<UiPlan, Density>? = null
        val denials = linkedMapOf<String, String?>()
        val denialExplanations = mutableListOf<String>()
        var gateVersion = table.gateVersion

        for (density in candidates) {
            val adaptations = deriveAdaptations(request, density)
            val decision = engine.evaluate(table, policyInput(request, adaptations))
            gateVersion = decision.gateVersion

            when (decision.overall) {
                Verdict.ALLOW -> return PlanOutcome.Planned(
                    buildPlan(request, density, cap, decision.gateVersion, Verdict.ALLOW)
                )
                Verdict.REQUIRE_CONFIRMATION -> {
                    if (confirmFallback == null) {
                        confirmFallback = buildPlan(
                            request, density, cap, decision.gateVersion, Verdict.REQUIRE_CONFIRMATION
                        ) to density
                    }
                }
                Verdict.DENY -> {
                    decision.denied.forEach { (adaptation, d) ->
                        if (adaptation !in denials) denials[adaptation] = d.ruleId
                        d.explanation?.let { if (it !in denialExplanations) denialExplanations += it }
                    }
                }
            }
        }

        confirmFallback?.let { return PlanOutcome.Planned(it.first) }
        return PlanOutcome.Blocked(gateVersion, denials, denialExplanations)
    }

    private fun densityCap(request: PlanRequest): Density {
        val walking = request.facts.firstOrNull {
            it.kind == "mobility" && it.value == "walking" && it.confidence >= 0.8
        }
        if (walking != null) return Density.SUMMARY
        return when (request.target.surface) {
            "watch", "glasses" -> Density.SUMMARY // 글랜서블 표면은 요약이 상한
            else -> Density.DETAIL
        }
    }

    private fun candidateDensities(preferred: Density, cap: Density): List<Density> {
        val start = if (preferred.ordinal > cap.ordinal) cap else preferred
        // 선호(또는 상한)에서 summary까지 가벼운 쪽으로 내려간다
        return (start.ordinal downTo Density.SUMMARY.ordinal).map { Density.entries[it] }
    }

    private fun deriveAdaptations(request: PlanRequest, density: Density): List<String> {
        val adaptations = mutableListOf<String>()
        if (density != request.proposal.preferredDensity) adaptations += "densityChange"
        if (density == Density.DETAIL) adaptations += "longText"
        val hasSensitive = request.proposal.components.any { it.privacy != "public" }
        if (hasSensitive && request.target.surface == "publicDisplay") adaptations += "exposePersonal"
        if (adaptations.isEmpty()) adaptations += "contentUpdate"
        return adaptations
    }

    private fun policyInput(request: PlanRequest, adaptations: List<String>): PolicyInput =
        PolicyInput(
            adaptations = adaptations,
            surface = request.target.surface,
            risk = request.taskRisk,
            emergencyActive = request.emergencyActive,
            userSettings = request.userSettings,
            facts = request.facts.associate { it.kind to FactView(it.value, it.confidence) },
        )

    private fun buildPlan(
        request: PlanRequest,
        density: Density,
        cap: Density,
        gateVersion: String,
        verdict: Verdict,
    ): UiPlan {
        val planId = "up-${request.proposal.proposalId}-${request.target.surface}"
        return UiPlan(
            planId = planId,
            taskId = request.taskId,
            stateVersion = request.stateVersion,
            contextFactIds = request.facts.map { it.factId },
            target = request.target.deviceRef,
            components = renderComponents(request.proposal, request.target.surface, density),
            trigger = request.trigger,
            explanation = explanation(request, density, cap),
            revertToken = request.snapshotRef,
            minHoldMs = 3000,
            gateVersion = gateVersion,
            verdict = verdict,
            auditRef = "au-$planId",
        )
    }

    /** 검증된 컴포넌트 조합만 사용 — 표면·밀도별 결정적 매핑. */
    private fun renderComponents(
        proposal: IntentProposal,
        surface: String,
        density: Density,
    ): List<PlanComponent> {
        val components = mutableListOf<PlanComponent>()
        for (c in proposal.components) {
            val contentPattern = when {
                surface == "watch" || surface == "glasses" -> "GlanceCapsule"
                density == Density.SUMMARY -> "List"
                else -> "Detail"
            }
            components += PlanComponent(
                componentId = c.role,
                pattern = contentPattern,
                density = density,
                accessibility = Accessibility(name = c.label ?: c.role),
            )
            // 워치는 1차 행동 하나, 글래스는 행동 없음, 그 외 최대 3개
            val actionLimit = when (surface) {
                "watch" -> 1
                "glasses" -> 0
                else -> 3
            }
            c.actions.take(actionLimit).forEach { action ->
                components += PlanComponent(
                    componentId = "${c.role}.$action",
                    pattern = "SemanticAction",
                    implementation = "button",
                    actionId = "act.$action",
                    risk = c.risk,
                    accessibility = Accessibility(name = c.actionLabels[action] ?: action),
                )
            }
        }
        return components
    }

    private fun explanation(request: PlanRequest, density: Density, cap: Density): String {
        val walkingCapped = cap == Density.SUMMARY &&
            request.facts.any { it.kind == "mobility" && it.value == "walking" && it.confidence >= 0.8 } &&
            request.target.surface !in setOf("watch", "glasses")
        return when {
            walkingCapped -> "걷는 중으로 보여 요약으로 표시합니다"
            density != request.proposal.preferredDensity -> "화면 특성에 맞춰 표시 밀도를 조정했습니다"
            else -> "요청된 구성으로 표시합니다"
        }
    }
}
