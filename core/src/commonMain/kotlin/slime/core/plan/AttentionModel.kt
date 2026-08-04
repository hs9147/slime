package slime.core.plan

/**
 * 주의 예산 모델.
 *
 * 맥락이 UI에 미치는 영향을 "사용자의 주의를 얼마나 빼앗는가" 하나의 축으로 모은다.
 * 걷기·손 가용성·주변 소음처럼 원인이 달라도 결과는 같다 — 한 번에 처리할 수 있는
 * 정보량이 줄어든다. 따라서 플래너는 개별 맥락을 알 필요가 없고, 규칙 표만 바뀌면
 * 새로운 축이 추가된다.
 *
 * 규칙은 데이터다. 플래너 코드를 고치지 않고 축을 늘릴 수 있어야 한다.
 */
data class AttentionRule(
    val kind: String,
    /** null이면 해당 kind의 모든 값에 적용. */
    val value: Any? = null,
    /** 이 신뢰도 미만의 추정은 주의 예산을 건드리지 않는다. */
    val minConfidence: Double = 0.8,
    /** 0~1. 여러 맥락이 겹치면 누적된다. */
    val cost: Double,
    /**
     * 설명 문구에 쓰이는 상황 표현. 조사는 문장을 만들 때 붙인다.
     * 예: "걷는 중" → "걷는 중으로 보여 요약으로 표시합니다"
     */
    val situation: String,
)

data class Contribution(val fact: ContextFactView, val rule: AttentionRule)

data class AttentionAssessment(val load: Double, val contributions: List<Contribution>) {
    /** 설명은 가장 크게 기여한 맥락 하나로 한다 — 여러 이유를 나열하면 읽히지 않는다. */
    val dominant: Contribution? get() = contributions.maxByOrNull { it.rule.cost }
}

class AttentionModel(private val rules: List<AttentionRule>) {

    fun assess(facts: List<ContextFactView>): AttentionAssessment {
        val contributions = facts.mapNotNull { fact ->
            rules.firstOrNull { rule ->
                rule.kind == fact.kind &&
                    (rule.value == null || rule.value == fact.value) &&
                    fact.confidence >= rule.minConfidence
            }?.let { Contribution(fact, it) }
        }
        val load = contributions.sumOf { it.rule.cost }.coerceAtMost(1.0)
        return AttentionAssessment(load, contributions)
    }

    /** 주의 예산이 줄어든 만큼 정보 밀도의 상한을 낮춘다. */
    fun capFor(load: Double): Density = when {
        load >= HEAVY -> Density.SUMMARY
        load >= MODERATE -> Density.STANDARD
        else -> Density.DETAIL
    }

    companion object {
        const val HEAVY = 0.6
        const val MODERATE = 0.3

        /**
         * 1차 검증 대상 축. 값은 파일럿에서 보정할 초기 추정치다 (아키텍처 §9 성능 예산과 같은 성격).
         */
        val DEFAULT = AttentionModel(
            listOf(
                AttentionRule("mobility", "running", cost = 0.9, situation = "뛰는 중"),
                AttentionRule("mobility", "walking", cost = 0.6, situation = "걷는 중"),
                AttentionRule("handAvailability", "none", minConfidence = 0.7, cost = 0.7, situation = "손을 쓸 수 없는 상태"),
                AttentionRule("handAvailability", "oneHand", minConfidence = 0.7, cost = 0.3, situation = "한 손만 쓸 수 있는 상태"),
                AttentionRule("attentionLoad", "high", minConfidence = 0.7, cost = 0.5, situation = "다른 일에 집중 중"),
            )
        )
    }
}
