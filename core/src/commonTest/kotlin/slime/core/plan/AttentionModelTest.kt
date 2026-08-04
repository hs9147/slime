package slime.core.plan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AttentionModelTest {

    private val model = AttentionModel.DEFAULT

    private fun fact(kind: String, value: String, confidence: Double) =
        ContextFactView("f-$kind", kind, value, confidence)

    @Test
    fun walkingAloneReachesTheHeavyThreshold() {
        val assessment = model.assess(listOf(fact("mobility", "walking", 0.86)))
        assertEquals(0.6, assessment.load)
        assertEquals(Density.SUMMARY, model.capFor(assessment.load))
        assertEquals("걷는 중", assessment.dominant?.rule?.situation)
    }

    @Test
    fun estimatesBelowTheirThresholdDoNotSpendBudget() {
        val assessment = model.assess(listOf(fact("mobility", "walking", 0.55)))
        assertEquals(0.0, assessment.load)
        assertEquals(Density.DETAIL, model.capFor(assessment.load))
        assertNull(assessment.dominant)
    }

    @Test
    fun aSingleMildContextOnlyReachesTheModerateThreshold() {
        // 한 손 사용은 정보량을 줄일 이유가 되지만 요약까지 갈 이유는 아니다
        val assessment = model.assess(listOf(fact("handAvailability", "oneHand", 0.9)))
        assertEquals(0.3, assessment.load)
        assertEquals(Density.STANDARD, model.capFor(assessment.load))
    }

    @Test
    fun separateContextsAccumulate() {
        // 원인이 달라도 결과는 같다 — 처리할 수 있는 정보량이 줄어든다
        val assessment = model.assess(
            listOf(
                fact("handAvailability", "oneHand", 0.9),
                fact("attentionLoad", "high", 0.8),
            )
        )
        assertEquals(0.8, assessment.load)
        assertEquals(Density.SUMMARY, model.capFor(assessment.load))
        assertEquals("다른 일에 집중 중", assessment.dominant?.rule?.situation, "가장 큰 기여가 설명을 대표한다")
    }

    @Test
    fun loadIsCappedSoOneMoreContextCannotOverflow() {
        val assessment = model.assess(
            listOf(
                fact("mobility", "running", 0.95),
                fact("handAvailability", "none", 0.9),
            )
        )
        assertEquals(1.0, assessment.load)
    }

    @Test
    fun unknownContextKindsAreIgnoredNotGuessedAt() {
        val assessment = model.assess(listOf(fact("weather", "rain", 0.99)))
        assertEquals(0.0, assessment.load)
        assertTrue(assessment.contributions.isEmpty())
    }

    @Test
    fun anAxisIsAddedByDataNotByCode() {
        val custom = AttentionModel(
            listOf(AttentionRule("noiseLevel", "loud", minConfidence = 0.6, cost = 0.7, situation = "시끄러운 곳"))
        )
        val assessment = custom.assess(listOf(fact("noiseLevel", "loud", 0.7)))
        assertEquals(Density.SUMMARY, custom.capFor(assessment.load))
        assertEquals("시끄러운 곳", assessment.dominant?.rule?.situation)
    }
}

class KoreanParticleTest {

    @Test
    fun choosesTheParticleByFinalConsonant() {
        assertEquals("으로", KoreanParticle.ro("걷는 중"))   // ㅇ 받침
        assertEquals("으로", KoreanParticle.ro("요약"))      // ㄱ 받침
        assertEquals("로", KoreanParticle.ro("상세"))        // 받침 없음
        assertEquals("로", KoreanParticle.ro("상태"))        // 받침 없음
        assertEquals("로", KoreanParticle.ro("서울"))        // ㄹ 받침
    }
}
