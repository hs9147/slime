package slime.core.plan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContextModelTest {

    private val model = ContextModel.DEFAULT
    private val visualOnly = setOf(Modality.VISUAL)
    private val visualOrSpeech = setOf(Modality.VISUAL, Modality.SPEECH)

    private fun fact(kind: String, value: String, confidence: Double) =
        ContextFactView("f-$kind", kind, value, confidence)

    // ── 주의 예산 축 ──────────────────────────────────────────────

    @Test
    fun walkingAloneReachesTheHeavyThreshold() {
        val effect = model.assess(listOf(fact("mobility", "walking", 0.86)))
        assertEquals(0.6, effect.attentionLoad)
        assertEquals(Density.SUMMARY, model.capFor(effect.attentionLoad))
        assertEquals("걷는 중", effect.dominant?.rule?.situation)
    }

    @Test
    fun estimatesBelowTheirThresholdDoNotSpendBudget() {
        val effect = model.assess(listOf(fact("mobility", "walking", 0.55)))
        assertEquals(0.0, effect.attentionLoad)
        assertEquals(Density.DETAIL, model.capFor(effect.attentionLoad))
        assertNull(effect.dominant)
    }

    @Test
    fun aSingleMildContextOnlyReachesTheModerateThreshold() {
        val effect = model.assess(listOf(fact("handAvailability", "oneHand", 0.9)))
        assertEquals(0.3, effect.attentionLoad)
        assertEquals(Density.STANDARD, model.capFor(effect.attentionLoad))
    }

    @Test
    fun separateContextsAccumulate() {
        val effect = model.assess(
            listOf(
                fact("handAvailability", "oneHand", 0.9),
                fact("attentionLoad", "high", 0.8),
            )
        )
        assertEquals(0.8, effect.attentionLoad)
        assertEquals(Density.SUMMARY, model.capFor(effect.attentionLoad))
        assertEquals("다른 일에 집중 중", effect.dominant?.rule?.situation)
    }

    @Test
    fun loadIsCappedSoOneMoreContextCannotOverflow() {
        val effect = model.assess(
            listOf(
                fact("mobility", "running", 0.95),
                fact("handAvailability", "none", 0.9),
            )
        )
        assertEquals(1.0, effect.attentionLoad)
    }

    @Test
    fun unknownContextKindsAreIgnoredNotGuessedAt() {
        val effect = model.assess(listOf(fact("weather", "rain", 0.99)))
        assertEquals(0.0, effect.attentionLoad)
        assertTrue(effect.contributions.isEmpty())
    }

    @Test
    fun anAttentionAxisIsAddedByDataNotByCode() {
        val custom = ContextModel(
            listOf(
                ContextRule(
                    "taskSwitching", "frequent", minConfidence = 0.6,
                    attentionCost = 0.7, situation = "작업을 자주 오가는 중",
                )
            )
        )
        val effect = custom.assess(listOf(fact("taskSwitching", "frequent", 0.7)))
        assertEquals(Density.SUMMARY, custom.capFor(effect.attentionLoad))
        assertEquals("작업을 자주 오가는 중", effect.dominant?.rule?.situation)
    }

    // ── 수단 적합도 축 ────────────────────────────────────────────

    @Test
    fun noiseSuppressesSoundNotText() {
        // 시끄럽다고 글을 줄일 이유는 없다 — 소리를 쓰지 않을 이유일 뿐이다
        val effect = model.assess(listOf(fact("noiseLevel", "loud", 0.8)))

        assertEquals(Density.DETAIL, model.capFor(effect.attentionLoad), "정보량은 그대로다")
        assertEquals(1.0, effect.modalityFitness.getValue(Modality.VISUAL))
        assertTrue(effect.modalityFitness.getValue(Modality.SPEECH) < 0.2)
        assertEquals(listOf(Modality.VISUAL), model.modalityCandidates(effect, visualOrSpeech))
    }

    @Test
    fun beingUnableToLookAtTheScreenSwitchesTheMeans() {
        val effect = model.assess(listOf(fact("gazeAvailability", "unavailable", 0.9)))

        assertTrue(effect.modalityFitness.getValue(Modality.VISUAL) < 0.2)
        assertEquals(
            listOf(Modality.SPEECH, Modality.VISUAL),
            model.modalityCandidates(effect, visualOrSpeech),
            "음성이 우선이되 막히면 시각으로 되돌아올 수 있어야 한다",
        )
    }

    @Test
    fun walkingDoesNotJustifySwitchingTheMeans() {
        // 걸으면 읽기가 조금 불편하지만, 수단을 통째로 바꿀 만큼은 아니다
        val effect = model.assess(listOf(fact("mobility", "walking", 0.86)))
        assertEquals(listOf(Modality.VISUAL), model.modalityCandidates(effect, visualOrSpeech))
    }

    @Test
    fun whenNothingFitsWellTheDefaultMeansIsKept() {
        // 볼 수도 없고 들을 수도 없는 상황 — 그래도 빈손을 주지는 않는다
        val effect = model.assess(
            listOf(
                fact("gazeAvailability", "unavailable", 0.9),
                fact("noiseLevel", "loud", 0.8),
            )
        )
        assertEquals(listOf(Modality.VISUAL), model.modalityCandidates(effect, visualOrSpeech))
    }

    @Test
    fun bystandersKeepSensitiveContentFromBeingReadAloud() {
        val effect = model.assess(
            listOf(
                fact("gazeAvailability", "unavailable", 0.9),
                fact("socialContext", "bystanderPresent", 0.9),
            )
        )
        assertEquals(
            listOf(Modality.VISUAL),
            model.modalityCandidates(effect, visualOrSpeech),
            "화면을 못 보더라도 주변에 대고 읽어주지는 않는다",
        )
    }

    @Test
    fun proposalsThatForbidSpeechAreNeverSwitchedToIt() {
        val effect = model.assess(listOf(fact("gazeAvailability", "unavailable", 0.9)))
        assertEquals(listOf(Modality.VISUAL), model.modalityCandidates(effect, visualOnly))
    }

    @Test
    fun theCauseOfAMeansChangeIsIdentifiable() {
        val effect = model.assess(listOf(fact("gazeAvailability", "unavailable", 0.9)))
        assertEquals("화면을 볼 수 없는 상태", effect.dominantFor(Modality.VISUAL)?.rule?.situation)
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
        assertEquals("으로", KoreanParticle.ro("음성"))      // ㅇ 받침
    }
}
