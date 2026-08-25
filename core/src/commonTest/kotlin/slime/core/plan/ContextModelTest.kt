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

    // ── 입력 정밀도 축 ────────────────────────────────────────────

    @Test
    fun noiseTakesAttentionButNotSteadiness() {
        // 축이 섞이면 "시끄러우니 버튼을 키운다"가 나온다
        val effect = model.assess(listOf(fact("noiseLevel", "loud", 0.8)))
        assertEquals(TargetSize.STANDARD, model.targetFor(effect.precisionLoad))
    }

    @Test
    fun oneHandNeedsBiggerTargetsWithoutNeedingLessInformation() {
        val effect = model.assess(listOf(fact("handAvailability", "oneHand", 0.9)))
        // 밀도 상한은 표준까지만 내려간다 — 정보를 줄일 상황은 아니다
        assertEquals(Density.STANDARD, model.capFor(effect.attentionLoad))
        assertEquals(TargetSize.LARGE, model.targetFor(effect.precisionLoad))
        assertEquals("한 손만 쓸 수 있는 상태", effect.dominantForInput?.rule?.situation)
    }

    @Test
    fun handsUnavailableIsNotATargetSizeProblem() {
        // 손을 못 쓰면 크게 만들어도 못 누른다. 이 축이 답할 수 없는 상황이다.
        val effect = model.assess(listOf(fact("handAvailability", "none", 0.9)))
        assertEquals(TargetSize.STANDARD, model.targetFor(effect.precisionLoad))
        assertEquals(null, effect.dominantForInput)
    }

    // ── 비터치 입력 축 ────────────────────────────────────────────

    @Test
    fun handsUnavailableAsksForANonTouchInput() {
        // 위 시험이 «이 축은 답할 수 없다»를 고정했다면, 이것은 **무엇이 답인가**를 고정한다.
        val effect = model.assess(listOf(fact("handAvailability", "none", 0.9)))
        assertTrue(effect.handsFree)
    }

    @Test
    fun oneHandIsNotHandsFree() {
        // 한 손은 정도의 문제이고 큰 목표가 답이다 — 음성으로 갈아타지 않는다.
        val effect = model.assess(listOf(fact("handAvailability", "oneHand", 0.9)))
        assertTrue(!effect.handsFree)
        assertEquals(TargetSize.LARGE, model.targetFor(effect.precisionLoad))
    }

    @Test
    fun anUncertainGuessDoesNotOpenTheMicrophone() {
        // 임계 아래 추정은 어떤 축도 건드리지 않는다 — 이 축도 예외가 아니다.
        // 여기가 새는 것은 특히 나쁘다: 잘못 짚으면 마이크가 열린다.
        val effect = model.assess(listOf(fact("handAvailability", "none", 0.5)))
        assertTrue(!effect.handsFree)
    }

    @Test
    fun precisionCostsAccumulateAcrossSituations() {
        // 걸으며 한 손으로 쓰는 상황 — 각각으로도 넘지만 함께면 더 확실하다
        val effect = model.assess(
            listOf(
                fact("mobility", "walking", 0.9),
                fact("handAvailability", "oneHand", 0.9),
            )
        )
        assertEquals(0.8, effect.precisionLoad)
        assertEquals(TargetSize.LARGE, model.targetFor(effect.precisionLoad))
    }

    @Test
    fun anInputAxisIsAddedByDataNotByCode() {
        val custom = ContextModel(
            listOf(
                ContextRule(
                    "vibration", "high", minConfidence = 0.6,
                    precisionCost = 0.9, situation = "흔들리는 차 안",
                )
            )
        )
        val effect = custom.assess(listOf(fact("vibration", "high", 0.7)))
        assertEquals(TargetSize.LARGE, custom.targetFor(effect.precisionLoad))
        // 정밀도만 깎았으므로 정보량은 건드리지 않는다
        assertEquals(Density.DETAIL, custom.capFor(effect.attentionLoad))
        assertEquals("흔들리는 차 안", effect.dominantForInput?.rule?.situation)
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
