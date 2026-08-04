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
 * - 개인·제한 콘텐츠를 그대로 보이면 exposePersonal — 이것이 문제인 상황
 *   (공용 화면, 주변인 존재)의 판단은 정책이 한다. 막히면 가린 변형으로 재시도한다.
 */
class VariantPlanner(
    private val engine: PolicyEngine,
    /** 맥락→주의 예산 규칙. 축을 늘릴 때 플래너 코드는 바뀌지 않는다. */
    private val attention: AttentionModel = AttentionModel.DEFAULT,
) {

    fun plan(table: RuleTable, request: PlanRequest): PlanOutcome {
        val cap = densityCap(request)
        val candidates = candidateDensities(request.proposal.preferredDensity, cap.density)

        var confirmFallback: UiPlan? = null
        val denials = linkedMapOf<String, String?>()
        val denialExplanations = mutableListOf<String>()
        var gateVersion = table.gateVersion

        // 민감 콘텐츠가 있으면 "가린 변형"도 후보에 넣는다. 그대로 보여주기가 막혔을 때
        // 전부 포기(Blocked)하는 대신 가리고 작업을 이어가게 하기 위해서다 (PrivacyVeil).
        val veilOptions = if (hasSensitiveContent(request)) listOf(false, true) else listOf(false)

        for (density in candidates) {
            for (veiled in veilOptions) {
                val adaptations = deriveAdaptations(request, density, veiled)
                val decision = engine.evaluate(table, policyInput(request, adaptations))
                gateVersion = decision.gateVersion

                when (decision.overall) {
                    Verdict.ALLOW -> return PlanOutcome.Planned(
                        buildPlan(request, density, cap, veiled, decision.gateVersion, Verdict.ALLOW)
                    )
                    Verdict.REQUIRE_CONFIRMATION -> {
                        if (confirmFallback == null) {
                            confirmFallback = buildPlan(
                                request, density, cap, veiled, decision.gateVersion,
                                Verdict.REQUIRE_CONFIRMATION,
                            )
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
        }

        confirmFallback?.let { return PlanOutcome.Planned(it) }
        return PlanOutcome.Blocked(gateVersion, denials, denialExplanations)
    }

    /**
     * 밀도 상한과 그 근거.
     *
     * `basis`가 있으면 이 계획이 **추정에 근거해** 형태를 바꿨다는 뜻이며,
     * 사용자에게 추정임을 알려야 한다 (ConfidenceBadge, HIG §9).
     */
    private data class Cap(val density: Density, val basis: Contribution?)

    private fun densityCap(request: PlanRequest): Cap {
        // 표면 제약은 사실이지 추정이 아니다 — 배지의 근거가 될 수 없다.
        val surfaceCap = when (request.target.surface) {
            "watch", "glasses" -> Density.SUMMARY // 글랜서블 표면은 요약이 상한
            else -> Density.DETAIL
        }
        val assessment = attention.assess(request.facts)
        val attentionCap = attention.capFor(assessment.load)
        val effective = if (attentionCap.ordinal < surfaceCap.ordinal) attentionCap else surfaceCap

        // 맥락이 없었다면 보여줬을 밀도. 이보다 더 조이지 못한 추정은 결과를 바꾸지 않았으므로
        // 설명도 배지도 붙이지 않는다 — 바뀌지 않은 것을 바꿨다고 말하지 않기 위해서다.
        val baseline = minOf(surfaceCap.ordinal, request.proposal.preferredDensity.ordinal)
        val basis = if (attentionCap.ordinal < baseline) assessment.dominant else null

        return Cap(effective, basis)
    }

    private fun candidateDensities(preferred: Density, cap: Density): List<Density> {
        val start = if (preferred.ordinal > cap.ordinal) cap else preferred
        // 선호(또는 상한)에서 summary까지 가벼운 쪽으로 내려간다
        return (start.ordinal downTo Density.SUMMARY.ordinal).map { Density.entries[it] }
    }

    private fun hasSensitiveContent(request: PlanRequest): Boolean =
        request.proposal.components.any { it.privacy != "public" }

    private fun deriveAdaptations(
        request: PlanRequest,
        density: Density,
        veiled: Boolean,
    ): List<String> {
        val adaptations = mutableListOf<String>()
        if (density != request.proposal.preferredDensity) adaptations += "densityChange"
        if (density == Density.DETAIL) adaptations += "longText"
        // 가린 변형은 민감 내용을 노출하지 않으므로 exposePersonal을 요청하지 않는다
        if (hasSensitiveContent(request) && !veiled) adaptations += "exposePersonal"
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
        cap: Cap,
        veiled: Boolean,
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
            components = renderComponents(request.proposal, request.target.surface, density, veiled) +
                confidenceBadge(cap.basis),
            trigger = request.trigger,
            explanation = explanation(request, density, cap, veiled),
            revertToken = request.snapshotRef,
            minHoldMs = 3000,
            gateVersion = gateVersion,
            verdict = verdict,
            auditRef = "au-$planId",
            // 형태를 바꿨든 아니든, 근거로 삼은 센싱은 모두 밝힌다
            sensing = request.facts.map {
                SensingDisclosure(it.kind, it.sources, it.sensitivity)
            },
        )
    }

    /** 검증된 컴포넌트 조합만 사용 — 표면·밀도별 결정적 매핑. */
    private fun renderComponents(
        proposal: IntentProposal,
        surface: String,
        density: Density,
        veiled: Boolean,
    ): List<PlanComponent> {
        val components = mutableListOf<PlanComponent>()
        for (c in proposal.components) {
            val hide = veiled && c.privacy != "public"
            val contentPattern = when {
                hide -> "PrivacyVeil"
                surface == "watch" || surface == "glasses" -> "GlanceCapsule"
                density == Density.SUMMARY -> "List"
                else -> "Detail"
            }
            // 가린 컴포넌트에는 내용을 아예 싣지 않는다 — 숨기는 게 아니라 보내지 않는 것이다
            val inlineDetails = !hide && density != Density.SUMMARY
            components += PlanComponent(
                componentId = c.role,
                pattern = contentPattern,
                density = density,
                text = when {
                    hide -> emptyList()
                    inlineDetails -> listOfNotNull(c.summary) + c.details
                    else -> listOfNotNull(c.summary)
                },
                accessibility = Accessibility(
                    name = c.label ?: c.role,
                    description = if (hide) "주변 노출을 막기 위해 내용을 가렸습니다" else null,
                ),
            )

            // 요약 밀도에서는 상세를 접어 두고 사용자가 요청할 때만 편다.
            // 글랜서블 표면(워치·글래스)은 상세를 아예 두지 않는다 — 다른 기기로 넘긴다.
            val glanceable = surface == "watch" || surface == "glasses"
            if (!hide && !inlineDetails && !glanceable && c.details.isNotEmpty()) {
                components += PlanComponent(
                    componentId = "${c.role}.details",
                    pattern = "ProgressiveReveal",
                    text = c.details,
                    accessibility = Accessibility(name = "자세히 보기"),
                )
            }
            // 본인은 원문을 확인할 수 있어야 한다 — 단, 공용 화면에서는 누구나 누를 수 있으므로 뺀다
            if (hide && surface != "publicDisplay") {
                components += PlanComponent(
                    componentId = "${c.role}.reveal",
                    pattern = "SemanticAction",
                    implementation = "button",
                    actionId = "act.reveal",
                    risk = c.risk,
                    accessibility = Accessibility(name = "가린 내용 보기"),
                )
            }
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

    /**
     * 추정이 형태를 바꿨을 때만 붙는다 — 사실(표면 제약)에는 붙이지 않는다.
     * 추정을 사실처럼 보여주지 않기 위한 장치다 (약속 5).
     */
    private fun confidenceBadge(basis: Contribution?): List<PlanComponent> {
        if (basis == null) return emptyList()
        val fact = basis.fact
        return listOf(
            PlanComponent(
                componentId = "context.${fact.kind}",
                pattern = "ConfidenceBadge",
                confidence = fact.confidence,
                accessibility = Accessibility(
                    name = "추정: ${fact.value}",
                    description = "이 화면 구성은 센서 추정에 근거합니다",
                ),
            )
        )
    }

    private fun explanation(
        request: PlanRequest,
        density: Density,
        cap: Cap,
        veiled: Boolean,
    ): String {
        val basis = cap.basis
        return when {
            veiled && request.target.surface == "publicDisplay" ->
                "공용 화면이라 개인 내용을 가렸습니다"
            veiled -> "주변에 다른 사람이 있어 개인 내용을 가렸습니다"
            // 어느 맥락이 상한을 정했는지 그 맥락의 표현으로 설명한다
            basis != null -> {
                val situation = basis.rule.situation
                val densityWord = densityWord(density)
                "$situation${KoreanParticle.ro(situation)} 보여 " +
                    "$densityWord${KoreanParticle.ro(densityWord)} 표시합니다"
            }
            density != request.proposal.preferredDensity -> "화면 특성에 맞춰 표시 밀도를 조정했습니다"
            else -> "요청된 구성으로 표시합니다"
        }
    }

    private fun densityWord(density: Density): String = when (density) {
        Density.SUMMARY -> "요약"
        Density.STANDARD -> "표준"
        Density.DETAIL -> "상세"
    }
}
