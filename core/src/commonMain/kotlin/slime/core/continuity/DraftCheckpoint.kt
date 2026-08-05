package slime.core.continuity

/**
 * 미전송 초안의 체크포인트 시점 판단.
 *
 * 유실 위험은 **리스 만료**에서 온다. 명시적 인계에는 준비 단계가 있어 미커밋 입력을
 * 커밋하지만, 리스 만료는 준비 없이 토큰을 회수한다(백그라운드 탭에서 하트비트가
 * 끊기는 경우가 대표적이다). 그래서 저장 주기를 글자 수가 아니라 **리스 생명주기**에
 * 묶는다 — "N자마다"는 임의 임계값이고 짧은 메시지가 대부분인 대화에서 실효가 없다.
 *
 * 규칙은 둘뿐이다.
 * - 입력이 멈추면 [IDLE_DEBOUNCE_MS] 뒤에 저장한다.
 * - 리스 만료 [LEASE_MARGIN_MS] 전에는 입력 중이라도 강제로 저장한다.
 */
object DraftCheckpoint {

    const val IDLE_DEBOUNCE_MS = 2_000L
    const val LEASE_MARGIN_MS = 10_000L

    /**
     * 서버 보관 상한. 초안이 서버에 있는 이유는 "리스가 만료된 사용자가 돌아왔을 때
     * 이어 주는 것" 하나뿐이므로, 그 복구 시나리오보다 오래 둘 근거가 없다.
     */
    const val MAX_RETENTION_MS = 24 * 60 * 60 * 1000L

    enum class Reason {
        /** 입력이 멈춰 안정된 상태 */
        IDLE,

        /** 리스가 곧 만료된다 — 지금 저장하지 않으면 준비 단계 없이 회수된다 */
        LEASE_EXPIRING,
    }

    sealed class Decision {
        data object Hold : Decision()
        data class Flush(val reason: Reason) : Decision()
    }

    /**
     * @param lastEditAt 마지막 입력 시각. 저장 이후 입력이 없으면 [lastFlushAt] 이하다.
     * @param leaseUntil 현재 리스 만료 시각. 보유하지 않으면 null.
     */
    fun decide(
        now: Long,
        lastEditAt: Long,
        lastFlushAt: Long,
        leaseUntil: Long?,
    ): Decision {
        // 저장한 뒤로 바뀐 것이 없으면 보낼 것도 없다
        if (lastEditAt <= lastFlushAt) return Decision.Hold

        // 만료가 임박하면 debounce를 기다리지 않는다 — 기다리다 놓치는 것이 유실이다
        if (leaseUntil != null && leaseUntil - now <= LEASE_MARGIN_MS) {
            return Decision.Flush(Reason.LEASE_EXPIRING)
        }

        if (now - lastEditAt >= IDLE_DEBOUNCE_MS) return Decision.Flush(Reason.IDLE)

        return Decision.Hold
    }

    /**
     * 저장한 초안을 서버에서 지울 시각.
     *
     * 인증 세션이 상한보다 먼저 끝나면 세션을 따른다. §6.2에서 세션 만료는 그 주체의
     * 토큰을 즉시 회수한다고 정했는데, 회수된 뒤에도 그 사람이 쓰던 글이 서버에 남아
     * 있으면 같은 규칙에 구멍이 난다.
     *
     * @param sessionExpiresAt 인증 세션 만료 시각. 세션 개념이 없는 배치는 null.
     */
    fun expiresAt(flushedAt: Long, sessionExpiresAt: Long?): Long =
        minOf(flushedAt + MAX_RETENTION_MS, sessionExpiresAt ?: Long.MAX_VALUE)
}
