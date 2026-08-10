package slime.core.channel

import slime.core.bus.Envelope

enum class ChannelState { CONNECTING, OPEN, CLOSED }

/**
 * 디바이스↔Hub 전송 추상화 (아키텍처 §3.2, ADR-6).
 *
 * 구현체: 웹은 WebSocket, Android는 gRPC 양방향 스트림, Apple Watch는
 * Watch Connectivity. 상위 계층(렌더러·Hub)은 이 인터페이스만 안다 —
 * 전송 단일화 여부(ADR-6)를 나중에 결정해도 상위 코드는 바뀌지 않는다.
 */
interface EnvelopeChannel {
    val state: ChannelState
    fun send(envelope: Envelope)
    fun onEnvelope(handler: (Envelope) -> Unit)
    fun onState(handler: (ChannelState) -> Unit)
    fun close()
}

/**
 * 인계 시간 예산 — **전송 계약 수준의 속성이다** (질의 회신 Q3-a).
 *
 * 어댑터마다 따로 두면 전송이 단일화되는지(ADR-6)에 따라 강제 지점이 달라지지만,
 * 여기에 두면 어느 쪽이 되든 자리가 같다. 그래서 이 항목은 ADR-6을 기다리지 않는다.
 *
 * **이 값들은 목표값이지 게이트가 아니다.** 출처가 제안서이고 실기기 측정 근거가 없다.
 * 실측이 이 수를 부정하면 수를 고친 뒤에 게이트를 넣는다 — 순서가 반대가 되면
 * 측정되지 않은 숫자가 기준이 된다.
 */
object HandoffBudget {
    /** 인계 전체(검증→준비→이전) 목표 예산. */
    const val TOTAL_MS = 1_000L

    /** 단계 하나의 목표 예산. */
    const val STEP_MS = 300L
}

/**
 * 연결이 끊긴 동안의 송신 버퍼 (아키텍처 §3.1 Degraded Mode).
 *
 * 재접속 시 순서대로 흘려보내며, 동일 id는 한 번만 전송한다 — 서버 측
 * 멱등 처리와 짝을 이뤄 재생·중복 실행을 막는다.
 */
class Outbox(private val transmit: (Envelope) -> Unit) {
    private val pending = mutableListOf<Envelope>()
    private val submittedIds = mutableSetOf<String>()
    private var open = false

    val pendingCount: Int get() = pending.size

    /** @return false면 동일 id가 이미 제출되어 무시됨 */
    fun submit(envelope: Envelope): Boolean {
        if (!submittedIds.add(envelope.id)) return false
        if (open) transmit(envelope) else pending += envelope
        return true
    }

    fun onState(state: ChannelState) {
        when (state) {
            ChannelState.OPEN -> {
                open = true
                val flushing = pending.toList()
                pending.clear()
                flushing.forEach(transmit)
            }
            else -> open = false
        }
    }
}
