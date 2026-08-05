package slime.core.continuity

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DraftCheckpointTest {

    private val t0 = 1_000_000L

    private fun decide(
        now: Long,
        lastEditAt: Long,
        lastFlushAt: Long = 0,
        leaseUntil: Long? = null,
    ) = DraftCheckpoint.decide(now, lastEditAt, lastFlushAt, leaseUntil)

    @Test
    fun nothingChangedMeansNothingToSend() {
        assertEquals(
            DraftCheckpoint.Decision.Hold,
            decide(now = t0 + 60_000, lastEditAt = t0, lastFlushAt = t0),
        )
    }

    @Test
    fun stillTypingIsNotYetSaved() {
        assertEquals(
            DraftCheckpoint.Decision.Hold,
            decide(now = t0 + 1_500, lastEditAt = t0, leaseUntil = t0 + 30_000),
        )
    }

    @Test
    fun pausingSavesAfterTheDebounce() {
        assertEquals(
            DraftCheckpoint.Decision.Flush(DraftCheckpoint.Reason.IDLE),
            decide(now = t0 + 2_000, lastEditAt = t0, leaseUntil = t0 + 30_000),
        )
    }

    @Test
    fun anExpiringLeaseDoesNotWaitForThePause() {
        // 여기서 debounce를 기다리면 준비 단계 없이 회수되어 입력이 사라진다
        assertEquals(
            DraftCheckpoint.Decision.Flush(DraftCheckpoint.Reason.LEASE_EXPIRING),
            decide(now = t0, lastEditAt = t0 - 100, leaseUntil = t0 + 10_000),
        )
    }

    @Test
    fun theExpiringLeaseRuleOnlyAppliesWhenThereIsSomethingToSave() {
        assertEquals(
            DraftCheckpoint.Decision.Hold,
            decide(now = t0, lastEditAt = t0 - 100, lastFlushAt = t0, leaseUntil = t0 + 1_000),
        )
    }

    @Test
    fun withoutALeaseOnlyTheIdleRuleApplies() {
        // 리스를 쥐고 있지 않으면 만료로 잃을 것도 없다
        assertEquals(
            DraftCheckpoint.Decision.Hold,
            decide(now = t0 + 500, lastEditAt = t0, leaseUntil = null),
        )
        assertEquals(
            DraftCheckpoint.Decision.Flush(DraftCheckpoint.Reason.IDLE),
            decide(now = t0 + 3_000, lastEditAt = t0, leaseUntil = null),
        )
    }

    @Test
    fun aSurfaceThatKeepsNothingSendsNothing() {
        // 보관하지 않기로 한 표면에서 체크포인트를 보내면 그것이 곧 보관이다
        assertEquals(
            DraftCheckpoint.Decision.Hold,
            DraftCheckpoint.decide(
                now = t0 + 10_000, lastEditAt = t0, lastFlushAt = 0,
                leaseUntil = t0 + 1_000, policy = DraftPolicy.NOT_PERSISTED,
            ),
        )
    }

    @Test
    fun onlyTheSurfaceThatLosesInputWarnsAboutIt() {
        // 보관되는 표면: flush가 조용히 처리한다 — 경고할 사실이 없다
        assertFalse(
            DraftCheckpoint.shouldWarnOfLoss(
                now = t0, leaseUntil = t0 + 5_000, hasInput = true,
                policy = DraftPolicy.PERSISTED,
            )
        )
        assertTrue(
            DraftCheckpoint.shouldWarnOfLoss(
                now = t0, leaseUntil = t0 + 30_000, hasInput = true,
                policy = DraftPolicy.NOT_PERSISTED,
            )
        )
    }

    @Test
    fun theWarningComesEarlyEnoughToFinishTyping() {
        // 저장할 시간(10초)이 아니라 제출을 마칠 시간(60초)이 기준이다
        assertFalse(
            DraftCheckpoint.shouldWarnOfLoss(
                now = t0, leaseUntil = t0 + 61_000, hasInput = true,
                policy = DraftPolicy.NOT_PERSISTED,
            )
        )
        assertTrue(
            DraftCheckpoint.shouldWarnOfLoss(
                now = t0, leaseUntil = t0 + 60_000, hasInput = true,
                policy = DraftPolicy.NOT_PERSISTED,
            )
        )
    }

    @Test
    fun anEmptyFormHasNothingToLose() {
        assertFalse(
            DraftCheckpoint.shouldWarnOfLoss(
                now = t0, leaseUntil = t0 + 1_000, hasInput = false,
                policy = DraftPolicy.NOT_PERSISTED,
            )
        )
    }

    @Test
    fun aDraftDoesNotOutliveTheSessionThatWroteIt() {
        // §6.2 — 세션이 끝나면 토큰을 회수한다. 그 사람의 쓰던 글만 서버에 남으면 같은 규칙에 구멍이 난다
        assertEquals(
            t0 + 3_600_000,
            DraftCheckpoint.expiresAt(flushedAt = t0, sessionExpiresAt = t0 + 3_600_000),
        )
    }

    @Test
    fun aLongSessionDoesNotExtendDraftRetentionPastTheCeiling() {
        assertEquals(
            t0 + DraftCheckpoint.MAX_RETENTION_MS,
            DraftCheckpoint.expiresAt(flushedAt = t0, sessionExpiresAt = t0 + 30L * 24 * 3_600_000),
        )
    }

    @Test
    fun aLeaseAlreadyPastDueStillTriesToSave() {
        // 만료 직후에도 마지막 시도는 한다 — Outbox가 재접속 때 흘려보낸다
        assertEquals(
            DraftCheckpoint.Decision.Flush(DraftCheckpoint.Reason.LEASE_EXPIRING),
            decide(now = t0, lastEditAt = t0 - 100, leaseUntil = t0 - 5_000),
        )
    }
}
