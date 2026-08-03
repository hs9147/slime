package slime.core.policy

/**
 * 결정적 정책 평가기 (원칙 P3).
 *
 * 의미론:
 * 1. Tier는 enum 선언 순서로 평가한다. 같은 tier 안에서는 테이블 선언 순서.
 * 2. 각 요청 adaptation에 대해, 조건이 매칭되고 해당 adaptation을 다루는
 *    "첫 번째" 규칙이 판정을 확정한다. 상위 tier의 allow는 하위 tier의
 *    deny를 원천 차단한다 (예: User Pin의 allow가 Context Opt의 deny에 우선).
 * 3. 어떤 규칙에도 매칭되지 않은 adaptation은 allow가 기본값이다.
 * 4. 전체 판정 = 개별 판정의 최악값 (DENY > REQUIRE_CONFIRMATION > ALLOW).
 *
 * 순수 함수: 동일 (table, input) → 동일 Decision. 모델·네트워크 호출 없음.
 */
class PolicyEngine {

    fun evaluate(table: RuleTable, input: PolicyInput): Decision {
        val ordered = table.rules.sortedBy { it.tier.ordinal } // 안정 정렬: tier 내 선언 순서 유지

        val perAdaptation = input.adaptations.associateWith { adaptation ->
            val rule = ordered.firstOrNull { it.covers(adaptation) && matches(it, input) }
            if (rule == null) {
                AdaptationDecision(Verdict.ALLOW, ruleId = null, explanation = null)
            } else {
                AdaptationDecision(rule.effect, rule.id, rule.explanation)
            }
        }

        val overall = perAdaptation.values
            .map { it.verdict }
            .maxByOrNull { severity(it) } ?: Verdict.ALLOW

        return Decision(table.gateVersion, overall, perAdaptation)
    }

    private fun severity(v: Verdict): Int = when (v) {
        Verdict.ALLOW -> 0
        Verdict.REQUIRE_CONFIRMATION -> 1
        Verdict.DENY -> 2
    }

    private fun matches(rule: Rule, input: PolicyInput): Boolean =
        rule.conditions.all { (path, condition) -> condition.matches(resolve(path, input)) }

    private fun resolve(path: String, input: PolicyInput): Any? {
        val parts = path.split(".")
        return when (parts[0]) {
            "surface" -> input.surface
            "risk" -> input.risk
            "emergencyActive" -> input.emergencyActive
            "userSetting" -> input.userSettings[parts.getOrNull(1)]
            "fact" -> {
                val fact = input.facts[parts.getOrNull(1)] ?: return null
                when (parts.getOrNull(2)) {
                    "value" -> fact.value
                    "confidence" -> fact.confidence
                    else -> null
                }
            }
            else -> null
        }
    }
}
