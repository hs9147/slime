package slime.core.policy

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * commonTest — JVM과 JS 양쪽에서 실행된다.
 * 디바이스 로컬 정책 게이트(웹·iOS 포함)가 소비하는 평가기·파서가
 * 플랫폼과 무관하게 동일하게 동작함을 실증한다.
 * 의미론 전체는 jvmTest의 골든 20케이스가 담당하고, 여기서는 이식성의
 * 증거가 되는 대표 경로만 확인한다.
 */
class PolicyEngineCommonTest {

    private val engine = PolicyEngine()

    private val table = PolicyJson.parseTable(
        """
        {
          "gateVersion": "pol-common",
          "rules": [
            {
              "id": "acc.lock", "tier": "accessibility",
              "when": {"userSetting.layoutStabilityLock": true},
              "deny": ["densityChange"], "explanation": "잠금"
            },
            {
              "id": "ctx.walking", "tier": "contextOpt",
              "when": {"fact.mobility.value": "walking", "fact.mobility.confidence": {"gte": 0.8}},
              "requireConfirmation": ["modalityChange"], "explanation": "걷는 중"
            }
          ]
        }
        """.trimIndent()
    )

    @Test
    fun tierPrecedenceAndDefaultAllow() {
        val decision = engine.evaluate(
            table,
            PolicyInput(
                adaptations = listOf("densityChange", "modalityChange", "contentUpdate"),
                userSettings = mapOf("layoutStabilityLock" to true),
                facts = mapOf("mobility" to FactView("walking", 0.9)),
            )
        )
        assertEquals(Verdict.DENY, decision.overall)
        assertEquals("acc.lock", decision.perAdaptation.getValue("densityChange").ruleId)
        assertEquals(Verdict.REQUIRE_CONFIRMATION, decision.perAdaptation.getValue("modalityChange").verdict)
        assertEquals(Verdict.ALLOW, decision.perAdaptation.getValue("contentUpdate").verdict)
        assertEquals(setOf("densityChange"), decision.denied.keys)
    }

    @Test
    fun confidenceBelowThresholdDoesNotMatch() {
        val decision = engine.evaluate(
            table,
            PolicyInput(
                adaptations = listOf("modalityChange"),
                facts = mapOf("mobility" to FactView("walking", 0.6)),
            )
        )
        assertEquals(Verdict.ALLOW, decision.overall)
    }
}
