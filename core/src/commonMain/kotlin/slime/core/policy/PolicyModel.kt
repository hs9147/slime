package slime.core.policy

/**
 * 아키텍처 원칙 P4: 우선순위는 코드에 하드코딩된 평가 순서다.
 * enum 선언 순서가 곧 평가 순서이며, 정책 소스가 이 순서를 바꿀 방법은 없다.
 */
enum class Tier {
    EMERGENCY,
    LEGAL_SAFETY,
    ACCESSIBILITY,
    USER_PIN,
    TASK_INTEGRITY,
    PRIVACY,
    CONTEXT_OPT,
    LEARNED,
    AESTHETIC,
}

enum class Verdict { ALLOW, REQUIRE_CONFIRMATION, DENY }

/**
 * 컴파일된 규칙. effect의 대상 adaptation 목록은 이름 또는 "*" (전체).
 * conditions: 경로 -> 기대값. 모든 조건이 참일 때만 규칙이 매칭된다.
 *
 * 지원 경로:
 *   surface, risk, emergencyActive,
 *   userSetting.<key>, fact.<kind>.value, fact.<kind>.confidence
 * 지원 값: 스칼라 동등 비교, {"gte": n}, {"lte": n}
 */
data class Rule(
    val id: String,
    val tier: Tier,
    val conditions: Map<String, Condition>,
    val effect: Verdict,
    val adaptations: Set<String>,
    val explanation: String,
) {
    fun covers(adaptation: String): Boolean = "*" in adaptations || adaptation in adaptations
}

sealed class Condition {
    data class Eq(val value: Any?) : Condition()
    data class Gte(val value: Double) : Condition()
    data class Lte(val value: Double) : Condition()

    fun matches(actual: Any?): Boolean = when (this) {
        is Eq -> normalize(actual) == normalize(value)
        is Gte -> (actual as? Number)?.toDouble()?.let { it >= value } ?: false
        is Lte -> (actual as? Number)?.toDouble()?.let { it <= value } ?: false
    }

    private fun normalize(v: Any?): Any? = if (v is Number) v.toDouble() else v
}

data class RuleTable(val gateVersion: String, val rules: List<Rule>)

data class FactView(val value: Any?, val confidence: Double)

/** Policy Engine 입력 — UIPlan 후보의 요약과 현재 맥락. */
data class PolicyInput(
    val adaptations: List<String>,
    val surface: String? = null,
    val risk: String? = null,
    val emergencyActive: Boolean = false,
    val userSettings: Map<String, Any?> = emptyMap(),
    val facts: Map<String, FactView> = emptyMap(),
)

data class AdaptationDecision(val verdict: Verdict, val ruleId: String?, val explanation: String?)

data class Decision(
    val gateVersion: String,
    val overall: Verdict,
    val perAdaptation: Map<String, AdaptationDecision>,
) {
    /** deny된 항목 — 전량 Audit Log 대상 (과차단 계측의 데이터 소스). */
    val denied: Map<String, AdaptationDecision>
        get() = perAdaptation.filterValues { it.verdict == Verdict.DENY }
}
