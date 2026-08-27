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
 * 1. 상황 팩터를 축별 효과로 환산한다 (ContextModel: 주의 예산·수단 적합도).
 * 2. 밀도 × 가림 × 수단의 후보를 선호 순으로 만든다.
 * 3. 각 후보의 adaptation 집합을 도출해 Policy Engine에 묻는다.
 * 4. ALLOW 후보를 우선 채택, 없으면 REQUIRE_CONFIRMATION 후보(Propose 경로),
 *    전부 DENY면 Blocked — 기존 UI를 유지한다.
 *
 * 후보→정책 어휘 매핑 (adaptation 도출):
 * - 밀도가 선호와 다르면 densityChange
 * - detail 밀도는 longText를 함께 요청 (주행 HUD 등에서 차단 지점)
 * - 개인·제한 콘텐츠를 그대로 보이면 exposePersonal — 이것이 문제인 상황
 *   (공용 화면, 주변인 존재)의 판단은 정책이 한다. 막히면 가린 변형으로 재시도한다.
 * - 시각이 아닌 수단이면 modalityChange — 막히면 시각으로 되돌아온다
 */
class VariantPlanner(
    private val engine: PolicyEngine,
    /** 상황 팩터→UI 차원 규칙. 축을 늘릴 때 플래너 코드는 바뀌지 않는다. */
    private val context: ContextModel = ContextModel.DEFAULT,
) {

    /** 한 후보 = 밀도 × 가림 여부 × 출력 수단 × 목표 크기. 축이 늘면 여기만 넓어진다. */
    private data class Variant(
        val density: Density,
        val veiled: Boolean,
        val modality: Modality,
        val target: TargetSize,
    )

    /**
     * 같은 작업을 여러 표면에 동시에 배치한다.
     *
     * 기기마다 별도의 계획을 세운다 — 한 계획을 나눠 보내는 것이 아니라,
     * 각 기기가 자기 표면·역할에 맞는 완결된 계획을 받는다. 그래야 기기가
     * 자기 방어선으로 검증할 수 있고, 계약도 단일 대상 그대로 유지된다.
     *
     * @param interactiveDevice 조작 권한을 가진 기기. 목록에 없으면 전부 알림 면이 된다.
     */
    fun distribute(
        table: RuleTable,
        request: PlanRequest,
        devices: List<DeviceView>,
        interactiveDevice: String?,
    ): Distribution {
        val assignments = devices.map { device ->
            val role = if (device.deviceRef == interactiveDevice) {
                DeviceRole.PRIMARY
            } else {
                DeviceRole.NOTICE
            }
            Assignment(device, role, plan(table, requestFor(request, device, role)))
        }
        return Distribution(request.taskId, request.stateVersion, assignments)
    }

    /**
     * 알림 면은 "무슨 일이 있었는지" 알리는 곳이지 작업하는 곳이 아니다.
     * 요약으로 낮추고 행동을 싣지 않는다 — 누를 수 없는 버튼은 소음이다.
     */
    private fun requestFor(request: PlanRequest, device: DeviceView, role: DeviceRole): PlanRequest =
        when (role) {
            DeviceRole.PRIMARY -> request.copy(target = device)
            DeviceRole.NOTICE -> request.copy(
                target = device,
                proposal = request.proposal.copy(
                    preferredDensity = Density.SUMMARY,
                    components = request.proposal.components.map { it.copy(actions = emptyList()) },
                ),
            )
        }

    fun plan(table: RuleTable, request: PlanRequest): PlanOutcome {
        val effect = context.assess(request.facts)
        val cap = densityCap(request, effect)

        val denials = linkedMapOf<String, String?>()
        val denialExplanations = mutableListOf<String>()
        var gateVersion = table.gateVersion

        // 후보 순서가 선호를 표현하고, 게이트는 허용·확인·차단만 판정한다.
        // 막히지 않은 첫 후보를 채택한다 — 확인이 필요하다는 이유로 덜 적합한 후보로
        // 물러나면, 큰 변화일수록 사용자에게 물어보지 않게 된다.
        for (variant in candidates(request, cap, effect)) {
            val adaptations = deriveAdaptations(request, variant)
            val decision = engine.evaluate(table, policyInput(request, adaptations))
            gateVersion = decision.gateVersion

            if (decision.overall == Verdict.DENY) {
                decision.denied.forEach { (adaptation, d) ->
                    if (adaptation !in denials) denials[adaptation] = d.ruleId
                    d.explanation?.let { if (it !in denialExplanations) denialExplanations += it }
                }
                continue
            }
            return PlanOutcome.Planned(
                buildPlan(request, variant, cap, effect, decision.gateVersion, decision.overall)
            )
        }

        return PlanOutcome.Blocked(gateVersion, denials, denialExplanations)
    }

    /**
     * 후보 순서가 곧 선호 순서다.
     * 밀도(선호에 가까운 것) → 노출(가리지 않은 것) → 수단(상황에 맞는 것).
     * 앞선 후보가 정책에 막히면 다음으로 물러난다.
     */
    private fun candidates(request: PlanRequest, cap: Cap, effect: ContextEffect): List<Variant> {
        val fixed = isFixed(request)
        val preferred = request.proposal.preferredDensity
        val adapted = candidateDensities(preferred, cap.density)
        // 고정이면 **적응하지 않은 형태가 첫 후보**다. 막히면 적응 후보로 물러난다 —
        // 사용자가 고른 고정이 안전·법규 규칙까지 이기지는 않는다.
        // 고정은 **맥락 상한만** 무시한다. 표면 상한은 사실이므로 손목에 상세를 밀어 넣지 않는다.
        val unadapted = if (preferred.ordinal > cap.surface.ordinal) cap.surface else preferred
        val densities = if (fixed) (listOf(unadapted) + adapted).distinct() else adapted

        // 민감 콘텐츠가 있으면 "가린 변형"도 후보에 넣는다. 그대로 보여주기가 막혔을 때
        // 전부 포기(Blocked)하는 대신 가리고 작업을 이어가게 하기 위해서다 (PrivacyVeil).
        // 가림은 맥락 최적화가 아니라 프라이버시 보호이므로 고정의 대상이 아니다.
        val veils = if (hasSensitiveContent(request)) listOf(false, true) else listOf(false)

        val adaptedModalities = context.modalityCandidates(effect, request.proposal.allowedModalities)
            .ifEmpty { listOf(Modality.VISUAL) }
        val modalities = if (fixed && Modality.VISUAL in request.proposal.allowedModalities) {
            (listOf(Modality.VISUAL) + adaptedModalities).distinct()
        } else {
            adaptedModalities
        }

        val target = targetSize(request, effect)
        return densities.flatMap { d ->
            veils.flatMap { v -> modalities.map { m -> Variant(d, v, m, target) } }
        }
    }

    /**
     * 사용자가 형태 고정을 골랐는가 (`userSettings.adaptation`).
     *
     * 계약의 `adaptationLevel` 어휘를 그대로 쓴다 — 컴포넌트가 선언하는 상한과 같은 말로
     * 사용자가 자기 상한을 정하는 것이다. 기본은 가변(`fluid`)이다.
     *
     * 고정은 **맥락 최적화만** 멈춘다. 프라이버시 가림, 확인 요구, 표면 제약은 그대로다 —
     * 그것들은 취향이 아니라 보호이기 때문이다.
     */
    private fun isFixed(request: PlanRequest): Boolean =
        request.userSettings["adaptation"] == "fixed" || isLayoutLocked(request)

    /**
     * 접근성 잠금도 고정의 한 형태다 — 더 강하게 말한 같은 뜻이다.
     *
     * 잠금이 적응을 거부하기만 하면 후보가 모두 막혀 **새 내용조차 오지 않는다.**
     * 사용자가 요구한 것은 "형태를 바꾸지 마라"이지 "아무것도 보여주지 마라"가
     * 아니므로, 적응하지 않은 형태를 후보에 넣어 내용은 계속 흐르게 한다.
     */
    private fun isLayoutLocked(request: PlanRequest): Boolean =
        request.userSettings["layoutStabilityLock"] == true

    /**
     * 목표 크기 결정 — **사용자 설정이 상황 추정을 이긴다.**
     *
     * 추정으로 키운 버튼이 사용자가 정해 둔 크기를 덮으면, 설정이 설정이 아니게 된다.
     * `layoutStabilityLock`이 밀도 최적화를 이기는 것과 같은 자리다.
     */
    private fun targetSize(request: PlanRequest, effect: ContextEffect): TargetSize {
        val chosen = request.userSettings["targetSize"] as? String
        TargetSize.entries.firstOrNull { it.wire == chosen }?.let { return it }
        // 형태를 고정한 사용자에게 상황을 근거로 버튼 크기를 바꾸지 않는다
        if (isFixed(request)) return TargetSize.STANDARD
        return context.targetFor(effect.precisionLoad)
    }

    /**
     * 밀도 상한과 그 근거.
     *
     * `basis`가 있으면 이 계획이 **추정에 근거해** 형태를 바꿨다는 뜻이며,
     * 사용자에게 추정임을 알려야 한다 (ConfidenceBadge, HIG §9).
     */
    private data class Cap(
        val density: Density,
        val basis: Contribution?,
        /** 표면이 물리적으로 감당하는 상한. **사실이므로 고정도 이것을 넘지 못한다.** */
        val surface: Density,
    )

    private fun densityCap(request: PlanRequest, effect: ContextEffect): Cap {
        // 표면 제약은 사실이지 추정이 아니다 — 배지의 근거가 될 수 없다.
        val surfaceCap = when (request.target.surface) {
            "watch", "glasses" -> Density.SUMMARY // 글랜서블 표면은 요약이 상한
            else -> Density.DETAIL
        }
        val attentionCap = context.capFor(effect.attentionLoad)
        val effective = if (attentionCap.ordinal < surfaceCap.ordinal) attentionCap else surfaceCap

        // 맥락이 없었다면 보여줬을 밀도. 이보다 더 조이지 못한 추정은 결과를 바꾸지 않았으므로
        // 설명도 배지도 붙이지 않는다 — 바뀌지 않은 것을 바꿨다고 말하지 않기 위해서다.
        val baseline = minOf(surfaceCap.ordinal, request.proposal.preferredDensity.ordinal)
        val basis = if (attentionCap.ordinal < baseline) effect.dominant else null

        return Cap(effective, basis, surfaceCap)
    }

    private fun candidateDensities(preferred: Density, cap: Density): List<Density> {
        val start = if (preferred.ordinal > cap.ordinal) cap else preferred
        // 선호(또는 상한)에서 summary까지 가벼운 쪽으로 내려간다
        return (start.ordinal downTo Density.SUMMARY.ordinal).map { Density.entries[it] }
    }

    private fun hasSensitiveContent(request: PlanRequest): Boolean =
        request.proposal.components.any { it.privacy != "public" }

    private fun deriveAdaptations(request: PlanRequest, variant: Variant): List<String> {
        val adaptations = mutableListOf<String>()
        if (variant.density != request.proposal.preferredDensity) adaptations += "densityChange"
        if (variant.density == Density.DETAIL) adaptations += "longText"
        // 가린 변형은 민감 내용을 노출하지 않으므로 exposePersonal을 요청하지 않는다
        if (hasSensitiveContent(request) && !variant.veiled) adaptations += "exposePersonal"
        // 수단을 바꾸는 것은 큰 변화다 — 정책이 별도로 판단하게 이름을 붙여 올린다
        if (variant.modality != Modality.VISUAL) adaptations += "modalityChange"
        // 목표 크기가 바뀌면 배치가 바뀐다. 게이트를 지나지 않으면 레이아웃을
        // 고정해 둔 사용자에게도 버튼이 커진다 — 잠금이 반만 걸리는 셈이다.
        if (variant.target != TargetSize.STANDARD) adaptations += "targetChange"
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
        variant: Variant,
        cap: Cap,
        effect: ContextEffect,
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
            modality = variant.modality,
            components = renderComponents(
                request.proposal, request.target.surface, variant.density, variant.veiled,
                request.activeNode, variant.target, request.attribution, effect.handsFree,
            ) + confidenceBadge(cap.basis),
            trigger = request.trigger,
            explanation = explanation(request, variant, cap, effect),
            revertToken = request.snapshotRef,
            minHoldMs = 3000,
            gateVersion = gateVersion,
            verdict = verdict,
            // 확인은 **실행과 다른 채널로 되읽는다** (`nontouch-input.md` §2.1). 음성으로
            // 부른 것을 음성으로 되읽으면 오인식의 원인(소음·억양·동음이의)이 확인
            // 단계에서도 그대로 작동한다. 진동이 그 수단인 이유는 §2.1의 표에 있다 —
            // 음성 인식을 무너뜨리는 원인을 **하나도 공유하지 않는** 유일한 채널이다.
            //
            // 관문이 없으면 값도 없다 — 되읽을 것이 없는데 채널을 적으면 화면이
            // 있지도 않은 확인을 준비하게 된다.
            confirmVia = when {
                verdict != Verdict.REQUIRE_CONFIRMATION -> null
                effect.handsFree -> Modality.HAPTIC
                else -> Modality.VISUAL
            },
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
        activeNode: String?,
        targetSize: TargetSize,
        attribution: Map<String, AgentAttribution>,
        handsFree: Boolean,
    ): List<PlanComponent> {
        val components = mutableListOf<PlanComponent>()
        // 손을 쓸 수 없으면 행동은 눌리는 것이 아니라 **불리는 것**이다 (`nontouch-input.md`).
        // 계약이 `implementation`을 자유 문자열로 두었으므로 어휘를 늘리지 않고 값만 바꾼다.
        val actionImpl = if (handsFree) "voiceCommand" else "button"

        // 제안자가 실행할 수 없다고 말한 조각은 표면으로 넘긴다. **손이 자유로운지와
        // 무관하다** — 목소리로 부르든 눌러서 부르든 실행하는 주체는 그대로다
        fun implFor(c: ProposalComponent): String = if (c.byHost) "hostAction" else actionImpl
        // 에이전트가 늘어도 손목이 넓어지지는 않는다. 표면이 감당할 만큼만 싣되,
        // 무엇을 남길지는 지금 하려는 일이 정한다.
        val ordered = prioritize(proposal.components, activeNode)
        val shown = ordered.take(componentBudget(surface))
        val withheld = ordered.size - shown.size

        // 글랜서블 표면(워치·글래스)에서는 글을 쓰지 않는다 — 상세도 작성도 다른 기기로 넘긴다
        val glanceable = surface == "watch" || surface == "glasses"

        for (c in shown) {
            val hide = veiled && c.privacy != "public"
            // 가린 자리에서는 쓸 수 없다 — 보내지 않은 내용을 고칠 수는 없기 때문이다
            val composing = c.compose != null && !hide && !glanceable
            val contentPattern = when {
                hide -> "PrivacyVeil"
                glanceable -> "GlanceCapsule"
                // 작성 영역은 밀도로 접지 않는다. 접으면 쓰던 사람이 마칠 방법을 잃는다.
                composing -> "Detail"
                density == Density.SUMMARY -> "List"
                else -> "Detail"
            }
            // 가린 컴포넌트에는 내용을 아예 싣지 않는다 — 숨기는 게 아니라 보내지 않는 것이다
            val inlineDetails = !hide && density != Density.SUMMARY

            // **들일지는 여기서 정한다.** 프레임 안은 계획이 통제하지 못한다 —
            // 밀도도 가림도 음성 대체도 그 안에서 멈춘다. 안을 통제하지 못하니
            // **들일지 말지를** 통제한다.
            //
            // 웹에서만 들인다. 워치·글래스에 웹페이지를 띄우면 **화면이 통째로
            // 어긋나고**, 그것은 이 축이 막으려던 바로 그것이다. 가려야 하는 조각도
            // 들이지 않는다 — 프레임 안을 가릴 방법이 없다.
            val embedding = c.embed != null && surface == "web" && !hide && !composing

            // **프레임을 못 들이면 그림으로 내려간다.** 사다리의 둘째 칸이다 —
            // 스크립트도 자격도 오리진도 없이 «무엇이 있는지»만 보인다.
            //
            // **가리는 조각에는 쓰지 않는다.** 그림 안을 가릴 방법이 없는 것은
            // 프레임과 같다. 작성 중인 자리도 아니다 — 그림은 입력을 받지 못한다.
            //
            // 표면은 가리지 않는다: 워치에서도 그림 하나는 보일 수 있고, 밀도가
            // 요약이면 계획이 이 조각 자체를 뺀다.
            val showingImage = !embedding && c.image != null && !hide && !composing
            components += PlanComponent(
                componentId = c.role,
                pattern = contentPattern,
                density = density,
                implementation = when {
                    composing -> "composeField"
                    embedding -> "embeddedSurface"
                    showingImage -> "imageSurface"
                    else -> null
                },
                draft = if (composing) c.compose else null,
                embed = if (embedding) c.embed else null,
                image = if (showingImage) c.image else null,
                sourceAgent = c.sourceAgent,
                // 등급과 부담 파티는 조회의 산출이지 제안의 내용이 아니다 — 에이전트가
                // 실어 보낸 값을 그대로 쓰면 자기 등급을 자기가 선언하는 것이 된다.
                // 없으면 붙이지 않는다. 짐작한 등급을 붙이는 것보다 방어선에서 거부되는
                // 편이 낫다 — 짐작은 화면에서 사실처럼 보인다.
                agentTier = c.sourceAgent?.let { attribution[it]?.tier },
                bearingParty = c.sourceAgent?.let { attribution[it]?.bearingParty },
                factual = c.factual,
                // 에이전트가 낸 추정에는 신뢰도를 함께 싣는다 (society F3)
                confidence = if (c.factual) null else c.confidence ?: proposal.confidence,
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
                    implementation = actionImpl,
                    actionId = "act.reveal",
                    targetSize = targetSize,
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
                    implementation = implFor(c),
                    actionId = "act.$action",
                    targetSize = targetSize,
                    risk = c.risk,
                    accessibility = Accessibility(name = c.actionLabels[action] ?: action),
                )
            }
        }

        // 조용히 자르면 사용자는 무언가 빠진 줄도 모른다 — 몇 건이 어디에 있는지 말한다.
        if (withheld > 0) {
            components += PlanComponent(
                componentId = "overflow",
                pattern = "DeviceHandoff",
                text = listOf("${withheld}건은 큰 화면에서 볼 수 있습니다"),
                accessibility = Accessibility(
                    name = "다른 기기에서 ${withheld}건 더 보기",
                    description = "이 화면이 담을 수 있는 양을 넘어 나머지는 싣지 않았습니다",
                ),
            )
        }
        return components
    }

    /**
     * 지금 하려는 일과 가까운 조각을 앞에 둔다.
     *
     * 자리가 모자랄 때 남길 것을 에이전트의 신뢰 등급으로 고르면, 신뢰할 만하지만
     * 지금 무관한 내용이 손목을 차지한다. 같은 순위 안에서는 융합 순서(신뢰 등급)를
     * 지키므로 안정적이다.
     */
    private fun prioritize(
        components: List<ProposalComponent>,
        activeNode: String?,
    ): List<ProposalComponent> {
        if (activeNode == null) return components
        return components.sortedBy {
            when (it.servesNode) {
                activeNode -> 0        // 지금 단계를 섬기는 조각
                null -> 1              // 어느 단계에도 매이지 않는 조각
                else -> 2              // 다른 단계를 섬기는 조각
            }
        }
    }

    /**
     * 표면이 한 번에 담을 수 있는 콘텐츠 조각 수.
     *
     * 손목에서 카드를 넘기게 만들면 "1~3초 확인"이 아니게 된다.
     */
    private fun componentBudget(surface: String): Int = when (surface) {
        "watch", "glasses" -> 1
        else -> Int.MAX_VALUE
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
        variant: Variant,
        cap: Cap,
        effect: ContextEffect,
    ): String {
        val basis = cap.basis
        return when {
            variant.veiled && request.target.surface == "publicDisplay" ->
                "공용 화면이라 개인 내용을 가렸습니다"
            variant.veiled -> "주변에 다른 사람이 있어 개인 내용을 가렸습니다"
            // 수단 변경이 가장 큰 변화이므로 먼저 설명한다
            variant.modality != Modality.VISUAL -> {
                val cause = effect.dominantFor(Modality.VISUAL)?.rule?.situation
                val means = modalityWord(variant.modality)
                if (cause != null) {
                    "$cause${KoreanParticle.ro(cause)} 보여 $means${KoreanParticle.ro(means)} 안내합니다"
                } else {
                    "$means${KoreanParticle.ro(means)} 안내합니다"
                }
            }
            // 고정 때문에 적응을 멈춘 것이라면 그 사실을 먼저 말한다. 뒤로 밀면
            // "걷는 중으로 보여 표준으로 표시합니다"처럼 바뀌지 않은 것을 바꿨다고 말하게 된다.
            isFixed(request) && contextWantedChange(request, cap, effect) ->
                if (isLayoutLocked(request)) {
                    "레이아웃 고정 설정에 따라 화면 구성을 그대로 둡니다"
                } else {
                    "고정 설정에 따라 화면 구성을 그대로 둡니다"
                }
            // 어느 맥락이 상한을 정했는지 그 맥락의 표현으로 설명한다
            basis != null -> {
                val situation = basis.rule.situation
                val densityWord = densityWord(variant.density)
                "$situation${KoreanParticle.ro(situation)} 보여 " +
                    "$densityWord${KoreanParticle.ro(densityWord)} 표시합니다"
            }
            variant.density != request.proposal.preferredDensity ->
                "화면 특성에 맞춰 표시 밀도를 조정했습니다"
            // 목표 크기만 바뀐 경우도 자동 변경이다. 설명 없이 버튼이 커지면
            // 사용자는 이유를 모른 채 화면이 달라진 것을 본다 (약속 2).
            // 밀도·수단이 함께 바뀐 경우에는 그쪽 설명이 이미 같은 상황을 말한다.
            variant.target == TargetSize.LARGE -> {
                // 사용자가 정한 것이면 추정이라고 말하지 않는다
                if (request.userSettings["targetSize"] != null) {
                    "설정에 따라 누르는 자리를 크게 표시합니다"
                } else {
                    val situation = effect.dominantForInput?.rule?.situation
                    if (situation != null) {
                        "$situation${KoreanParticle.ro(situation)} 보여 누르는 자리를 크게 했습니다"
                    } else {
                        "누르는 자리를 크게 했습니다"
                    }
                }
            }
            else -> "요청된 구성으로 표시합니다"
        }
    }

    /** 고정이 아니었다면 맥락이 형태를 바꿨을 상황인가. */
    private fun contextWantedChange(
        request: PlanRequest,
        cap: Cap,
        effect: ContextEffect,
    ): Boolean =
        cap.density.ordinal < minOf(cap.surface.ordinal, request.proposal.preferredDensity.ordinal) ||
            context.targetFor(effect.precisionLoad) != TargetSize.STANDARD ||
            context.modalityCandidates(effect, request.proposal.allowedModalities)
                .firstOrNull().let { it != null && it != Modality.VISUAL }

    private fun modalityWord(modality: Modality): String = when (modality) {
        Modality.VISUAL -> "화면"
        Modality.SPEECH -> "음성"
        Modality.AUDIO -> "소리"
        Modality.HAPTIC -> "진동"
    }

    private fun densityWord(density: Density): String = when (density) {
        Density.SUMMARY -> "요약"
        Density.STANDARD -> "표준"
        Density.DETAIL -> "상세"
    }
}
