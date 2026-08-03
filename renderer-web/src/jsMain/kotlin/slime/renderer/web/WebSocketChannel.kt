package slime.renderer.web

import kotlinx.browser.window
import org.w3c.dom.MessageEvent
import org.w3c.dom.WebSocket
import slime.core.bus.Envelope
import slime.core.channel.ChannelState
import slime.core.channel.EnvelopeChannel
import slime.core.channel.EnvelopeCodec
import slime.core.channel.Outbox

/**
 * 웹 전송 어댑터 (ADR-6: 브라우저는 gRPC 양방향 스트림 불가 → WebSocket).
 *
 * 채널 계약만 구현하고 상위 계층은 이 클래스를 알지 못한다.
 * - 끊기면 지수 백오프로 재접속하고, 그동안의 송신은 Outbox가 버퍼링한다
 * - 디코딩 실패 봉투는 폐기한다 (P7 — 스키마 밖 메시지는 버스에 올리지 않는다)
 */
class WebSocketChannel(
    private val url: String,
    private val maxBackoffMs: Int = 8000,
) : EnvelopeChannel {

    private var socket: WebSocket? = null
    private var backoffMs = 500
    private var closedByUser = false
    private val envelopeHandlers = mutableListOf<(Envelope) -> Unit>()
    private val stateHandlers = mutableListOf<(ChannelState) -> Unit>()
    private val outbox = Outbox { envelope ->
        socket?.send(EnvelopeCodec.encode(envelope))
    }

    override var state: ChannelState = ChannelState.CLOSED
        private set

    fun connect() {
        closedByUser = false
        transition(ChannelState.CONNECTING)
        val ws = WebSocket(url)
        socket = ws

        ws.onopen = {
            backoffMs = 500
            transition(ChannelState.OPEN)
        }
        ws.onmessage = { event ->
            val text = (event as? MessageEvent)?.data as? String
            if (text != null) {
                runCatching { EnvelopeCodec.decode(text) }
                    .onSuccess { envelope -> envelopeHandlers.forEach { it(envelope) } }
                    .onFailure { console.warn("봉투 폐기: ${it.message}") }
            }
        }
        ws.onclose = {
            transition(ChannelState.CLOSED)
            if (!closedByUser) scheduleReconnect()
        }
        ws.onerror = { /* onclose가 이어서 발생한다 */ }
    }

    override fun send(envelope: Envelope) {
        outbox.submit(envelope)
    }

    override fun onEnvelope(handler: (Envelope) -> Unit) {
        envelopeHandlers += handler
    }

    override fun onState(handler: (ChannelState) -> Unit) {
        stateHandlers += handler
    }

    override fun close() {
        closedByUser = true
        socket?.close()
        socket = null
    }

    private fun scheduleReconnect() {
        val delay = backoffMs
        backoffMs = minOf(backoffMs * 2, maxBackoffMs)
        window.setTimeout({ if (!closedByUser) connect() }, delay)
    }

    private fun transition(next: ChannelState) {
        state = next
        outbox.onState(next)
        stateHandlers.forEach { it(next) }
    }
}
