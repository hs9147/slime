package slime.core.plan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FocusContinuityTest {

    private val available = listOf("optionComparison", "optionComparison.select", "context.mobility")

    @Test
    fun keepsFocusWhenTheSamePlaceSurvives() {
        assertEquals(
            "optionComparison.select",
            FocusContinuity.nextFocus("optionComparison.select", available),
        )
    }

    @Test
    fun movesUpToTheOwningComponentWhenTheActionDisappears() {
        // 가림 전환으로 행동이 사라져도 초점은 그 항목에 남는다
        assertEquals(
            "optionComparison",
            FocusContinuity.nextFocus("optionComparison.save", available),
        )
    }

    @Test
    fun fallsBackToContainerWhenNothingRelatedRemains() {
        assertNull(FocusContinuity.nextFocus("otherTask.confirm", available))
        assertNull(FocusContinuity.nextFocus("otherTask", available))
    }

    @Test
    fun noPreviousFocusMeansNoRestoration() {
        assertNull(FocusContinuity.nextFocus(null, available))
        assertNull(FocusContinuity.nextFocus("", available))
    }
}
