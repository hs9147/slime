package slime.core.plan

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import slime.core.continuity.DraftPolicy
import slime.core.policy.PolicyEngine
import slime.core.policy.PolicyJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * commonTest — JVM·JS 양쪽 실행. 모든 렌더러의 최후 방어선이
 * 플랫폼과 무관하게 동일하게 동작함을 보장한다.
 */
class PlanGuardTest {

    private val table = PolicyJson.parseTable(
        """{"gateVersion":"pol-guard","rules":[]}"""
    )

    /** Hub의 조회 대역. 에이전트가 낸 조각에는 이 값이 붙어야 방어선을 지난다. */
    private val attribution = listOf("mentor", "society", "a").associateWith {
        AgentAttribution(
            AgentTier("certified", "공인", "2026-08-17T09:00:00+09:00"),
            BearingParty("party:solo.t", "내 계정"),
        )
    }

    private fun baseRequest(
        facts: List<ContextFactView> = emptyList(),
        components: List<ProposalComponent> = listOf(
            ProposalComponent("summary", "artifact://x/1", actions = listOf("open"))
        ),
    ): PlanRequest = PlanRequest(
        taskId = "t1", stateVersion = 3, taskRisk = "low",
        proposal = IntentProposal(
            proposalId = "p1", taskId = "t1", agentId = "a", trustTier = "domain",
            components = components,
            preferredDensity = Density.STANDARD,
            confidence = 0.9, expiresAt = "2026-08-03T11:00:00+09:00",
        ),
        target = DeviceView("device:web.a", "web"),
        facts = facts,
        attribution = attribution,
        trigger = "demo", snapshotRef = "snapshot://t1/v3",
    )

    private fun validPlan(facts: List<ContextFactView> = emptyList()): JsonObject {
        val planner = VariantPlanner(PolicyEngine())
        val request = PlanRequest(
            taskId = "t1", stateVersion = 3, taskRisk = "low",
            proposal = IntentProposal(
                proposalId = "p1", taskId = "t1", agentId = "a", trustTier = "domain",
                components = listOf(
                    ProposalComponent("summary", "artifact://x/1", actions = listOf("open"))
                ),
                preferredDensity = Density.STANDARD,
                confidence = 0.9, expiresAt = "2026-08-03T11:00:00+09:00",
            ),
            target = DeviceView("device:web.a", "web"),
            facts = facts,
            trigger = "demo", snapshotRef = "snapshot://t1/v3",
        )
        val plan = (planner.plan(table, request) as PlanOutcome.Planned).plan
        return PlanJson.toJson(plan)
    }

    @Test
    fun plannerOutputPassesTheGuard() {
        val result = PlanGuard.validate(validPlan(), expectedDevice = "device:web.a")
        val accepted = assertIs<PlanGuard.Result.Accepted>(result)
        assertEquals("allow", accepted.verdict)
    }

    @Test
    fun planWithoutPolicyDecisionIsRejected() {
        val stripped = buildJsonObject {
            validPlan().filterKeys { it != "policyDecision" }.forEach { (k, v) -> put(k, v) }
        }
        val result = PlanGuard.validate(stripped)
        val rejected = assertIs<PlanGuard.Result.Rejected>(result)
        assertTrue(rejected.reasons.any { "policyDecision" in it })
    }

    @Test
    fun planWithoutRevertTokenIsRejected() {
        val base = validPlan()
        val brokenAdaptation = buildJsonObject {
            (base["adaptation"] as JsonObject).filterKeys { it != "revertToken" }
                .forEach { (k, v) -> put(k, v) }
        }
        val broken = buildJsonObject {
            base.forEach { (k, v) -> if (k == "adaptation") put(k, brokenAdaptation) else put(k, v) }
        }
        val rejected = assertIs<PlanGuard.Result.Rejected>(PlanGuard.validate(broken))
        assertTrue(rejected.reasons.any { "revertToken" in it })
    }

    @Test
    fun unknownPatternIsRejected() {
        val base = validPlan()
        val injected = buildJsonObject {
            base.forEach { (k, v) ->
                if (k == "components") {
                    put(k, kotlinx.serialization.json.buildJsonArray {
                        add(buildJsonObject {
                            put("componentId", kotlinx.serialization.json.JsonPrimitive("evil"))
                            put("pattern", kotlinx.serialization.json.JsonPrimitive("ArbitraryWebView"))
                        })
                    })
                } else put(k, v)
            }
        }
        val rejected = assertIs<PlanGuard.Result.Rejected>(PlanGuard.validate(injected))
        assertTrue(rejected.reasons.any { "ArbitraryWebView" in it })
    }

    @Test
    fun planForAnotherDeviceIsRejected() {
        val result = PlanGuard.validate(validPlan(), expectedDevice = "device:web.b")
        val rejected = assertIs<PlanGuard.Result.Rejected>(result)
        assertTrue(rejected.reasons.any { "다른 장치" in it })
    }

    @Test
    fun veilCarryingContentIsRejected() {
        val leaking = buildJsonObject {
            put("specVersion", kotlinx.serialization.json.JsonPrimitive("slime.ui-plan/1.0"))
            put("target", kotlinx.serialization.json.JsonPrimitive("device:web.a"))
            put("components", kotlinx.serialization.json.buildJsonArray {
                add(buildJsonObject {
                    put("componentId", kotlinx.serialization.json.JsonPrimitive("secret"))
                    put("pattern", kotlinx.serialization.json.JsonPrimitive("PrivacyVeil"))
                    put("text", kotlinx.serialization.json.buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("계좌 1234-5678"))
                    })
                })
            })
            put("adaptation", buildJsonObject {
                put("trigger", kotlinx.serialization.json.JsonPrimitive("t"))
                put("explanation", kotlinx.serialization.json.JsonPrimitive("가림"))
                put("revertToken", kotlinx.serialization.json.JsonPrimitive("snapshot://x"))
            })
            put("policyDecision", buildJsonObject {
                put("gateVersion", kotlinx.serialization.json.JsonPrimitive("g"))
                put("verdict", kotlinx.serialization.json.JsonPrimitive("allow"))
                put("auditRef", kotlinx.serialization.json.JsonPrimitive("a"))
            })
        }
        val rejected = assertIs<PlanGuard.Result.Rejected>(PlanGuard.validate(leaking))
        assertTrue(
            rejected.reasons.any { "가림이 아니다" in it },
            "가린 컴포넌트가 내용을 싣고 오면 이미 기기에 도착한 것이다: ${rejected.reasons}",
        )
    }

    @Test
    fun planThatUsedSensingWithoutDisclosingItIsRejected() {
        val base = validPlan(facts = listOf(ContextFactView("cf-1", "mobility", "walking", 0.86)))
        val hidden = buildJsonObject {
            base.filterKeys { it != "sensing" }.forEach { (k, v) -> put(k, v) }
        }
        val rejected = assertIs<PlanGuard.Result.Rejected>(PlanGuard.validate(hidden))
        assertTrue(
            rejected.reasons.any { "관찰 사실을 숨긴" in it },
            "센싱을 쓰고도 밝히지 않으면 사용자가 알 방법이 없다: ${rejected.reasons}",
        )
    }

    @Test
    fun planUsingSensingAndDisclosingItPasses() {
        val plan = validPlan(facts = listOf(ContextFactView("cf-1", "mobility", "walking", 0.86)))
        assertIs<PlanGuard.Result.Accepted>(PlanGuard.validate(plan))
    }

    @Test
    fun agentContentWithoutATrustMarkerIsRejected() {
        // F3의 근거·신뢰 표기는 조용히 실패하는 종류다 — 빠져도 화면은 멀쩡해 보인다
        val plan = VariantPlanner(PolicyEngine()).plan(
            table,
            baseRequest(
                components = listOf(
                    ProposalComponent(
                        "agentResponse", "artifact://x/1",
                        summary = "이 일정을 추천합니다", sourceAgent = "mentor",
                    )
                ),
            ),
        )
        val json = PlanJson.toJson((plan as PlanOutcome.Planned).plan)
        // 플래너는 제안 confidence를 물려주므로 통과해야 한다
        assertIs<PlanGuard.Result.Accepted>(PlanGuard.validate(json))

        // 신뢰도가 빠진 계획은 거부된다
        val stripped = buildJsonObject {
            json.forEach { (k, v) ->
                if (k == "components") {
                    put(k, kotlinx.serialization.json.buildJsonArray {
                        (v as kotlinx.serialization.json.JsonArray).forEach { el ->
                            add(buildJsonObject {
                                (el as JsonObject).filterKeys { it != "confidence" }
                                    .forEach { (ck, cv) -> put(ck, cv) }
                            })
                        }
                    })
                } else put(k, v)
            }
        }
        val rejected = assertIs<PlanGuard.Result.Rejected>(PlanGuard.validate(stripped))
        assertTrue(rejected.reasons.any { "신뢰 표기 없음" in it }, "${rejected.reasons}")
    }

    @Test
    fun factualAgentContentNeedsNoTrustMarker() {
        // 시스템 공지는 에이전트 추정이 아니라 확정 사실 — 신뢰도를 붙이면 의미를 흐린다
        val plan = VariantPlanner(PolicyEngine()).plan(
            table,
            baseRequest(
                components = listOf(
                    ProposalComponent(
                        "systemNotice", "artifact://x/2",
                        summary = "파티 상태가 Contracting으로 바뀌었습니다",
                        sourceAgent = "society", factual = true,
                    )
                ),
            ),
        )
        val json = PlanJson.toJson((plan as PlanOutcome.Planned).plan)
        assertIs<PlanGuard.Result.Accepted>(PlanGuard.validate(json))

        val content = json["components"]!!.jsonArray.first().jsonObject
        assertTrue(content["confidence"] == null, "확정 사실에는 신뢰도를 싣지 않는다")
    }

    @Test
    fun aComposeAreaMustSayWhatHappensToUnsentInput() {
        // 밝히지 않으면 렌더러가 짐작하게 되고, 짐작이 틀리면 사용자는 없는 안전을 믿는다
        val planner = VariantPlanner(PolicyEngine())
        val json = PlanJson.toJson(
            (planner.plan(
                table,
                baseRequest(
                    components = listOf(
                        ProposalComponent(
                            "messageCompose", "artifact://x/1",
                            summary = "쓰던 글", compose = DraftPolicy.PERSISTED, factual = true,
                        )
                    ),
                ),
            ) as PlanOutcome.Planned).plan
        )
        assertIs<PlanGuard.Result.Accepted>(PlanGuard.validate(json, expectedDevice = "device:web.a"))

        val stripped = buildJsonObject {
            json.forEach { (k, v) ->
                if (k == "components") {
                    put(k, kotlinx.serialization.json.buildJsonArray {
                        (v as kotlinx.serialization.json.JsonArray).forEach { el ->
                            add(buildJsonObject {
                                (el as JsonObject).filterKeys { it != "draft" }
                                    .forEach { (ck, cv) -> put(ck, cv) }
                            })
                        }
                    })
                } else put(k, v)
            }
        }
        val rejected = assertIs<PlanGuard.Result.Rejected>(PlanGuard.validate(stripped))
        assertTrue(rejected.reasons.any { "draft 정책 없음" in it }, "${rejected.reasons}")
    }

    @Test
    fun actionWithoutAccessibleNameIsRejected() {
        val base = validPlan()
        val stripped = buildJsonObject {
            base.forEach { (k, v) ->
                if (k == "components") {
                    put(k, kotlinx.serialization.json.buildJsonArray {
                        (v as kotlinx.serialization.json.JsonArray).forEach { el ->
                            val c = el as JsonObject
                            add(buildJsonObject {
                                c.filterKeys { it != "accessibility" }.forEach { (ck, cv) -> put(ck, cv) }
                            })
                        }
                    })
                } else put(k, v)
            }
        }
        val rejected = assertIs<PlanGuard.Result.Rejected>(PlanGuard.validate(stripped))
        assertTrue(
            rejected.reasons.any { "accessibility.name" in it },
            "이름 없는 행동은 보조 기술로 조작할 수 없다: ${rejected.reasons}",
        )
    }

    // ── K-1 공인 등급 · G-8 부담 파티 ────────────────────────────────────────

    /** 에이전트가 낸 조각 하나짜리 계획. attribution을 주면 붙고, 안 주면 안 붙는다. */
    private fun agentPlan(
        attribution: Map<String, AgentAttribution> = this.attribution,
        factual: Boolean = false,
    ): JsonObject {
        val request = baseRequest(
            components = listOf(
                ProposalComponent(
                    "agentResponse", "artifact://x/1",
                    summary = "이 일정을 추천합니다", sourceAgent = "mentor", factual = factual,
                )
            ),
        ).copy(attribution = attribution)
        val plan = VariantPlanner(PolicyEngine()).plan(table, request)
        return PlanJson.toJson((plan as PlanOutcome.Planned).plan)
    }

    /** 첫 컴포넌트의 한 필드만 갈아 끼운다. */
    private fun withFirstComponent(json: JsonObject, edit: (JsonObject) -> JsonObject): JsonObject =
        buildJsonObject {
            json.forEach { (k, v) ->
                if (k != "components") put(k, v) else put(k, kotlinx.serialization.json.buildJsonArray {
                    (v as kotlinx.serialization.json.JsonArray).forEachIndexed { i, el ->
                        add(if (i == 0) edit(el.jsonObject) else el)
                    }
                })
            }
        }

    private fun tier(
        value: String = "certified",
        label: String = "공인",
        evaluatedAt: String = "2026-08-17T09:00:00+09:00",
    ): JsonObject = buildJsonObject {
        put(
            "agentTier",
            buildJsonObject {
                if (value.isNotEmpty()) put("value", value)
                if (label.isNotEmpty()) put("label", label)
                if (evaluatedAt.isNotEmpty()) put("evaluatedAt", evaluatedAt)
            },
        )
    }

    private fun replaceTier(json: JsonObject, replacement: JsonObject?): JsonObject =
        withFirstComponent(json) { c ->
            buildJsonObject {
                c.filterKeys { it != "agentTier" }.forEach { (k, v) -> put(k, v) }
                replacement?.get("agentTier")?.let { put("agentTier", it) }
            }
        }

    @Test
    fun aPlannerThatCannotLookUpTheTierEmitsNoneAndTheGuardCatchesIt() {
        // 조회에 실패했을 때 짐작한 등급을 붙이면 화면에서는 사실처럼 보인다.
        // 붙이지 않는 쪽을 택했으므로, 그 계획은 기기에서 거부되어야 한다.
        val rejected = assertIs<PlanGuard.Result.Rejected>(
            PlanGuard.validate(agentPlan(attribution = emptyMap()))
        )
        assertTrue(rejected.reasons.any { "공인 등급 없음" in it }, "${rejected.reasons}")
        assertTrue(rejected.reasons.any { "부담 파티 없음" in it }, "${rejected.reasons}")
    }

    @Test
    fun aTierOutsideTheContractVocabularyIsRejected() {
        // 열거를 계약에 고정해 두는 이유는 모르는 값이 화면에 그대로 새지 않게 하는 것이다
        val json = replaceTier(agentPlan(), tier(value = "premium"))
        val rejected = assertIs<PlanGuard.Result.Rejected>(PlanGuard.validate(json))
        assertTrue(rejected.reasons.any { "계약 밖의 등급 값" in it }, "${rejected.reasons}")
    }

    @Test
    fun aTierWithoutAnEvaluationTimeIsRejected() {
        // 저장된 등급은 실제 등급이 아니다 (ANS 규격 §5.3) —
        // 시점이 없으면 만료된 공인이 화면에서 계속 공인이다
        val json = replaceTier(agentPlan(), tier(evaluatedAt = ""))
        val rejected = assertIs<PlanGuard.Result.Rejected>(PlanGuard.validate(json))
        assertTrue(rejected.reasons.any { "판정 시점 없음" in it }, "${rejected.reasons}")
    }

    @Test
    fun aTierWithoutADisplayStringIsRejected() {
        // 렌더러가 만들지 않으므로(V-4), 실려 오지 않으면 화면은 등급을 보일 수 없다
        val json = replaceTier(agentPlan(), tier(label = ""))
        val rejected = assertIs<PlanGuard.Result.Rejected>(PlanGuard.validate(json))
        assertTrue(rejected.reasons.any { "표시 문자열 없음" in it }, "${rejected.reasons}")
    }

    @Test
    fun factualContentIsExemptFromConfidenceButNotFromTheTier() {
        // factual이 면제하는 것은 신뢰도다. "이 말을 한 것이 공인된 에이전트인가"는
        // 추정이든 확정 사실이든 같은 물음이므로 등급은 그대로 요구한다.
        val json = agentPlan(factual = true)
        assertIs<PlanGuard.Result.Accepted>(PlanGuard.validate(json))
        val component = json["components"]!!.jsonArray.first().jsonObject
        assertTrue(component["confidence"] == null, "확정 사실에는 신뢰도를 싣지 않는다")
        assertEquals(
            "certified",
            component["agentTier"]!!.jsonObject["value"]!!.jsonPrimitive.content,
        )

        val stripped = replaceTier(json, null)
        val rejected = assertIs<PlanGuard.Result.Rejected>(PlanGuard.validate(stripped))
        assertTrue(rejected.reasons.any { "공인 등급 없음" in it }, "${rejected.reasons}")
    }

    @Test
    fun theBearingPartyTravelsWithTheComponentThatCostsSomething() {
        // 공인 축과 과금 축은 따로 움직인다 — 등급 하나가 이것을 덮지 않는다
        val component = agentPlan()["components"]!!.jsonArray.first().jsonObject
        val party = component["bearingParty"]!!.jsonObject
        assertEquals("party:solo.t", party["partyId"]!!.jsonPrimitive.content)
        assertEquals("내 계정", party["label"]!!.jsonPrimitive.content)
    }

    @Test
    fun contentWithNoAgentBehindItNeedsNeither() {
        // 시스템이 낸 조각에 등급을 요구하면 없는 출처를 만들게 된다.
        // 기존 소비자의 계획이 새 필드 없이도 그대로 지나야 한다.
        assertIs<PlanGuard.Result.Accepted>(PlanGuard.validate(validPlan()))
    }

    // ── 확인 채널 (`nontouch-input.md` §2.1) ────────────────────

    /**
     * 확인 관문이 열린 계획. `verdict`와 `confirmVia`, 그리고 실행 수단을 갈아 끼워
     * 거절을 확인한다 — **관문과 실행 수단이 만나는 자리가 §2.1이다.**
     */
    private fun gatedPlan(
        implementation: String = "voiceCommand",
        confirmVia: String? = "haptic",
        verdict: String = "requireConfirmation",
    ): JsonObject {
        val base = validPlan()
        return buildJsonObject {
            base.forEach { (k, v) ->
                when (k) {
                    "components" -> put(k, kotlinx.serialization.json.buildJsonArray {
                        add(buildJsonObject {
                            put("componentId", "c.act")
                            put("pattern", "SemanticAction")
                            put("implementation", implementation)
                            put("actionId", "act.pay")
                            put("risk", "high")
                            put("accessibility", buildJsonObject { put("name", "결제") })
                        })
                    })
                    "policyDecision" -> put(k, buildJsonObject {
                        (v as JsonObject).forEach { (dk, dv) -> if (dk != "verdict") put(dk, dv) }
                        put("verdict", verdict)
                        confirmVia?.let { put("confirmVia", it) }
                    })
                    else -> put(k, v)
                }
            }
        }
    }

    @Test
    fun aGatedPlanMustSayHowItIsConfirmed() {
        // 밝히지 않으면 렌더러가 짐작한다. 짐작이 틀려도 화면은 멀쩡해 보이고,
        // 사용자는 확인을 받았다고 믿는다 — 조용히 실패하는 종류다.
        val rejected = assertIs<PlanGuard.Result.Rejected>(
            PlanGuard.validate(gatedPlan(confirmVia = null))
        )
        assertTrue(rejected.reasons.any { "확인 채널 없음" in it }, "${rejected.reasons}")
    }

    @Test
    fun confirmingSpeechWithSpeechIsRejected() {
        // 음성으로 오인식된 명령을 음성으로 되읽으면 **같은 원인이 두 번 작동한다.**
        // 두 번 물어 두 번 잘못 아는 것이 한 번 잘못 아는 것보다 나쁘다 —
        // 사용자가 확인했다는 기록이 남기 때문이다.
        val rejected = assertIs<PlanGuard.Result.Rejected>(
            PlanGuard.validate(gatedPlan(confirmVia = "speech"))
        )
        assertTrue(rejected.reasons.any { "확인 수단이 실행 수단과 같음" in it }, "${rejected.reasons}")
    }

    @Test
    fun hapticConfirmationOfASpokenActionPasses() {
        // 진동은 음성 인식을 무너뜨리는 원인을 하나도 공유하지 않는다.
        assertIs<PlanGuard.Result.Accepted>(PlanGuard.validate(gatedPlan()))
    }

    @Test
    fun aTappedPlanMayBeConfirmedOnScreen() {
        // 눌러서 실행했으면 화면으로 되읽어도 원인을 공유하지 않는다.
        assertIs<PlanGuard.Result.Accepted>(
            PlanGuard.validate(gatedPlan(implementation = "button", confirmVia = "visual"))
        )
    }

    @Test
    fun speechConfirmationIsFineWhenNothingIsSpoken() {
        // 실행이 버튼이면 음성 되읽기가 원인을 공유하지 않는다 — §2.1은
        // «음성 금지»가 아니라 «같은 수단 금지»다.
        assertIs<PlanGuard.Result.Accepted>(
            PlanGuard.validate(gatedPlan(implementation = "button", confirmVia = "speech"))
        )
    }

    @Test
    fun anUnknownConfirmChannelIsRejected() {
        // 모르는 값이 화면까지 새는 것을 계약의 말로 막는다.
        val rejected = assertIs<PlanGuard.Result.Rejected>(
            PlanGuard.validate(gatedPlan(confirmVia = "telepathy"))
        )
        assertTrue(rejected.reasons.any { "계약 밖의 확인 채널" in it }, "${rejected.reasons}")
    }

    @Test
    fun anAllowedPlanIsNotAskedForAConfirmChannel() {
        // 관문이 없으면 되읽을 것도 없다. 그런데도 값을 요구하면
        // 아무것도 뜻하지 않는 값이 모든 계획에 붙는다.
        assertIs<PlanGuard.Result.Accepted>(
            PlanGuard.validate(gatedPlan(confirmVia = null, verdict = "allow"))
        )
    }
}
