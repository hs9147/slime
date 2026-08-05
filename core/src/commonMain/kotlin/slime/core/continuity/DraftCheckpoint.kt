package slime.core.continuity

/**
 * 이 작성 영역의 미전송 입력을 서버가 보관하는가.
 *
 * 계획이 선언하고 렌더러가 따른다. 렌더러가 짐작하면 안 된다 — 보관 여부는
 * 도메인 판단이고(평가 초안은 보관하지 않는다), 틀리게 짐작하면 사용자에게
 * 없는 안전을 약속하거나 있는 안전을 숨기게 된다.
 */
enum class DraftPolicy(val wire: String) {
    /** 체크포인트를 서버에 올린다. 리스가 만료돼도 돌아오면 이어진다. */
    PERSISTED("persisted"),

    /** 보관하지 않는다. 리스 만료가 곧 유실이다. */
    NOT_PERSISTED("notPersisted");

    companion object {
        fun from(wire: String?): DraftPolicy? = entries.firstOrNull { it.wire == wire }
    }
}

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

    /**
     * 보관하지 않는 표면에서 만료를 미리 알리는 시점.
     *
     * [LEASE_MARGIN_MS]보다 훨씬 이른 이유는 요구하는 행동이 다르기 때문이다.
     * 보관되는 표면의 10초는 **기계가 저장할 시간**이지만, 여기서의 60초는
     * **사람이 제출을 마칠 시간**이다.
     */
    const val UNRECOVERABLE_WARN_MS = 60_000L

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
        policy: DraftPolicy = DraftPolicy.PERSISTED,
    ): Decision {
        // 보관하지 않기로 한 표면에는 보낼 곳이 없다. 대신 [shouldWarnOfLoss]로 미리 알린다.
        if (policy == DraftPolicy.NOT_PERSISTED) return Decision.Hold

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
     * 만료가 임박했음을 사용자에게 알려야 하는가.
     *
     * 보관되는 표면에서는 알리지 않는다 — T-10초 flush가 조용히 처리하므로 알릴 사실이
     * 없고, 아무 일도 일어나지 않을 일을 경고하면 다음 경고가 무시된다.
     *
     * 보관하지 않는 표면에서만, 되돌릴 수 없는 유실이 일어나기 전에 알린다. 문구는
     * 사후 복구가 아니라 **사전 행동**을 요구해야 한다 — 만료 후에는 할 수 있는 일이 없다.
     *
     * @param hasInput 지금 작성 중인 내용이 있는가. 없으면 잃을 것도 없다.
     */
    fun shouldWarnOfLoss(
        now: Long,
        leaseUntil: Long?,
        hasInput: Boolean,
        policy: DraftPolicy,
    ): Boolean {
        if (policy != DraftPolicy.NOT_PERSISTED || !hasInput || leaseUntil == null) return false
        return leaseUntil - now <= UNRECOVERABLE_WARN_MS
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
