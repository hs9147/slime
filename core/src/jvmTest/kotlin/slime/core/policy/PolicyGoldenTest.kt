package slime.core.policy

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * 정책 골든 테스트: cases.json의 입력→판정 스냅샷 (CI 게이트 2).
 * 의미론이 바뀌면 반드시 여기가 깨진다 — 케이스 수정은 정책 의미론 변경 리뷰를 의미한다.
 */
class PolicyGoldenTest {

    private val engine = PolicyEngine()

    @Test
    fun goldenCases() {
        val text = javaClass.getResourceAsStream("/policy-golden/cases.json")!!
            .readBytes().decodeToString()
        val root = Json.parseToJsonElement(text).jsonObject

        val tables = root.getValue("tables").jsonObject
            .mapValues { (_, v) -> PolicyJson.parseTable(v) }
        val cases = root.getValue("cases").jsonArray

        assertEquals(20, cases.size, "골든 케이스는 20개여야 한다")

        val failures = mutableListOf<String>()
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val table = tables.getValue(case.getValue("table").jsonPrimitive.content)
            val input = PolicyJson.parseInput(case.getValue("input"))
            val expected = case.getValue("expected").jsonObject

            val decision = engine.evaluate(table, input)

            val expectedOverall = expected.getValue("overall").jsonPrimitive.content
            if (verdictName(decision.overall) != expectedOverall) {
                failures += "$name: overall expected=$expectedOverall actual=${verdictName(decision.overall)}"
            }

            val expectedPer = expected.getValue("perAdaptation").jsonObject
            for ((adaptation, expEl) in expectedPer) {
                val exp = expEl.jsonObject
                val actual = decision.perAdaptation[adaptation]
                if (actual == null) {
                    failures += "$name: $adaptation 판정 누락"
                    continue
                }
                val expVerdict = exp.getValue("verdict").jsonPrimitive.content
                val expRuleId = exp.getValue("ruleId")
                    .let { if (it is JsonNull) null else it.jsonPrimitive.content }
                if (verdictName(actual.verdict) != expVerdict || actual.ruleId != expRuleId) {
                    failures += "$name: $adaptation expected=($expVerdict, $expRuleId) " +
                        "actual=(${verdictName(actual.verdict)}, ${actual.ruleId})"
                }
            }
            if (decision.perAdaptation.keys != expectedPer.keys) {
                failures += "$name: adaptation 키 불일치 expected=${expectedPer.keys} actual=${decision.perAdaptation.keys}"
            }
        }

        if (failures.isNotEmpty()) {
            fail("골든 케이스 ${failures.size}건 실패:\n" + failures.joinToString("\n"))
        }
    }

    @Test
    fun deniedItemsAreExposedForAudit() {
        val table = PolicyJson.parseTable(
            """
            {
              "gateVersion": "pol-t",
              "rules": [{
                "id": "acc.lock", "tier": "accessibility",
                "when": {"userSetting.layoutStabilityLock": true},
                "deny": ["reposition"], "explanation": "잠금"
              }]
            }
            """.trimIndent()
        )
        val decision = engine.evaluate(
            table,
            PolicyInput(
                adaptations = listOf("reposition", "contentUpdate"),
                userSettings = mapOf("layoutStabilityLock" to true),
            )
        )
        assertEquals(setOf("reposition"), decision.denied.keys)
        assertEquals("acc.lock", decision.denied.getValue("reposition").ruleId)
    }

    private fun verdictName(v: Verdict): String = when (v) {
        Verdict.ALLOW -> "allow"
        Verdict.REQUIRE_CONFIRMATION -> "requireConfirmation"
        Verdict.DENY -> "deny"
    }
}
