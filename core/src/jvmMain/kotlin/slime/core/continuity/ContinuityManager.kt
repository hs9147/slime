package slime.core.continuity

import java.time.Instant

/** 테스트 주입 가능한 시계. 프로덕션은 시스템 시계, 테스트는 가상 시계. */
fun interface Clock {
    fun millis(): Long
}

enum class Grant { INTERACTIVE, OBSERVE, NONE }

data class ContinuityToken(
    val tokenId: String,
    val taskId: String,
    /**
     * 이 작업의 주체. 다중 사용자 Hub에서 A의 기기가 B의 작업을 요구하는 것을 막는다.
     *
     * 유일성은 여전히 taskId 단위다 — taskId를 사용자 범위로 발급하기 때문이다.
     * 이 필드는 유일성이 아니라 **격리**를 위한 것이며, 재식별 가능한 값을 넣지 않는다.
     */
    val subject: String? = null,
    val holder: String,
    val grant: Grant,
    val stateVersion: Long,
    val issuedAtMillis: Long,
    val leaseUntilMillis: Long,
    val handoff: HandoffInfo? = null,
)

data class HandoffInfo(
    val from: String,
    val reason: String,
    val snapshotRef: String,
    /**
     * 인계 시점에 원 보유 기기가 놓여 있던 논리적 초점 (HIG §10).
     * 받는 기기는 이 자리로 초점을 되돌린다 — 기기가 바뀌어도 사용자의 자리는 바뀌지 않는다.
     */
    val focusComponentId: String? = null,
)

/** 인계 준비 단계의 결과 — 현 보유 장치가 미커밋 입력을 커밋(또는 폐기)한 결과. */
sealed class PrepareResult {
    data class Committed(
        val stateVersion: Long,
        val snapshotRef: String,
        val focusComponentId: String? = null,
    ) : PrepareResult()

    data class Failed(val reason: String) : PrepareResult()
}

sealed class HandoffResult {
    data class Transferred(val token: ContinuityToken) : HandoffResult()

    /** 준비 실패 — 토큰은 원 보유자에 잔류한다 (아키텍처 §4.3 규칙 3). */
    data class Failed(val reason: String, val currentHolder: String) : HandoffResult()

    /** 이미 대상 장치가 보유 중 — 멱등 성공. */
    data class AlreadyHolder(val token: ContinuityToken) : HandoffResult()
}

/**
 * Continuity Manager (아키텍처 §4.3).
 *
 * 불변조건:
 * - 한 작업의 INTERACTIVE 토큰은 항상 정확히 1개. 다른 장치는 OBSERVE로 강등.
 * - 토큰은 리스 기반: 하트비트로 갱신, 만료 시 회수되고 작업은 suspended.
 *   (장치 크래시·연결 단절 시 소유권 미아 방지)
 * - 인계는 준비(커밋)→스냅샷→이전 순서. 준비 실패 시 토큰은 원 보유자에 남는다.
 * - 암묵 강탈 금지: 이전은 이 API를 통해서만 일어난다. 비보유 장치의 입력은
 *   렌더러가 grantOf()==OBSERVE로 로컬 차단하고 "가져오기"를 제시한다.
 *
 * 시간 예산은 `slime.core.channel.HandoffBudget`에 있고 전송 계층이 강제한다 —
 * 여기서는 순서와 소유권 불변조건만 보장한다. 특정 어댑터(gRPC 등)가 아니라
 * 전송 계약 수준에 둔 이유는 질의 회신 Q3-a에 있다: 어느 어댑터 구성이 되든
 * 강제 지점이 같아야 ADR-6을 기다리지 않는다.
 */
class ContinuityManager(
    private val clock: Clock,
    private val leaseMillis: Long = 30_000,
    private val onLeaseExpired: (taskId: String, lastHolder: String) -> Unit = { _, _ -> },
) {
    private data class TaskState(
        var interactive: ContinuityToken?,
        val observers: MutableSet<String> = mutableSetOf(),
        /** 이 작업의 주체. 한 번 정해지면 바뀌지 않는다. */
        var subject: String? = null,
    )

    private val tasks = mutableMapOf<String, TaskState>()
    private var seq = 0

    @Synchronized
    fun issue(
        taskId: String,
        device: String,
        stateVersion: Long,
        subject: String? = null,
    ): ContinuityToken {
        sweep(taskId)
        val state = tasks.getOrPut(taskId) { TaskState(null) }
        check(state.interactive == null) {
            "task $taskId already has an interactive holder: ${state.interactive!!.holder}"
        }
        state.subject = subject
        val token = newToken(taskId, device, stateVersion, subject, handoff = null)
        state.interactive = token
        state.observers.remove(device)
        return token
    }

    @Synchronized
    fun observe(taskId: String, device: String) {
        val state = tasks.getOrPut(taskId) { TaskState(null) }
        if (state.interactive?.holder != device) state.observers.add(device)
    }

    /** 렌더러의 입력 차단 판단 기준. */
    @Synchronized
    fun grantOf(taskId: String, device: String): Grant {
        sweep(taskId)
        val state = tasks[taskId] ?: return Grant.NONE
        return when {
            state.interactive?.holder == device -> Grant.INTERACTIVE
            device in state.observers -> Grant.OBSERVE
            else -> Grant.NONE
        }
    }

    /** @return 갱신된 토큰, 만료·불일치 시 null (보유 장치는 재발급 경로로 가야 한다) */
    @Synchronized
    fun heartbeat(tokenId: String): ContinuityToken? {
        for ((taskId, state) in tasks) {
            val token = state.interactive ?: continue
            if (token.tokenId != tokenId) continue
            sweep(taskId)
            val alive = state.interactive ?: return null
            if (alive.tokenId != tokenId) return null
            val renewed = alive.copy(leaseUntilMillis = clock.millis() + leaseMillis)
            state.interactive = renewed
            return renewed
        }
        return null
    }

    /**
     * 인계 프로토콜: 검증 → 준비(현 보유자 커밋) → 토큰 이전 → 원 보유자 강등.
     * prepare는 Hub가 현 보유 장치와 통신하는 클로저다.
     */
    @Synchronized
    fun handoff(
        taskId: String,
        to: String,
        reason: String,
        /** 인계를 요구하는 주체. 작업의 주체와 다르면 거부한다. */
        subject: String? = null,
        prepare: (currentHolder: String) -> PrepareResult,
    ): HandoffResult {
        sweep(taskId)
        val state = tasks[taskId]
        val current = state?.interactive
            ?: return HandoffResult.Failed("no interactive holder (task suspended?)", currentHolder = "none")
        if (state.subject != null && subject != state.subject) {
            // 남의 작업을 가져가려는 요구는 소유권 문제이지 인계 실패가 아니다
            return HandoffResult.Failed(
                "다른 주체의 작업이다 — 요구 주체와 작업 주체가 다르다",
                current.holder,
            )
        }
        if (current.holder == to) return HandoffResult.AlreadyHolder(current)

        return when (val prepared = prepare(current.holder)) {
            is PrepareResult.Failed ->
                // 토큰은 원 보유자에 잔류 — 목적지에 재시도 UI를 제시할 근거
                HandoffResult.Failed(prepared.reason, current.holder)

            is PrepareResult.Committed -> {
                val token = newToken(
                    taskId, to, prepared.stateVersion, state.subject,
                    handoff = HandoffInfo(
                        from = current.holder,
                        reason = reason,
                        snapshotRef = prepared.snapshotRef,
                        focusComponentId = prepared.focusComponentId,
                    ),
                )
                state.interactive = token
                state.observers.add(current.holder) // 강등: 표시 유지, 입력 차단
                state.observers.remove(to)
                HandoffResult.Transferred(token)
            }
        }
    }

    /** 만료 리스 회수. Hub가 주기적으로 호출하거나, 모든 공개 API가 진입 시 수행한다. */
    @Synchronized
    fun sweepAll() = tasks.keys.toList().forEach { sweep(it) }

    private fun sweep(taskId: String) {
        val state = tasks[taskId] ?: return
        val token = state.interactive ?: return
        if (token.leaseUntilMillis <= clock.millis()) {
            state.interactive = null
            state.observers.add(token.holder)
            onLeaseExpired(taskId, token.holder)
        }
    }

    private fun newToken(
        taskId: String,
        holder: String,
        stateVersion: Long,
        subject: String?,
        handoff: HandoffInfo?,
    ): ContinuityToken {
        val now = clock.millis()
        return ContinuityToken(
            tokenId = "ct-%06d".format(++seq),
            taskId = taskId,
            subject = subject,
            holder = holder,
            grant = Grant.INTERACTIVE,
            stateVersion = stateVersion,
            issuedAtMillis = now,
            leaseUntilMillis = now + leaseMillis,
            handoff = handoff,
        )
    }
}

/** ContinuityToken → contracts/continuity-token.schema.json 직렬화. */
object TokenJson {
    fun toJson(token: ContinuityToken): String = buildString {
        append("{\"specVersion\":\"slime.continuity/1.0\"")
        append(",\"tokenId\":\"").append(token.tokenId).append('"')
        append(",\"taskId\":\"").append(token.taskId).append('"')
        token.subject?.let { append(",\"subject\":\"").append(it).append('"') }
        append(",\"holder\":\"").append(token.holder).append('"')
        append(",\"grant\":\"").append(token.grant.name.lowercase()).append('"')
        append(",\"stateVersion\":").append(token.stateVersion)
        append(",\"issuedAt\":\"").append(Instant.ofEpochMilli(token.issuedAtMillis)).append('"')
        append(",\"leaseUntil\":\"").append(Instant.ofEpochMilli(token.leaseUntilMillis)).append('"')
        token.handoff?.let { h ->
            append(",\"handoff\":{\"from\":\"").append(h.from)
            append("\",\"reason\":\"").append(h.reason)
            append("\",\"snapshotRef\":\"").append(h.snapshotRef).append('"')
            h.focusComponentId?.let { append(",\"focusComponentId\":\"").append(it).append('"') }
            append("}")
        }
        append("}")
    }
}
