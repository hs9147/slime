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
