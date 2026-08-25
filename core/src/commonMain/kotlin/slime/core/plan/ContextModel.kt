package slime.core.plan

/**
 * 상황 팩터 → UI 차원 매핑.
 *
 * 맥락 하나가 UI 차원 하나에 대응하지 않는다. 걷기는 정보량을 줄일 이유지만,
 * 소음은 정보량과 무관하게 **출력 수단**을 바꿔야 할 이유다. 팩터를 스칼라 하나로
 * 뭉치면 "시끄러우니 글을 줄인다" 같은 엉뚱한 적응이 나온다.
 *
 * 그래서 규칙은 축별 기여를 따로 선언하고, 플래너는 축마다 후보를 만든다.
 * 축을 늘릴 때 플래너 코드는 바뀌지 않는다 — 규칙 표가 데이터이기 때문이다.
 */
data class ContextRule(
    val kind: String,
    /** null이면 해당 kind의 모든 값에 적용. */
    val value: Any? = null,
    /** 이 신뢰도 미만의 추정은 어떤 축도 건드리지 않는다. */
    val minConfidence: Double = 0.8,
    /** 주의 예산 소모(0~1). 누적되어 정보 밀도 상한을 정한다. */
    val attentionCost: Double = 0.0,
    /** 출력 수단별 적합도 변화. 음수면 그 수단이 상황에 맞지 않게 된다. */
    val modalityShift: Map<Modality, Double> = emptyMap(),
    /**
     * 입력 정밀도 예산 소모(0~1). 누적되어 조작 목표의 최소 크기를 정한다.
     *
     * 앞의 두 축이 **보여주는 방식**을 정하는 데 비해 이 축은 **받는 방식**을 정한다.
     * 두 축만 있으면 한 손으로 걸으며 쓰는 사용자에게 정보량은 줄여 주면서 버튼은
     * 그대로 두게 된다 — 정작 누르기 어려워진 쪽을 손대지 않는 것이다.
     *
     * 주의 비용과 별개다: 시끄러운 곳은 주의를 뺏지만 손끝을 흔들지는 않고,
     * 걷기는 둘 다 한다.
     */
    val precisionCost: Double = 0.0,
    /**
     * 손으로 조작할 수 없는 상황인가. **정도가 아니라 종류가 다르다.**
     *
     * 앞의 세 축은 전부 «얼마나»를 재고 누적된다 — 조금 흔들리면 목표를 조금 키우고
     * 많이 흔들리면 많이 키운다. 그런데 **손을 아예 못 쓰는 것은 그 눈금의 끝이 아니라
     * 눈금 밖이다.** 목표를 아무리 키워도 누를 손이 없으므로, 답은 큰 버튼이 아니라
     * **다른 입력 수단**이다(`nontouch-input.md`).
     *
     * 그래서 `precisionCost`로 표현하지 않는다. 그렇게 하면 «아주 큰 버튼»이 나오고,
     * 그것이 질의서 `Q5`가 *"보살핀 척"*이라 부른 바로 그 답이다.
     */
    val handsFree: Boolean = false,
    /**
     * 설명 문구에 쓰이는 상황 표현. 조사는 문장을 만들 때 붙인다.
     * 예: "걷는 중" → "걷는 중으로 보여 요약으로 표시합니다"
     */
    val situation: String,
)

data class Contribution(val fact: ContextFactView, val rule: ContextRule)

data class ContextEffect(
    val attentionLoad: Double,
    /** 수단별 적합도. 1.0이 기본이며 상황에 따라 내려간다. */
    val modalityFitness: Map<Modality, Double>,
    /** 입력 정밀도 부담. 높을수록 조작 목표를 크게 잡아야 한다. */
    val precisionLoad: Double,
    /** 손으로 조작할 수 없다. 하나라도 그런 맥락이 있으면 참이다 — 누적되지 않는다. */
    val handsFree: Boolean,
    val contributions: List<Contribution>,
) {
    /** 밀도 변경의 설명은 주의 예산에 가장 크게 기여한 맥락으로 한다 — 나열하면 읽히지 않는다. */
    val dominant: Contribution?
        get() = contributions.filter { it.rule.attentionCost > 0 }
            .maxByOrNull { it.rule.attentionCost }

    /** 목표 크기 변경의 설명은 정밀도를 가장 크게 깎은 맥락으로 한다. */
    val dominantForInput: Contribution?
        get() = contributions.filter { it.rule.precisionCost > 0 }
            .maxByOrNull { it.rule.precisionCost }

    /** 수단 변경의 설명은 그 수단을 가장 크게 깎은 맥락으로 한다. */
    fun dominantFor(modality: Modality): Contribution? =
        contributions.filter { (it.rule.modalityShift[modality] ?: 0.0) < 0.0 }
            .minByOrNull { it.rule.modalityShift.getValue(modality) }
}

class ContextModel(private val rules: List<ContextRule>) {

    fun assess(facts: List<ContextFactView>): ContextEffect {
        val contributions = facts.mapNotNull { fact ->
            rules.firstOrNull { rule ->
                rule.kind == fact.kind &&
                    (rule.value == null || rule.value == fact.value) &&
                    fact.confidence >= rule.minConfidence
            }?.let { Contribution(fact, it) }
        }
        val load = contributions.sumOf { it.rule.attentionCost }.coerceAtMost(1.0)
        val fitness = Modality.entries.associateWith { modality ->
            val shift = contributions.sumOf { it.rule.modalityShift[modality] ?: 0.0 }
            (1.0 + shift).coerceIn(0.0, 1.0)
        }
        val precision = contributions.sumOf { it.rule.precisionCost }.coerceAtMost(1.0)
        val handsFree = contributions.any { it.rule.handsFree }
        return ContextEffect(load, fitness, precision, handsFree, contributions)
    }

    /** 주의 예산이 줄어든 만큼 정보 밀도의 상한을 낮춘다. */
    fun capFor(load: Double): Density = when {
        load >= HEAVY -> Density.SUMMARY
        load >= MODERATE -> Density.STANDARD
        else -> Density.DETAIL
    }

    /** 정밀도가 떨어진 만큼 조작 목표의 하한을 올린다. */
    fun targetFor(precisionLoad: Double): TargetSize =
        if (precisionLoad >= COARSE) TargetSize.LARGE else TargetSize.STANDARD

    /**
     * 출력 수단 후보. 적합도 순이되 **시각이 기본**이다.
     *
     * 수단을 바꾸는 것은 사용자가 익힌 방식을 통째로 바꾸는 큰 변화이므로,
     * 다른 수단이 확실히 나을 때만(SWITCH_MARGIN 이상) 후보로 올린다.
     * 아무것도 적합하지 않으면 시각으로 남는다 — 사용자에게 빈손을 주지 않는다.
     */
    fun modalityCandidates(effect: ContextEffect, allowed: Set<Modality>): List<Modality> {
        val visual = Modality.VISUAL.takeIf { it in allowed }
        val visualFitness = effect.modalityFitness[Modality.VISUAL] ?: 1.0
        val challenger = allowed.filter { it != Modality.VISUAL }
            .maxByOrNull { effect.modalityFitness[it] ?: 0.0 }
        val challengerFitness = challenger?.let { effect.modalityFitness[it] ?: 0.0 } ?: 0.0

        return when {
            visual == null -> listOfNotNull(challenger)
            challenger != null && challengerFitness - visualFitness >= SWITCH_MARGIN ->
                listOf(challenger, visual) // 바뀐 수단이 막히면 시각으로 되돌아온다
            else -> listOf(visual)
        }
    }

    companion object {
        const val HEAVY = 0.6
        const val MODERATE = 0.3
        const val SWITCH_MARGIN = 0.4

        /** 이 이상 정밀도가 깎이면 목표를 크게 잡는다. */
        const val COARSE = 0.3

        /**
         * 1차 검증 대상 축. 값은 파일럿에서 보정할 초기 추정치다
         * (아키텍처 §9 성능 예산과 같은 성격).
         */
        val DEFAULT = ContextModel(
            listOf(
                ContextRule(
                    "mobility", "running", attentionCost = 0.9, precisionCost = 0.8,
                    modalityShift = mapOf(Modality.VISUAL to -0.5),
                    situation = "뛰는 중",
                ),
                ContextRule(
                    "mobility", "walking", attentionCost = 0.6, precisionCost = 0.4,
                    modalityShift = mapOf(Modality.VISUAL to -0.2),
                    situation = "걷는 중",
                ),
                // 손을 아예 못 쓰면 목표를 키워도 소용없다 — 필요한 것은 비터치 입력이다.
                // 크게 만들어 보살핀 척하지 않는다 (질의서 Q5).
                //
                // **`ACC-1`·`ADR-1` 축 나-1이 닫히면서 그 «비터치 입력»이 생겼다**(2026-08-25).
                // 아홉 날 비워 둔 자리를 이제 채운다 — `handsFree`가 플래너에게
                // «버튼이 아니라 음성 명령을 내라»고 말한다. `precisionCost`는 여전히 0이다.
                ContextRule(
                    "handAvailability", "none", minConfidence = 0.7, attentionCost = 0.7,
                    handsFree = true,
                    situation = "손을 쓸 수 없는 상태",
                ),
                ContextRule(
                    "handAvailability", "oneHand", minConfidence = 0.7, attentionCost = 0.3,
                    precisionCost = 0.4,
                    situation = "한 손만 쓸 수 있는 상태",
                ),
                ContextRule(
                    "attentionLoad", "high", minConfidence = 0.7, attentionCost = 0.5,
                    situation = "다른 일에 집중 중",
                ),
                // 화면을 볼 수 없으면 정보량이 아니라 전달 수단을 바꿔야 한다
                ContextRule(
                    // 조준할 수 없으면 목표가 커야 한다 — 안 보고 누르는 상황이다
                    "gazeAvailability", "unavailable", minConfidence = 0.7, attentionCost = 0.2,
                    precisionCost = 0.5,
                    modalityShift = mapOf(Modality.VISUAL to -0.9),
                    situation = "화면을 볼 수 없는 상태",
                ),
                // 소음은 글을 줄일 이유가 아니라 소리를 쓰지 않을 이유다
                ContextRule(
                    "noiseLevel", "loud", minConfidence = 0.6, attentionCost = 0.1,
                    modalityShift = mapOf(Modality.SPEECH to -0.9, Modality.AUDIO to -0.9),
                    situation = "시끄러운 곳",
                ),
                // 주변에 사람이 있으면 민감한 내용을 소리 내어 읽지 않는다
                ContextRule(
                    "socialContext", "bystanderPresent", minConfidence = 0.7,
                    modalityShift = mapOf(Modality.SPEECH to -0.7, Modality.AUDIO to -0.4),
                    situation = "주변에 다른 사람이 있는 상태",
                ),
            )
        )
    }
}
