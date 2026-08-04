package slime.core.policy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PolicyCompilerTest {

    private val engine = PolicyEngine()

    private fun defaultSource(): String =
        javaClass.getResourceAsStream("/policy-source/default.yaml")!!
            .readBytes().decodeToString()

    @Test
    fun compilesDefaultPolicyAndRoundTripsThroughJson() {
        val compiled = PolicyCompiler.compile(defaultSource())

        // 컴파일 출력 JSON은 평가기의 파서로 그대로 읽을 수 있어야 한다 (배포 형식)
        val reparsed = PolicyJson.parseTable(compiled.toJson())
        assertEquals(compiled.table, reparsed)

        // 컴파일된 테이블이 골든 의미론과 동일하게 동작하는지 표본 확인
        val decision = engine.evaluate(
            reparsed,
            PolicyInput(
                adaptations = listOf("reposition", "contentUpdate"),
                userSettings = mapOf("layoutStabilityLock" to true),
            )
        )
        assertEquals(Verdict.DENY, decision.overall)
        assertEquals("acc.layout-stability#deny", decision.perAdaptation.getValue("reposition").ruleId)
        assertEquals("acc.layout-stability#allow", decision.perAdaptation.getValue("contentUpdate").ruleId)
    }

    @Test
    fun multiEffectRuleIsSplitPreservingOrder() {
        val compiled = PolicyCompiler.compile(defaultSource())
        val ids = compiled.table.rules.map { it.id }
        // 단일 효과 규칙은 원래 id 유지, 다중 효과 규칙만 접미사 분리
        assertTrue("emergency.stop" in ids)
        assertTrue("acc.layout-stability#deny" in ids)
        assertTrue("acc.layout-stability#allow" in ids)
        // 소스 선언 순서 보존 — tier 내 우선순위의 근거
        assertTrue(ids.indexOf("emergency.stop") < ids.indexOf("safety.driving-long-text"))
        assertTrue(ids.indexOf("acc.layout-stability#deny") < ids.indexOf("pin.keep-visual"))
    }

    @Test
    fun gteConditionCompilesToThresold() {
        val compiled = PolicyCompiler.compile(defaultSource())
        val handsFree = compiled.table.rules.first { it.id == "ctx.hands-free-voice" }
        assertEquals(Condition.Gte(0.7), handsFree.conditions["fact.gazeAvailability.confidence"])
        assertEquals(Condition.Eq("unavailable"), handsFree.conditions["fact.gazeAvailability.value"])
    }

    @Test
    fun digestIsStableAndSensitiveToChange() {
        val a = PolicyCompiler.compile(defaultSource())
        val b = PolicyCompiler.compile(defaultSource())
        assertEquals(a.digest, b.digest)

        val mutated = PolicyCompiler.compile(
            defaultSource().replace("\">= 0.7\"", "\">= 0.9\"")
        )
        assertNotEquals(a.digest, mutated.digest)
    }

    @Test
    fun rejectsDuplicateIds() {
        val e = assertFailsWith<PolicyCompiler.PolicyCompileException> {
            PolicyCompiler.compile(
                """
                gateVersion: pol-t
                rules:
                  - { id: r1, tier: privacy, deny: [x], explanation: a }
                  - { id: r1, tier: privacy, deny: [y], explanation: b }
                """.trimIndent()
            )
        }
        assertTrue(e.errors.any { "중복된 id" in it })
    }

    @Test
    fun rejectsUnknownTier() {
        val e = assertFailsWith<PolicyCompiler.PolicyCompileException> {
            PolicyCompiler.compile(
                """
                gateVersion: pol-t
                rules:
                  - { id: r1, tier: superUrgent, deny: [x], explanation: a }
                """.trimIndent()
            )
        }
        assertTrue(e.errors.any { "알 수 없는 tier" in it })
    }

    @Test
    fun rejectsOverlappingEffectTargets() {
        val e = assertFailsWith<PolicyCompiler.PolicyCompileException> {
            PolicyCompiler.compile(
                """
                gateVersion: pol-t
                rules:
                  - id: r1
                    tier: privacy
                    deny: [reposition]
                    allow: [reposition]
                    explanation: a
                """.trimIndent()
            )
        }
        assertTrue(e.errors.any { "중복 지정" in it })
    }

    @Test
    fun rejectsMissingEffectAndMissingExplanation() {
        val e = assertFailsWith<PolicyCompiler.PolicyCompileException> {
            PolicyCompiler.compile(
                """
                gateVersion: pol-t
                rules:
                  - { id: r1, tier: privacy, explanation: a }
                  - { id: r2, tier: privacy, deny: [x] }
                """.trimIndent()
            )
        }
        assertTrue(e.errors.any { "최소 하나" in it })
        assertTrue(e.errors.any { "explanation" in it })
    }

    @Test
    fun rejectsUnknownConditionPathAndBadFactPath() {
        val e = assertFailsWith<PolicyCompiler.PolicyCompileException> {
            PolicyCompiler.compile(
                """
                gateVersion: pol-t
                rules:
                  - id: r1
                    tier: privacy
                    when:
                      weather.today: sunny
                      fact.mobility: walking
                    deny: [x]
                    explanation: a
                """.trimIndent()
            )
        }
        assertTrue(e.errors.any { "지원하지 않는 경로" in it })
        assertTrue(e.errors.any { "fact 경로는" in it })
    }

    @Test
    fun rejectsUnknownRuleKey() {
        val e = assertFailsWith<PolicyCompiler.PolicyCompileException> {
            PolicyCompiler.compile(
                """
                gateVersion: pol-t
                rules:
                  - { id: r1, tier: privacy, deny: [x], explanation: a, priority: 99 }
                """.trimIndent()
            )
        }
        // 오타·비표준 필드가 조용히 무시되면 정책이 의도와 다르게 배포된다
        assertTrue(e.errors.any { "알 수 없는 키" in it })
    }

    @Test
    fun collectsMultipleErrorsInOnePass() {
        val e = assertFailsWith<PolicyCompiler.PolicyCompileException> {
            PolicyCompiler.compile(
                """
                gateVersion: pol-t
                rules:
                  - { id: r1, tier: nope, deny: [], explanation: "" }
                """.trimIndent()
            )
        }
        assertTrue(e.errors.size >= 2, "한 번의 컴파일에서 모든 오류를 모아 보고해야 한다: ${e.errors}")
    }
}
