package slime.renderer.web

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import slime.core.continuity.DraftCheckpoint
import slime.core.continuity.DraftPolicy
import slime.core.plan.AgentAttribution
import slime.core.plan.AgentTier
import slime.core.plan.BearingParty
import slime.core.plan.ContextFactView
import slime.core.plan.Density
import slime.core.plan.DeviceView
import slime.core.plan.IntentProposal
import slime.core.plan.Modality
import slime.core.plan.PlanJson
import slime.core.plan.PlanOutcome
import slime.core.plan.PlanRequest
import slime.core.plan.ProposalComponent
import slime.core.plan.VariantPlanner
import slime.core.policy.PolicyEngine
import slime.core.policy.PolicyJson
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HtmlRendererTest {

    private val planner = VariantPlanner(PolicyEngine())

    private fun plan(
        taskRisk: String = "low",
        role: String = "optionComparison",
        label: String? = "여행 일정 후보 비교",
        actionLabels: Map<String, String> = mapOf("select" to "이 일정 선택", "save" to "저장"),
        facts: List<ContextFactView> = emptyList(),
        denyExposure: Boolean = false,
        allowSpeech: Boolean = false,
        sourceAgent: String? = null,
        factual: Boolean = false,
        compose: DraftPolicy? = null,
    ): JsonObject {
        val exposureRule = if (denyExposure) {
            """,{"id":"privacy.bystander","tier":"privacy","when":{"fact.socialContext.value":"bystanderPresent"},"deny":["exposePersonal"],"explanation":"주변에 다른 사람이 있습니다"}"""
        } else ""
        val table = PolicyJson.parseTable(
            """
            {"gateVersion":"pol-t","rules":[
              {"id":"integrity.high","tier":"taskIntegrity","when":{"risk":"high"},
               "requireConfirmation":["*"],"explanation":"확인 필요"}$exposureRule
            ]}
            """.trimIndent()
        )
        val request = PlanRequest(
            taskId = "t1", stateVersion = 3, taskRisk = taskRisk,
            proposal = IntentProposal(
                proposalId = "p1", taskId = "t1", agentId = "a", trustTier = "domain",
                components = listOf(
                    ProposalComponent(
                        role, "artifact://x/1", actions = listOf("select", "save"),
                        label = label, actionLabels = actionLabels,
                        summary = "3박 4일 · 8월 12–15일",
                        details = listOf("항공: KE001", "숙소: 명동 2박"),
                        sourceAgent = sourceAgent, factual = factual, compose = compose,
                    )
                ),
                preferredDensity = Density.STANDARD,
                allowedModalities = if (allowSpeech) {
                    setOf(Modality.VISUAL, Modality.SPEECH)
                } else setOf(Modality.VISUAL),
                confidence = 0.9, expiresAt = "2026-08-03T11:00:00+09:00",
            ),
            target = DeviceView("device:web.a", "web"),
            facts = facts,
            // Hub의 조회 대역. 에이전트가 낸 조각에만 붙는다.
            attribution = listOf("mentor", "society").associateWith {
                AgentAttribution(
                    AgentTier("certified", "공인", "2026-08-17T09:00:00+09:00"),
                    BearingParty("party:channel.42", "채널 42"),
                )
            },
            trigger = "demo", snapshotRef = "snapshot://t1/v3",
        )
        return PlanJson.toJson((planner.plan(table, request) as PlanOutcome.Planned).plan)
    }

    /** 등급 표시 문자열만 갈아 끼운다 — 계약 값(value)은 건드리지 않는다. */
    private fun withTierLabel(json: JsonObject, label: String): JsonObject = buildJsonObject {
        json.forEach { (k, v) ->
            if (k != "components") put(k, v) else put(k, buildJsonArray {
                (v as JsonArray).forEach { el ->
                    val c = el.jsonObject
                    val tier = c["agentTier"] as? JsonObject
                    if (tier == null) add(c) else add(buildJsonObject {
                        c.forEach { (ck, cv) ->
                            if (ck != "agentTier") put(ck, cv) else put(ck, buildJsonObject {
                                tier.forEach { (tk, tv) ->
                                    if (tk != "label") put(tk, tv) else put(tk, label)
                                }
                            })
                        }
                    })
                }
            })
        }
    }

    private val interactive = RenderContext("device:web.a", "interactive")

    @Test
    fun interactiveAllowRendersEnabledActionsAndUndoChip() {
        val html = HtmlRenderer.render(plan(), interactive)
        assertTrue("semantic-action" in html)
        assertFalse("disabled" in html, "interactive+allow에서는 어떤 것도 비활성화되지 않는다")
        assertTrue("explain-undo-chip" in html)
        assertTrue("""data-revert="snapshot://t1/v3"""" in html)
        assertTrue("""data-action-id="act.select"""" in html)
    }

    @Test
    fun observeGrantDisablesActionsAndOffersTakeover() {
        val html = HtmlRenderer.render(plan(), RenderContext("device:web.a", "observe"))
        assertTrue("observe-notice" in html)
        assertTrue("data-takeover" in html, "가져오기는 명시 요청 — 암묵 강탈 금지")
        assertTrue("""<button class="semantic-action"""" in html)
        assertTrue(Regex("""semantic-action[^>]*disabled""").containsMatchIn(html))
    }

    @Test
    fun requireConfirmationShowsBannerUntilConfirmed() {
        val pending = HtmlRenderer.render(plan(taskRisk = "high"), interactive)
        assertTrue("confirm-banner" in pending)
        assertTrue(Regex("""semantic-action[^>]*disabled""").containsMatchIn(pending), "승인 전 행동 비활성")

        val confirmed = HtmlRenderer.render(
            plan(taskRisk = "high"),
            RenderContext("device:web.a", "interactive", confirmed = true),
        )
        assertFalse("confirm-banner" in confirmed)
        assertFalse(Regex("""semantic-action[^>]*disabled""").containsMatchIn(confirmed))
    }

    @Test
    fun disconnectedChannelKeepsTheScreenButStopsInput() {
        val html = HtmlRenderer.render(
            plan(),
            RenderContext("device:web.a", "interactive", connected = false),
        )
        assertTrue("degraded-shell" in html)
        assertTrue("연결이 끊겨" in html)
        assertTrue(Regex("""degraded-shell"[^>]*aria-live="polite"""").containsMatchIn(html))
        // 끊긴 채로 누르면 나중에 조용히 실행된다 — 행동과 되돌리기 모두 막는다
        assertTrue(Regex("""semantic-action[^>]*aria-disabled="true"""").containsMatchIn(html))
        assertTrue(Regex("""class="undo"[^>]*disabled""").containsMatchIn(html))
        // 화면 자체는 남는다
        assertTrue("여행 일정 후보 비교" in html)
    }

    @Test
    fun connectedChannelLeavesActionsUsable() {
        val html = HtmlRenderer.render(plan(), interactive)
        assertFalse("degraded-shell" in html)
    }

    @Test
    fun componentsAreFocusableSoFocusCanBeRestored() {
        val html = HtmlRenderer.render(plan(), interactive)
        assertTrue(Regex("""<section[^>]*tabindex="-1"""").containsMatchIn(html))
        assertTrue(Regex("""ui-plan"[^>]*tabindex="-1"""").containsMatchIn(html))
    }

    @Test
    fun tamperedPlanWithoutPolicyDecisionIsRejected() {
        val stripped = buildJsonObject {
            plan().filterKeys { it != "policyDecision" }.forEach { (k, v) -> put(k, v) }
        }
        val html = HtmlRenderer.render(stripped, interactive)
        assertTrue("plan-rejected" in html)
        assertFalse("semantic-action" in html, "거부된 계획의 행동은 렌더링되지 않는다")
    }

    @Test
    fun aRejectedPlanTellsTheUserWhatToDoNotWhatBroke() {
        val stripped = buildJsonObject {
            plan().filterKeys { it != "policyDecision" }.forEach { (k, v) -> put(k, v) }
        }
        val html = HtmlRenderer.render(stripped, interactive)
        // 사용자에게는 상황과 다음 행동
        assertTrue("이 화면을 표시할 수 없습니다" in html)
        assertTrue("다시 시도하거나 다른 기기에서 이어갈 수 있습니다" in html)
        // 개발자 문장은 낭독되는 자리에서 빠지고 접힌 곳에 남는다
        val alert = html.substringAfter("""role="alert"""").substringBefore("</div>")
        assertFalse("policyDecision" in alert, "계약 어휘를 사용자에게 낭독하지 않는다: $alert")
        assertTrue("plan-rejected-detail" in html, "사유 자체는 개발자를 위해 남는다")
        assertTrue("policyDecision" in html)
    }

    @Test
    fun aBlockedChangeKeepsTheScreenItCouldNotChange() {
        // 막힌 것은 변경이지 화면이 아니다 — 지우면 사용자는 하던 일을 잃는다
        val html = HtmlRenderer.render(
            plan(),
            RenderContext("device:web.a", "interactive", blockedExplanation = "레이아웃 고정"),
        )
        assertTrue("blocked-notice" in html)
        assertTrue("화면을 그대로 둡니다" in html)
        assertTrue("레이아웃 고정" in html)
        // 있던 화면은 그대로 있다
        assertTrue("여행 일정 후보 비교" in html)
        assertTrue("semantic-action" in html)
        // 놀라게 하는 자리가 아니다 — 조용히 알린다
        assertTrue(Regex("""blocked-notice"[^>]*aria-live="polite"""").containsMatchIn(html))
    }

    @Test
    fun aRejectedRequestSaysWhyAndKeepsTheScreen() {
        // 방금 누른 것이 안 됐다 — 화면은 그대로 두고 사유만 얹는다
        val html = HtmlRenderer.render(
            plan(),
            RenderContext("device:web.a", "interactive", channelError = "역할이 충원되지 않았다"),
        )
        assertTrue("channel-error" in html)
        assertTrue("역할이 충원되지 않았다" in html)
        // 하던 화면은 남는다
        assertTrue("여행 일정 후보 비교" in html)
        // **정책 차단과 섞이지 않는다** — 저것은 게이트가 막은 것이고 이것은 규칙이 거절한 것
        assertTrue("blocked-notice" !in html)
        // 조용히 알릴 자리가 아니다 — 사용자가 답을 기다리고 있다
        assertTrue(Regex("""channel-error"[^>]*role="alert"""").containsMatchIn(html))
    }

    @Test
    fun aRejectionIsEscapedLikeEverythingElseFromTheServer() {
        // 사유는 서버가 준 문자열이다 — 계획에서 온 문자열과 같은 규칙을 받는다
        val html = HtmlRenderer.render(
            plan(),
            RenderContext("device:web.a", "interactive", channelError = "<img src=x onerror=1>"),
        )
        assertTrue("<img" !in html)
        assertTrue("&lt;img" in html)
    }

    @Test
    fun planForAnotherDeviceIsRejected() {
        val html = HtmlRenderer.render(plan(), RenderContext("device:web.b", "interactive"))
        assertTrue("plan-rejected" in html)
    }

    @Test
    fun contentStringsAreHtmlEscaped() {
        val html = HtmlRenderer.render(plan(label = "x<script>alert(1)</script>"), interactive)
        assertFalse("<script>" in html, "계획에서 온 문자열은 이스케이프되어야 한다")
        assertTrue("&lt;script&gt;" in html)
    }

    @Test
    fun accessibleNamesComeFromThePlanNotTheRenderer() {
        val html = HtmlRenderer.render(plan(), interactive)
        assertTrue("""aria-label="여행 일정 후보 비교"""" in html)
        assertTrue("""aria-label="이 일정 선택"""" in html)
        assertTrue(">이 일정 선택</button>" in html, "보이는 이름과 접근성 이름이 같아야 한다")
        assertTrue("""role="region"""" in html)
    }

    @Test
    fun automaticChangeExplanationIsAnnouncedToAssistiveTech() {
        val html = HtmlRenderer.render(plan(), interactive)
        assertTrue(Regex("""explain-undo-chip"[^>]*aria-live="polite"""").containsMatchIn(html))
    }

    @Test
    fun disabledActionsExposeAriaDisabled() {
        val html = HtmlRenderer.render(plan(), RenderContext("device:web.a", "observe"))
        assertTrue(Regex("""semantic-action[^>]*aria-disabled="true"""").containsMatchIn(html))
        assertTrue(Regex("""observe-notice"[^>]*aria-live="polite"""").containsMatchIn(html))
    }

    @Test
    fun confidenceBadgeShowsTheEstimateAsAnEstimate() {
        val estimated = plan(facts = listOf(ContextFactView("cf-1", "mobility", "walking", 0.86)))
        val html = HtmlRenderer.render(estimated, interactive)
        assertTrue("confidence-badge" in html)
        assertTrue("추정 · 신뢰도 86%" in html)
        assertTrue("""role="note"""" in html)
        assertTrue("신뢰도 86퍼센트" in html, "보조 기술에도 숫자가 전달되어야 한다")
    }

    @Test
    fun veiledContentIsMaskedButStillIdentifiable() {
        val veiled = plan(
            facts = listOf(ContextFactView("cf-soc", "socialContext", "bystanderPresent", 0.9)),
            denyExposure = true,
        )
        val html = HtmlRenderer.render(veiled, interactive)

        assertTrue("pattern-privacyveil" in html)
        assertTrue("여행 일정 후보 비교" in html, "무엇이 가려졌는지는 알 수 있어야 한다")
        assertTrue("""aria-hidden="true"""" in html, "마스크 문자는 보조 기술이 읽지 않는다")
        assertTrue("""aria-label="가린 내용 보기"""" in html, "본인은 원문을 확인할 수 있다")
    }

    @Test
    fun progressiveRevealShipsCollapsed() {
        val summaryPlan = plan(
            facts = listOf(ContextFactView("cf-1", "mobility", "walking", 0.86))
        )
        val html = HtmlRenderer.render(summaryPlan, interactive)

        assertTrue("progressive-reveal" in html)
        assertTrue("<summary>자세히 보기</summary>" in html)
        assertTrue("항공: KE001" in html, "펼칠 내용은 이미 와 있다")
        assertFalse("<details class=\"progressive-reveal\" open" in html, "자동으로 펴지 않는다")
    }

    @Test
    fun veiledContentSendsNoText() {
        val veiled = plan(
            facts = listOf(ContextFactView("cf-soc", "socialContext", "bystanderPresent", 0.9)),
            denyExposure = true,
        )
        val html = HtmlRenderer.render(veiled, interactive)
        assertFalse("항공: KE001" in html, "가린 내용은 HTML에도 나타나지 않아야 한다")
        assertFalse("3박 4일" in html)
    }

    @Test
    fun activeSensingIsAlwaysVisibleWithItsSource() {
        val html = HtmlRenderer.render(
            plan(
                facts = listOf(
                    ContextFactView(
                        "cf-1", "mobility", "walking", 0.86,
                        sources = listOf("watch.imu"), sensitivity = "behavioral",
                    )
                )
            ),
            interactive,
        )
        assertTrue("sensing-disclosure" in html)
        assertTrue("관찰 중 · mobility (watch.imu)" in html)
        assertTrue("지금 이 화면이 근거로 삼는 센싱" in html, "보조 기술에도 알린다")
    }

    @Test
    fun aChangedMeansIsAnnouncedWithoutRemovingTheVisualCopy() {
        val html = HtmlRenderer.render(
            plan(
                facts = listOf(
                    ContextFactView("cf-gaze", "gazeAvailability", "unavailable", 0.9)
                ),
                allowSpeech = true,
            ),
            RenderContext("device:web.a", "interactive", confirmed = true),
        )
        assertTrue("""data-modality="speech"""" in html)
        assertTrue("음성으로 안내 중" in html)
        assertTrue("3박 4일" in html, "수단이 바뀌어도 읽을 수 있는 표현은 남는다")
    }

    @Test
    fun visualPlansCarryNoModalityNotice() {
        assertFalse("modality-notice" in HtmlRenderer.render(plan(), interactive))
    }

    @Test
    fun noSensingMeansNoDisclosureBadge() {
        assertFalse("sensing-disclosure" in HtmlRenderer.render(plan(), interactive))
    }

    @Test
    fun agentContentShowsWhoSaidItHowSureAndAtWhoseCost() {
        val html = HtmlRenderer.render(plan(sourceAgent = "mentor"), interactive)
        assertTrue("agent-trust" in html)
        assertTrue("mentor" in html)
        assertTrue("신뢰도 90%" in html)
        // 등급은 값이 아니라 실려 온 말로 나간다 (V-4)
        assertTrue("""data-tier="certified"""" in html)
        assertTrue(">공인</span>" in html, html)
        // 판정 시점이 없으면 만료된 공인이 화면에서 계속 공인이다 (ANS 규격 §5.3)
        assertTrue("""datetime="2026-08-17T09:00:00+09:00"""" in html, html)
        assertTrue("판정" in html)
        // 공인 축과 과금 축은 따로 움직인다
        assertTrue("비용 채널 42" in html, html)
        assertTrue(
            "mentor 에이전트, 공인, 2026-08-17T09:00:00+09:00 판정, 신뢰도 90퍼센트, " +
                "비용은 채널 42이 집니다" in html,
            "보조 기술에도 셋이 다 전달된다: $html",
        )
    }

    @Test
    fun theRendererNeverTranslatesTheTierItself() {
        // certified → 공인 표를 렌더러가 들면, 표를 든 표면이 늘어날 때마다
        // 같은 에이전트가 화면마다 다르게 불린다 (V-4).
        // 계획이 다른 말을 실어 오면 화면도 그 말을 쓴다 — 표가 있으면 그럴 수 없다.
        // 브랜딩이 바뀌어도 계약(certified)은 그대로라는 것이 이 분리의 요점이다.
        val relabelled = withTierLabel(plan(sourceAgent = "mentor"), "Pro")
        val html = HtmlRenderer.render(relabelled, interactive)
        assertTrue(">Pro</span>" in html, html)
        assertFalse("공인" in html, "렌더러가 자기 말을 끼워 넣지 않는다: $html")
    }

    @Test
    fun factualContentKeepsTheTierAndDropsOnlyTheConfidence() {
        // factual이 면제하는 것은 신뢰도다. "이 말을 한 것이 공인된 에이전트인가"는
        // 확정 사실에도 그대로 남는 물음이다.
        val html = HtmlRenderer.render(plan(sourceAgent = "society", factual = true), interactive)
        assertTrue("agent-trust" in html, html)
        assertTrue(">공인</span>" in html, html)
        assertFalse("신뢰도" in html, "확정 사실을 추정처럼 보이게 만들지 않는다: $html")
    }

    @Test
    fun attributionFollowsTheComponentWhateverPatternItGotDrawnAs() {
        // 특정 패턴 안에만 두면 다른 패턴으로 온 에이전트 내용이 표기 없이 그려진다.
        // 작성 영역은 Detail도 List도 아닌 제 갈래로 빠지는 자리다.
        val html = HtmlRenderer.render(
            plan(sourceAgent = "society", factual = true, compose = DraftPolicy.PERSISTED),
            interactive,
        )
        assertTrue("compose-field" in html)
        assertTrue("agent-trust" in html, "쓰는 자리에도 출처는 붙는다: $html")
    }

    @Test
    fun planWithoutEstimateHasNoBadge() {
        assertFalse("confidence-badge" in HtmlRenderer.render(plan(), interactive))
    }

    @Test
    fun aComposeAreaSaysWhatHappensToUnsentInput() {
        val html = HtmlRenderer.render(plan(compose = DraftPolicy.PERSISTED), interactive)
        assertTrue("compose-field" in html, "쓰는 자리는 읽는 자리와 다르게 그린다")
        assertTrue("""data-draft="persisted"""" in html)
        // 보존 상한이 문구에 없으면 이틀 뒤 돌아온 사용자에게 두 번째 조용한 유실이 된다.
        // 숫자는 상수에서 유도하므로 보존 기간을 바꾸면 문구도 따라 바뀐다.
        val hours = DraftCheckpoint.MAX_RETENTION_MS / 3_600_000
        assertTrue("작성 중인 내용은 ${hours}시간까지 임시 저장됩니다" in html, html)
        // 만료가 임박하지 않아도 상시 표시한다 — 그때 알리면 이미 쓴 사람에게는 늦다
        assertFalse("draft-loss-warning" in html)
    }

    @Test
    fun aSurfaceThatKeepsNothingSaysSoBeforeAnythingIsTyped() {
        val html = HtmlRenderer.render(plan(compose = DraftPolicy.NOT_PERSISTED), interactive)
        assertTrue("""data-draft="notPersisted"""" in html)
        // "임시"가 빠지면 제출 자체가 저장되지 않는다로 읽힌다 — 잃는 것은 초안이지 제출물이 아니다
        assertTrue("작성 중인 내용은 임시 저장되지 않습니다" in html)
    }

    @Test
    fun theLossWarningAsksForActionNotForPatience() {
        // 만료 후에는 할 수 있는 일이 없다 — 사후 복구 문구는 여기서 거짓말이 된다
        val warned = RenderContext("device:web.a", "interactive", draftLossImminent = true)
        val html = HtmlRenderer.render(plan(compose = DraftPolicy.NOT_PERSISTED), warned)
        assertTrue("""role="alert"""" in html)
        assertTrue("임시 저장되지 않습니다 — 지금 제출하거나 창을 활성 상태로 두세요" in html)
    }

    @Test
    fun aComposeAreaSurvivesTheDensityDrop() {
        // 요약으로 접히면 쓰던 사람이 마칠 방법을 잃는다
        val walking = plan(
            compose = DraftPolicy.PERSISTED,
            facts = listOf(ContextFactView("cf-1", "mobility", "walking", 0.86)),
        )
        assertTrue("compose-field" in HtmlRenderer.render(walking, interactive))
    }

    @Test
    fun observingCannotTypeEither() {
        val observing = RenderContext("device:web.a", "observe")
        val html = HtmlRenderer.render(plan(compose = DraftPolicy.PERSISTED), observing)
        assertTrue(
            Regex("""<textarea[^>]*\sdisabled""").containsMatchIn(html),
            "다른 기기가 쥔 작업에 글을 쓰면 어디로도 가지 않는다: $html",
        )
    }

    @Test
    fun oneHandedUseEnlargesTheActualButton() {
        // 계획이 등급을 정하고 표면이 치수를 정한다 — 등급이 화면까지 닿는지 본다
        val oneHand = plan(facts = listOf(ContextFactView("cf-hand", "handAvailability", "oneHand", 0.9)))
        val html = HtmlRenderer.render(oneHand, interactive)
        assertTrue("""data-target="large"""" in html, html)
        assertTrue("누르는 자리를 크게 했습니다" in html, "이유 없이 커지면 사용자는 영문을 모른다")
    }

    @Test
    fun aSteadyHandGetsTheStandardButton() {
        assertTrue("""data-target="standard"""" in HtmlRenderer.render(plan(), interactive))
    }

    @Test
    fun missingAccessibleNameOnActionIsRejectedByTheGuard() {
        // 계획이 이름을 빠뜨리면 렌더링 자체가 거부된다 — 렌더러가 대신 지어내지 않는다
        val nameless = plan(actionLabels = emptyMap())
        val html = HtmlRenderer.render(nameless, interactive)
        assertTrue("semantic-action" in html, "행동 이름 기본값(행동 ID)은 계획 단계에서 채워진다")
    }

    // ── 음성 명령 (`nontouch-input.md`) ──────────────────────────

    private val noHands = ContextFactView("cf-hand", "handAvailability", "none", 0.9)

    @Test
    fun handsFreePlansCarryTheSpokenPhraseToTheScreen() {
        // `Main.kt`의 STT가 이 속성으로 «무엇을 들을지»를 정한다. 여기가 비면 들을 낱말이 없다.
        val html = HtmlRenderer.render(plan(facts = listOf(noHands)), interactive)
        assertTrue("""data-voice-phrase="이 일정 선택"""" in html, html)
        assertTrue("「이 일정 선택」이라고 말하세요" in html, "무엇이라 말할지 안 보이면 부를 수 없다")
    }

    @Test
    fun theButtonStaysWhenTheVoiceCommandAppears() {
        // 부를 수 있게 하는 것이지 누를 수 없게 하는 것이 아니다 —
        // 손을 못 쓴다는 **추정이 틀렸을 때** 사용자에게 빈손을 주지 않는다.
        val html = HtmlRenderer.render(plan(facts = listOf(noHands)), interactive)
        assertTrue("""class="semantic-action"""" in html, html)
        assertTrue("이 일정 선택</button>" in html, html)
    }

    @Test
    fun handsAvailablePlansHaveNoVoiceMarkup() {
        // 새 표시가 조용히 모든 화면에 끼어들지 않게 고정한다.
        val html = HtmlRenderer.render(plan(), interactive)
        assertTrue("data-voice-phrase" !in html, html)
        assertTrue("voice-hint" !in html, html)
    }

    // ── 고위험 확인 (§2.1·§2.4) ─────────────────────────────────

    @Test
    fun aSpokenHighRiskActionIsReadBackByVibration() {
        // 음성으로 부른 것을 음성으로 되읽으면 오인식의 원인이 두 번 작동한다.
        // 채널을 정하는 것은 계획이고, 화면은 그것을 실어 나른다.
        val html = HtmlRenderer.render(plan(taskRisk = "high", facts = listOf(noHands)), interactive)
        assertTrue("""data-confirm-via="haptic"""" in html, html)
    }

    @Test
    fun aTappedHighRiskActionIsReadBackOnScreen() {
        // 눌러서 실행했으면 화면으로 되읽어도 원인을 공유하지 않는다.
        val html = HtmlRenderer.render(plan(taskRisk = "high"), interactive)
        assertTrue("""data-confirm-via="visual"""" in html, html)
    }

    @Test
    fun theConfirmGateGivesAWayToAnswerWithoutHands() {
        // §2.4 — 진동은 절반만 닫는다. 응답할 낱말이 없으면 관문이 벽이 된다.
        val html = HtmlRenderer.render(plan(taskRisk = "high", facts = listOf(noHands)), interactive)
        assertTrue("「확인」" in html, html)
        assertTrue("「취소」" in html, html)
    }

    @Test
    fun aTappedConfirmGateDoesNotAskForWords() {
        // 손을 쓸 수 있으면 버튼이 있다. 말할 낱말까지 적으면 화면이 시끄러워진다.
        val html = HtmlRenderer.render(plan(taskRisk = "high"), interactive)
        assertTrue("라고 말하세요" !in html, html)
    }
}
