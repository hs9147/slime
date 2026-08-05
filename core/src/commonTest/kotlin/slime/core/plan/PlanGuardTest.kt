package slime.core.plan

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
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
}
