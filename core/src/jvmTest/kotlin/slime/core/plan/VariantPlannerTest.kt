package slime.core.plan

import slime.core.continuity.DraftPolicy
import slime.core.policy.PolicyCompiler
import slime.core.policy.PolicyEngine
import slime.core.policy.RuleTable
import slime.core.policy.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class VariantPlannerTest {

    private val planner = VariantPlanner(PolicyEngine())

    private fun defaultTable(): RuleTable =
        PolicyCompiler.compile(
            javaClass.getResourceAsStream("/policy-source/default.yaml")!!
                .readBytes().decodeToString()
        ).table

    private fun proposal() = IntentProposal(
        proposalId = "01J6TEST",
        taskId = "trip.plan.seoul",
        agentId = "mentor.travel",
        trustTier = "domain",
        components = listOf(
            ProposalComponent(
                role = "optionComparison",
                contentRef = "artifact://travel/options/7",
                actions = listOf("select", "expand", "save"),
                risk = "low",
                privacy = "personal",
                summary = "3박 4일 · 8월 12–15일",
                details = listOf("항공: KE001", "숙소: 명동 2박"),
            )
        ),
        preferredDensity = Density.STANDARD,
        confidence = 0.91,
        expiresAt = "2026-08-02T10:15:00+09:00",
    )

    private fun request(
        surface: String,
        deviceRef: String = "device:$surface.a",
        facts: List<ContextFactView> = emptyList(),
        userSettings: Map<String, Any?> = emptyMap(),
        taskRisk: String = "low",
    ) = PlanRequest(
        taskId = "trip.plan.seoul",
        stateVersion = 12,
        taskRisk = taskRisk,
        proposal = proposal(),
        target = DeviceView(deviceRef, surface),
        facts = facts,
        userSettings = userSettings,
        trigger = "context:mobility",
        snapshotRef = "snapshot://task/seoul/v12",
    )

    private val walking = ContextFactView(
        "cf-91", "mobility", "walking", 0.86,
        sources = listOf("watch.imu"), sensitivity = "behavioral",
    )

    @Test
    fun watchWhileWalkingProducesSummaryGlanceWithSingleAction() {
        val outcome = planner.plan(defaultTable(), request("watch", facts = listOf(walking)))

        val planned = assertIs<PlanOutcome.Planned>(outcome)
        val plan = planned.plan
        assertEquals(Verdict.ALLOW, plan.verdict)
        assertEquals("device:watch.a", plan.target)
        assertEquals(listOf("cf-91"), plan.contextFactIds)

        val patterns = plan.components.map { it.pattern }
        assertEquals(listOf("GlanceCapsule", "SemanticAction"), patterns, "워치는 요약 + 1차 행동 하나")
        assertEquals(Density.SUMMARY, plan.components.first().density)
        assertEquals("act.select", plan.components[1].actionId)
        assertEquals("snapshot://task/seoul/v12", plan.revertToken)
        assertTrue(plan.explanation.isNotBlank())
    }

    @Test
    fun layoutLockWhileWalkingKeepsTheFormAndStillDeliversContent() {
        // 잠금이 적응을 거부하기만 하면 후보가 모두 막혀 새 내용조차 오지 않는다.
        // 사용자가 요구한 것은 "형태를 바꾸지 마라"이지 "아무것도 보여주지 마라"가 아니다.
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request(
                    "foldable",
                    facts = listOf(ContextFactView("cf-92", "mobility", "walking", 0.9)),
                    userSettings = mapOf("layoutStabilityLock" to true),
                )
            )
        ).plan

        assertEquals(Density.STANDARD, plan.components.first().density, "형태는 그대로")
        assertTrue(plan.components.any { it.pattern == "SemanticAction" }, "내용과 행동은 온다")
        assertEquals("레이아웃 고정 설정에 따라 화면 구성을 그대로 둡니다", plan.explanation)
    }

    @Test
    fun layoutLockStillBlocksWhenEvenTheUnadaptedFormIsDenied() {
        // 잠금이 무력해진 것이 아니다 — 적응하지 않은 형태마저 막히면 여전히 차단된다.
        // 긴급 상황은 모든 적응을 막으므로 물러설 후보가 없다.
        val outcome = planner.plan(
            defaultTable(),
            request("foldable", userSettings = mapOf("layoutStabilityLock" to true))
                .copy(emergencyActive = true),
        )
        assertIs<PlanOutcome.Blocked>(outcome)
    }

    @Test
    fun layoutLockWithoutWalkingKeepsPreferredDensity() {
        // 정지 상태: 선호 밀도(standard) 후보는 densityChange가 없으므로 잠금과 충돌하지 않는다
        val outcome = planner.plan(
            defaultTable(),
            request("foldable", userSettings = mapOf("layoutStabilityLock" to true))
        )

        val planned = assertIs<PlanOutcome.Planned>(outcome)
        assertEquals(Verdict.ALLOW, planned.plan.verdict)
        assertEquals(Density.STANDARD, planned.plan.components.first().density)
    }

    @Test
    fun personalContentOnPublicDisplayIsVeiledNotAbandoned() {
        // 전부 포기하는 대신 가리고 보여준다 — 다만 공용 화면에서는 원문 보기를 제공하지 않는다
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("publicDisplay"))
        ).plan

        assertEquals("PrivacyVeil", plan.components.first().pattern)
        assertEquals("공용 화면이라 개인 내용을 가렸습니다", plan.explanation)
        assertTrue(
            plan.components.none { it.actionId == "act.reveal" },
            "공용 화면에서는 누구나 누를 수 있으므로 원문 보기를 두지 않는다",
        )
    }

    @Test
    fun bystanderPresenceVeilsContentButKeepsRevealForTheOwner() {
        val bystander = ContextFactView("cf-soc", "socialContext", "bystanderPresent", 0.9)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(bystander)))
        ).plan

        assertEquals("PrivacyVeil", plan.components.first().pattern)
        assertEquals("주변에 다른 사람이 있어 개인 내용을 가렸습니다", plan.explanation)
        val reveal = plan.components.single { it.actionId == "act.reveal" }
        assertEquals("가린 내용 보기", reveal.accessibility?.name, "본인은 원문을 확인할 수 있어야 한다")
    }

    @Test
    fun noVeilWhenThereIsNoExposureRisk() {
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable"))
        ).plan
        assertTrue(plan.components.none { it.pattern == "PrivacyVeil" })
    }

    @Test
    fun lowConfidenceBystanderDoesNotVeil() {
        val faint = ContextFactView("cf-soc", "socialContext", "bystanderPresent", 0.4)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(faint)))
        ).plan
        assertTrue(plan.components.none { it.pattern == "PrivacyVeil" })
    }

    @Test
    fun highRiskTaskYieldsRequireConfirmationPlan() {
        val outcome = planner.plan(defaultTable(), request("foldable", taskRisk = "high"))

        val planned = assertIs<PlanOutcome.Planned>(outcome)
        assertEquals(Verdict.REQUIRE_CONFIRMATION, planned.plan.verdict, "Propose 경로로 사용자 승인 대기")
        assertEquals(Density.STANDARD, planned.plan.components.first().density, "확인 후보 중 선호 밀도 우선")
    }

    @Test
    fun estimateShapedPlanCarriesAConfidenceBadge() {
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(walking)))
        ).plan

        val badge = plan.components.single { it.pattern == "ConfidenceBadge" }
        assertEquals(0.86, badge.confidence)
        assertEquals("context.mobility", badge.componentId)
        assertEquals("추정: walking", badge.accessibility?.name)
    }

    @Test
    fun surfaceConstraintIsAFactSoItCarriesNoBadge() {
        // 워치가 작다는 것은 추정이 아니다 — 배지를 붙이면 추정과 사실이 뒤섞인다
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("watch"))
        ).plan
        assertTrue(plan.components.none { it.pattern == "ConfidenceBadge" })
    }

    @Test
    fun lowConfidenceFactDoesNotShapeThePlanAndAddsNoBadge() {
        val uncertain = ContextFactView("cf-93", "mobility", "walking", 0.55)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(uncertain)))
        ).plan

        assertEquals(Density.STANDARD, plan.components.first().density, "임계 미만 추정은 형태를 바꾸지 않는다")
        assertTrue(plan.components.none { it.pattern == "ConfidenceBadge" })
    }

    @Test
    fun summaryDensityFoldsDetailsIntoProgressiveReveal() {
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(walking)))
        ).plan

        val content = plan.components.first()
        assertEquals(listOf("3박 4일 · 8월 12–15일"), content.text, "요약 밀도에서는 요약만 펼쳐 둔다")

        val reveal = plan.components.single { it.pattern == "ProgressiveReveal" }
        assertEquals(listOf("항공: KE001", "숙소: 명동 2박"), reveal.text)
        assertEquals("자세히 보기", reveal.accessibility?.name)
    }

    @Test
    fun standardDensityShowsDetailsInlineWithoutAReveal() {
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable"))
        ).plan

        assertEquals(
            listOf("3박 4일 · 8월 12–15일", "항공: KE001", "숙소: 명동 2박"),
            plan.components.first().text,
        )
        assertTrue(plan.components.none { it.pattern == "ProgressiveReveal" })
    }

    @Test
    fun glanceableSurfaceGetsNoDetailsAtAll() {
        // 워치에서 상세를 펴게 하면 손목에서 긴 작업을 하게 된다 — 다른 기기로 넘긴다
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("watch"))
        ).plan
        assertTrue(plan.components.none { it.pattern == "ProgressiveReveal" })
        assertEquals(listOf("3박 4일 · 8월 12–15일"), plan.components.first().text)
    }

    @Test
    fun veiledComponentCarriesNoContentAtAll() {
        val bystander = ContextFactView("cf-soc", "socialContext", "bystanderPresent", 0.9)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(bystander)))
        ).plan

        val veil = plan.components.first()
        assertEquals("PrivacyVeil", veil.pattern)
        assertTrue(veil.text.isEmpty(), "가림은 숨기는 게 아니라 기기로 보내지 않는 것이다")
        assertTrue(
            plan.components.none { it.pattern == "ProgressiveReveal" },
            "가린 내용을 펼칠 수 있게 두면 가린 의미가 없다",
        )
    }

    @Test
    fun everyFactUsedIsDisclosedEvenIfItChangedNothing() {
        // 임계 미만이라 형태를 바꾸지 못한 추정도 수집·사용된 것은 사실이다
        val faint = ContextFactView(
            "cf-99", "mobility", "walking", 0.4,
            sources = listOf("watch.imu"), sensitivity = "behavioral",
        )
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(faint)))
        ).plan

        assertEquals(
            listOf(SensingDisclosure("mobility", listOf("watch.imu"), "behavioral")),
            plan.sensing,
        )
        assertTrue(
            plan.components.none { it.pattern == "ConfidenceBadge" },
            "공개는 수집 사실을, 배지는 형태 변경을 알린다 — 목적이 다르다",
        )
    }

    @Test
    fun planWithoutFactsDisclosesNothing() {
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable"))
        ).plan
        assertTrue(plan.sensing.isEmpty())
    }

    @Test
    fun aDifferentContextAxisReachesTheSameOutcomeWithItsOwnWording() {
        // 플래너에는 손 가용성에 대한 코드가 없다 — 규칙 표만으로 동작해야 한다
        val noHands = ContextFactView(
            "cf-hand", "handAvailability", "none", 0.9,
            sources = listOf("glasses.vision"), sensitivity = "behavioral",
        )
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(noHands)))
        ).plan

        assertEquals(Density.SUMMARY, plan.components.first().density)
        assertEquals("손을 쓸 수 없는 상태로 보여 요약으로 표시합니다", plan.explanation)
        assertEquals(0.9, plan.components.single { it.pattern == "ConfidenceBadge" }.confidence)
    }

    @Test
    fun aContextThatChangedNothingIsNotAnnouncedAsAChange() {
        // 시끄러운 곳은 소리를 쓰지 않을 이유지만, 시각만 허용된 제안에서는
        // 어떤 축도 움직이지 않는다. 결과가 같으므로 설명도 배지도 붙이지 않는다.
        val loud = ContextFactView("cf-noise", "noiseLevel", "loud", 0.9)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(loud)))
        ).plan

        assertEquals(Density.STANDARD, plan.components.first().density)
        assertEquals("요청된 구성으로 표시합니다", plan.explanation)
        assertTrue(plan.components.none { it.pattern == "ConfidenceBadge" })
    }

    @Test
    fun oneHandedUseWidensTheTargetsAndSaysWhy() {
        // 한 손 사용은 밀도를 바꾸지 않는다(상한이 표준인데 제안도 표준이다).
        // 그렇다고 아무것도 안 하면, 정작 누르기 어려워진 쪽을 손대지 않는 것이다.
        val oneHand = ContextFactView("cf-hand", "handAvailability", "oneHand", 0.9)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(oneHand)))
        ).plan

        assertEquals(Density.STANDARD, plan.components.first().density, "밀도는 그대로다")
        val actions = plan.components.filter { it.pattern == "SemanticAction" }
        assertTrue(actions.isNotEmpty())
        assertTrue(actions.all { it.targetSize == TargetSize.LARGE }, "$actions")
        assertEquals(
            "한 손만 쓸 수 있는 상태로 보여 누르는 자리를 크게 했습니다",
            plan.explanation,
            "설명 없이 버튼이 커지면 사용자는 이유를 모른 채 화면이 달라진 것을 본다",
        )
    }

    @Test
    fun aSteadyHandKeepsTheStandardTarget() {
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable"))
        ).plan
        val actions = plan.components.filter { it.pattern == "SemanticAction" }
        assertTrue(actions.all { it.targetSize == TargetSize.STANDARD }, "$actions")
    }

    @Test
    fun aUserSettingBeatsTheSituationalGuess() {
        // 추정으로 키운 버튼이 사용자가 정해 둔 크기를 덮으면 설정이 설정이 아니게 된다
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request("foldable", userSettings = mapOf("targetSize" to "large")),
            )
        ).plan
        val actions = plan.components.filter { it.pattern == "SemanticAction" }
        assertTrue(actions.all { it.targetSize == TargetSize.LARGE }, "$actions")
        assertEquals(
            "설정에 따라 누르는 자리를 크게 표시합니다",
            plan.explanation,
            "사용자가 정한 것을 추정이라고 말하지 않는다",
        )
    }

    @Test
    fun aUserWhoRefusesBigTargetsKeepsThemStandard() {
        val oneHand = ContextFactView("cf-hand", "handAvailability", "oneHand", 0.9)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request(
                    "foldable", facts = listOf(oneHand),
                    userSettings = mapOf("targetSize" to "standard"),
                ),
            )
        ).plan
        val actions = plan.components.filter { it.pattern == "SemanticAction" }
        assertTrue(actions.all { it.targetSize == TargetSize.STANDARD }, "$actions")
    }

    @Test
    fun aLockedLayoutStopsTheButtonsFromResizingToo() {
        // 밀도만 막고 목표 크기를 두면 잠금이 반만 걸린다.
        // 한 손 감지는 밀도를 바꾸지 않으므로 이 경로가 실제로 열려 있었다.
        val oneHand = ContextFactView("cf-hand", "handAvailability", "oneHand", 0.9)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request(
                    "foldable", facts = listOf(oneHand),
                    userSettings = mapOf("layoutStabilityLock" to true),
                ),
            )
        ).plan
        val actions = plan.components.filter { it.pattern == "SemanticAction" }
        assertTrue(actions.all { it.targetSize == TargetSize.STANDARD }, "$actions")
        assertEquals("레이아웃 고정 설정에 따라 화면 구성을 그대로 둡니다", plan.explanation)
    }

    @Test
    fun fixedKeepsThePreferredFormAndStillShowsContent() {
        // 고정은 "형태를 바꾸지 마라"이지 "아무것도 보여주지 마라"가 아니다
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request(
                    "foldable", facts = listOf(walking),
                    userSettings = mapOf("adaptation" to "fixed"),
                ),
            )
        ).plan
        assertEquals(Density.STANDARD, plan.components.first().density, "선호 밀도를 지킨다")
        assertEquals("고정 설정에 따라 화면 구성을 그대로 둡니다", plan.explanation)
        assertTrue(plan.components.any { it.pattern == "SemanticAction" }, "내용과 행동은 그대로 온다")
    }

    @Test
    fun fluidIsTheDefault() {
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(walking)))
        ).plan
        assertEquals(Density.SUMMARY, plan.components.first().density)
    }

    @Test
    fun fixedDoesNotStopTheTargetFromStayingStandard() {
        val oneHand = ContextFactView("cf-hand", "handAvailability", "oneHand", 0.9)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request(
                    "foldable", facts = listOf(oneHand),
                    userSettings = mapOf("adaptation" to "fixed"),
                ),
            )
        ).plan
        val actions = plan.components.filter { it.pattern == "SemanticAction" }
        assertTrue(actions.all { it.targetSize == TargetSize.STANDARD }, "$actions")
    }

    @Test
    fun fixedDoesNotDisablePrivacyProtection() {
        // 고정은 취향이고 가림은 보호다 — 취향이 보호를 끄면 안 된다
        val bystander = ContextFactView("cf-soc", "socialContext", "bystanderPresent", 0.9)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request(
                    "foldable", facts = listOf(bystander),
                    userSettings = mapOf("adaptation" to "fixed"),
                ),
            )
        ).plan
        assertEquals("PrivacyVeil", plan.components.first().pattern)
    }

    @Test
    fun fixedDoesNotPushDetailOntoAWatch() {
        // 고정은 맥락 상한만 무시한다. 표면이 감당하지 못하는 것은 취향의 문제가 아니다.
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request("watch").copy(
                    proposal = proposal().copy(preferredDensity = Density.DETAIL),
                    userSettings = mapOf("adaptation" to "fixed"),
                ),
            )
        ).plan
        assertEquals(Density.SUMMARY, plan.components.first().density, "표면 상한은 사실이다")
    }

    @Test
    fun handsUnavailableDoesNotPretendBiggerButtonsHelp() {
        // 손을 아예 못 쓰는 상황에 목표를 키우면 보살핀 척만 하게 된다.
        // 필요한 것은 비터치 입력이고, **이제 그것이 있다**(아래 시험).
        val noHands = ContextFactView("cf-hand", "handAvailability", "none", 0.9)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(noHands)))
        ).plan
        val actions = plan.components.filter { it.pattern == "SemanticAction" }
        assertTrue(actions.all { it.targetSize == TargetSize.STANDARD }, "$actions")
    }

    @Test
    fun handsUnavailableTurnsActionsIntoVoiceCommands() {
        // 위 시험이 «큰 버튼이 답이 아니다»를 고정한다. 이것은 **무엇이 답인가**를 고정한다.
        val noHands = ContextFactView("cf-hand", "handAvailability", "none", 0.9)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(noHands)))
        ).plan
        val actions = plan.components.filter { it.pattern == "SemanticAction" }
        assertTrue(actions.isNotEmpty(), "행동이 하나도 없으면 이 시험은 아무것도 지키지 않는다")
        assertTrue(actions.all { it.implementation == "voiceCommand" }, "$actions")
        // 부를 이름이 없으면 부를 수 없다 — 음성 명령에서는 이 값이 곧 낱말이다
        assertTrue(actions.all { !it.accessibility?.name.isNullOrEmpty() }, "$actions")
    }

    @Test
    fun handsAvailableKeepsButtons() {
        // 맥락이 없으면 바뀌지 않는다. 새 축이 조용히 기본값을 바꾸지 않게 고정한다.
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable"))
        ).plan
        val actions = plan.components.filter { it.pattern == "SemanticAction" }
        assertTrue(actions.isNotEmpty())
        assertTrue(actions.all { it.implementation == "button" }, "$actions")
    }

    @Test
    fun oneHandKeepsButtonsAndGrowsThem() {
        // 한 손은 정도의 문제다 — 큰 버튼이 답이고 마이크를 열 이유가 아니다.
        val oneHand = ContextFactView("cf-hand", "handAvailability", "oneHand", 0.9)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(oneHand)))
        ).plan
        val actions = plan.components.filter { it.pattern == "SemanticAction" }
        assertTrue(actions.isNotEmpty())
        assertTrue(actions.all { it.implementation == "button" }, "$actions")
        assertTrue(actions.all { it.targetSize == TargetSize.LARGE }, "$actions")
    }

    @Test
    fun theSameContextIsAnnouncedWhenItActuallyConstrains() {
        // 같은 맥락이라도 제안이 상세를 원했다면 상한이 결과를 바꾼 것이다
        val oneHand = ContextFactView("cf-hand", "handAvailability", "oneHand", 0.9)
        val detailed = proposal().copy(preferredDensity = Density.DETAIL)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request("foldable", facts = listOf(oneHand)).copy(proposal = detailed),
            )
        ).plan

        assertEquals(Density.STANDARD, plan.components.first().density)
        assertEquals("한 손만 쓸 수 있는 상태로 보여 표준으로 표시합니다", plan.explanation)
    }

    @Test
    fun accumulatedContextsTightenTheCapTogether() {
        val oneHand = ContextFactView("cf-hand", "handAvailability", "oneHand", 0.9)
        val busy = ContextFactView("cf-att", "attentionLoad", "high", 0.8)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(oneHand, busy)))
        ).plan

        assertEquals(Density.SUMMARY, plan.components.first().density, "각각으로는 부족해도 겹치면 요약까지 내려간다")
        assertEquals("다른 일에 집중 중으로 보여 요약으로 표시합니다", plan.explanation)
    }

    @Test
    fun beingUnableToLookAtTheScreenSwitchesToSpeechThroughThePolicyGate() {
        val blindToScreen = ContextFactView(
            "cf-gaze", "gazeAvailability", "unavailable", 0.9,
            sources = listOf("glasses.eyetracker"), sensitivity = "biometric",
        )
        val spoken = proposal().copy(allowedModalities = setOf(Modality.VISUAL, Modality.SPEECH))
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request("foldable", facts = listOf(blindToScreen)).copy(proposal = spoken),
            )
        ).plan

        assertEquals(Modality.SPEECH, plan.modality)
        assertEquals(Verdict.REQUIRE_CONFIRMATION, plan.verdict, "수단 변경은 큰 변화라 먼저 묻는다")
        assertEquals("화면을 볼 수 없는 상태로 보여 음성으로 안내합니다", plan.explanation)
        assertTrue(
            plan.components.first().text.isNotEmpty(),
            "수단이 바뀌어도 시각 표현은 남는다 — 하나의 감각만 강요하지 않는다",
        )
    }

    @Test
    fun aPinnedVisualModeSurvivesTheContextThatWouldSwitchIt() {
        // 정책이 modalityChange를 막으면 시각 후보로 물러난다 — 계획 자체를 포기하지 않는다
        val blindToScreen = ContextFactView("cf-gaze", "gazeAvailability", "unavailable", 0.9)
        val spoken = proposal().copy(allowedModalities = setOf(Modality.VISUAL, Modality.SPEECH))
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request(
                    "foldable",
                    facts = listOf(blindToScreen),
                    userSettings = mapOf("pinnedVisual" to true),
                ).copy(proposal = spoken),
            )
        ).plan

        assertEquals(Modality.VISUAL, plan.modality, "사용자 고정이 맥락 최적화를 이긴다")
    }

    @Test
    fun noisyPlacesDoNotShrinkTheContent() {
        // 소음이 밀도를 건드리면 안 된다 — 그것이 단일 축 모델의 오류였다
        val loud = ContextFactView("cf-noise", "noiseLevel", "loud", 0.8)
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable", facts = listOf(loud)))
        ).plan

        assertEquals(Density.STANDARD, plan.components.first().density)
        assertEquals(Modality.VISUAL, plan.modality)
        assertEquals("요청된 구성으로 표시합니다", plan.explanation)
    }

    @Test
    fun distributionGivesEachSurfaceItsOwnCompletePlan() {
        val devices = listOf(
            DeviceView("device:foldable.a", "foldable"),
            DeviceView("device:watch.a", "watch"),
        )
        val distribution = planner.distribute(
            defaultTable(),
            request("foldable"),
            devices,
            interactiveDevice = "device:foldable.a",
        )

        val primary = distribution.assignments.single { it.role == DeviceRole.PRIMARY }
        assertEquals("device:foldable.a", primary.device.deviceRef)
        val primaryPlan = distribution.planFor("device:foldable.a")!!
        assertEquals(3, primaryPlan.components.count { it.pattern == "SemanticAction" })

        // 알림 면은 알리는 곳이지 작업하는 곳이 아니다
        val noticePlan = distribution.planFor("device:watch.a")!!
        assertEquals("GlanceCapsule", noticePlan.components.first().pattern)
        assertEquals(Density.SUMMARY, noticePlan.components.first().density)
        assertTrue(
            noticePlan.components.none { it.pattern == "SemanticAction" },
            "누를 수 없는 버튼은 소음이다",
        )
        // 각 계획은 자기 기기를 향한다 — 기기가 자기 방어선으로 검증할 수 있어야 한다
        assertEquals("device:watch.a", noticePlan.target)
    }

    @Test
    fun everySurfaceIsANoticeWhenAnotherDeviceHoldsTheTask() {
        val distribution = planner.distribute(
            defaultTable(),
            request("foldable"),
            listOf(DeviceView("device:foldable.a", "foldable"), DeviceView("device:watch.a", "watch")),
            interactiveDevice = "device:phone.b", // 목록에 없는 기기가 쥐고 있다
        )
        assertTrue(distribution.assignments.all { it.role == DeviceRole.NOTICE })
    }

    @Test
    fun policyDecidesPerSurfaceWithinOneDistribution() {
        // 같은 작업이라도 표면마다 판정이 다르다 — 공용 화면에서는 가려진다
        val distribution = planner.distribute(
            defaultTable(),
            request("foldable"),
            listOf(
                DeviceView("device:foldable.a", "foldable"),
                DeviceView("device:wall.a", "publicDisplay"),
            ),
            interactiveDevice = "device:foldable.a",
        )

        assertEquals("Detail", distribution.planFor("device:foldable.a")!!.components.first().pattern)
        assertEquals("PrivacyVeil", distribution.planFor("device:wall.a")!!.components.first().pattern)
    }

    @Test
    fun twoPrimariesAreImpossibleToExpress() {
        val e = kotlin.runCatching {
            Distribution(
                "t1", 1,
                listOf(
                    Assignment(DeviceView("a", "foldable"), DeviceRole.PRIMARY, PlanOutcome.Blocked("g", emptyMap(), emptyList())),
                    Assignment(DeviceView("b", "watch"), DeviceRole.PRIMARY, PlanOutcome.Blocked("g", emptyMap(), emptyList())),
                ),
            )
        }.exceptionOrNull()
        assertIs<IllegalArgumentException>(e, "조작 주체는 둘일 수 없다 — 소유권 규칙과 같다")
    }

    @Test
    fun aGlanceableSurfaceCarriesOneCardAndSaysWhatItLeftOut() {
        val twoAgents = proposal().copy(
            components = listOf(
                ProposalComponent("optionComparison", "artifact://a", label = "일정", summary = "요약 A"),
                ProposalComponent("weatherNote", "artifact://b", label = "날씨", summary = "요약 B"),
            )
        )
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("watch").copy(proposal = twoAgents))
        ).plan

        assertEquals(
            listOf("optionComparison"),
            plan.components.filter { it.pattern == "GlanceCapsule" }.map { it.componentId },
            "손목에는 한 장만 — 넘기게 만들면 1~3초 확인이 아니다",
        )
        val overflow = plan.components.single { it.pattern == "DeviceHandoff" }
        assertEquals(listOf("1건은 큰 화면에서 볼 수 있습니다"), overflow.text)
        assertEquals("다른 기기에서 1건 더 보기", overflow.accessibility?.name)
    }

    @Test
    fun aLargeSurfaceCarriesEverythingWithNoOverflowNotice() {
        val twoAgents = proposal().copy(
            components = listOf(
                ProposalComponent("optionComparison", "artifact://a", label = "일정", summary = "요약 A"),
                ProposalComponent("weatherNote", "artifact://b", label = "날씨", summary = "요약 B"),
            )
        )
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable").copy(proposal = twoAgents))
        ).plan

        assertEquals(
            listOf("optionComparison", "weatherNote"),
            plan.components.filter { it.pattern == "Detail" }.map { it.componentId },
        )
        assertTrue(plan.components.none { it.pattern == "DeviceHandoff" })
    }

    private fun twoStepProposal() = proposal().copy(
        components = listOf(
            ProposalComponent(
                "optionComparison", "artifact://a", label = "일정", summary = "요약 A",
                servesNode = "itineraryReview",
            ),
            ProposalComponent(
                "weatherNote", "artifact://b", label = "날씨", summary = "요약 B",
                servesNode = "weatherCheck",
            ),
        )
    )

    @Test
    fun theScarceSlotGoesToWhatTheUserIsDoingNow() {
        // 같은 두 조각이라도 지금 단계가 무엇이냐에 따라 손목에 남는 것이 달라진다
        val onItinerary = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request("watch").copy(proposal = twoStepProposal(), activeNode = "itineraryReview"),
            )
        ).plan
        assertEquals(
            listOf("optionComparison"),
            onItinerary.components.filter { it.pattern == "GlanceCapsule" }.map { it.componentId },
        )

        val onWeather = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request("watch").copy(proposal = twoStepProposal(), activeNode = "weatherCheck"),
            )
        ).plan
        assertEquals(
            listOf("weatherNote"),
            onWeather.components.filter { it.pattern == "GlanceCapsule" }.map { it.componentId },
            "신뢰 등급이 높아도 지금 무관하면 자리를 내준다",
        )
    }

    @Test
    fun relevanceAlsoOrdersALargeSurface() {
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request("foldable").copy(proposal = twoStepProposal(), activeNode = "weatherCheck"),
            )
        ).plan
        assertEquals(
            listOf("weatherNote", "optionComparison"),
            plan.components.filter { it.pattern == "Detail" }.map { it.componentId },
            "자리가 넉넉해도 지금 하는 일이 위로 온다",
        )
    }

    @Test
    fun unattachedPiecesRankAboveOtherStepsButBelowTheCurrentOne() {
        val mixed = proposal().copy(
            components = listOf(
                ProposalComponent("otherStep", "artifact://a", label = "다른 단계", summary = "A", servesNode = "confirm"),
                ProposalComponent("general", "artifact://b", label = "공통", summary = "B"),
                ProposalComponent("current", "artifact://c", label = "지금", summary = "C", servesNode = "compose"),
            )
        )
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request("foldable").copy(proposal = mixed, activeNode = "compose"),
            )
        ).plan
        assertEquals(
            listOf("current", "general", "otherStep"),
            plan.components.filter { it.pattern == "Detail" }.map { it.componentId },
        )
    }

    @Test
    fun withoutAnActiveStepTheFusionOrderIsKept() {
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request("foldable").copy(proposal = twoStepProposal()), // activeNode 없음
            )
        ).plan
        assertEquals(
            listOf("optionComparison", "weatherNote"),
            plan.components.filter { it.pattern == "Detail" }.map { it.componentId },
        )
    }

    private fun composeProposal() = proposal().copy(
        components = listOf(
            ProposalComponent(
                role = "messageCompose",
                contentRef = "artifact://society/channel/42/draft",
                actions = listOf("send"),
                privacy = "personal",
                summary = "쓰다 만 답장",
                compose = DraftPolicy.PERSISTED,
                factual = true,
            )
        ),
    )

    @Test
    fun aComposeAreaCarriesItsDraftPolicy() {
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("foldable").copy(proposal = composeProposal()))
        ).plan
        val compose = plan.components.single { it.componentId == "messageCompose" }
        assertEquals("composeField", compose.implementation)
        assertEquals(DraftPolicy.PERSISTED, compose.draft)
        assertEquals(listOf("쓰다 만 답장"), compose.text, "저장된 초안을 그대로 돌려준다")
    }

    @Test
    fun theWristIsNotAPlaceToWrite() {
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(defaultTable(), request("watch").copy(proposal = composeProposal()))
        ).plan
        val compose = plan.components.single { it.componentId == "messageCompose" }
        assertEquals("GlanceCapsule", compose.pattern)
        assertEquals(null, compose.draft, "쓸 수 없는 자리에 초안 정책을 붙이지 않는다")
    }

    @Test
    fun aVeiledAreaCannotBeWrittenIn() {
        // 보내지 않은 내용은 기기에 없다 — 없는 것을 고칠 수는 없다
        val plan = assertIs<PlanOutcome.Planned>(
            planner.plan(
                defaultTable(),
                request(
                    "foldable",
                    facts = listOf(
                        ContextFactView("cf-soc", "socialContext", "bystanderPresent", 0.9)
                    ),
                ).copy(proposal = composeProposal()),
            )
        ).plan
        val compose = plan.components.single { it.componentId == "messageCompose" }
        assertEquals("PrivacyVeil", compose.pattern)
        assertEquals(null, compose.implementation)
    }

    @Test
    fun foldableAllowsUpToThreeActions() {
        val outcome = planner.plan(defaultTable(), request("foldable"))
        val plan = assertIs<PlanOutcome.Planned>(outcome).plan
        val actions = plan.components.filter { it.pattern == "SemanticAction" }
        assertEquals(3, actions.size)
        assertEquals(listOf("act.select", "act.expand", "act.save"), actions.map { it.actionId })
    }
}
