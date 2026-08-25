package slime.renderer.web

import kotlinx.browser.window
import org.w3c.dom.CloseEvent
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
 *
 * ## 토큰 (society Hub, 2026-08-24)
 *
 * **Hub가 토큰 없이는 업그레이드를 거부한다.** 브라우저는 WebSocket에 헤더를 붙일 수
 * 없으므로 **서브프로토콜이 유일한 표준 통로**다 — `Sec-WebSocket-Protocol: bearer, <token>`.
 *
 * **서브프로토콜 값은 HTTP 토큰 문자만 담는다.** 아무 문자열이나 넣으면 `WebSocket`
 * 생성자가 **서버에 닿기도 전에 던진다.** JWT는 base64url과 점뿐이라 이 조건을 만족한다.
 *
 * **`ChannelState`는 늘리지 않았다.** 인증 실패를 상태로 만들면 `core` 계약이 바뀌고
 * 다른 어댑터(Android·Watch)까지 그 값을 다뤄야 한다 — **웹만의 사정이므로 웹에 둔다.**
 */
class WebSocketChannel(
    private val url: String,
    /**
     * 붙을 때마다 부른다. **한 번 받아 두지 않는다** — 토큰은 만료되고,
     * 재접속은 만료 뒤에 일어나는 것이 보통이다.
     *
     * `null`이면 **연결하지 않는다.** 토큰 없이 붙으면 Hub가 거절하고,
     * 그것을 백오프로 재시도하면 **로그인하지 않은 화면이 서버를 계속 두드린다.**
     */
    private val token: () -> String?,
    private val maxBackoffMs: Int = 8000,
) : EnvelopeChannel {

    private var socket: WebSocket? = null
    private var backoffMs = 500
    private var closedByUser = false
    private val envelopeHandlers = mutableListOf<(Envelope) -> Unit>()
    private val stateHandlers = mutableListOf<(ChannelState) -> Unit>()
    private val authHandlers = mutableListOf<() -> Unit>()
    private val outbox = Outbox { envelope ->
        socket?.send(EnvelopeCodec.encode(envelope))
    }

    override var state: ChannelState = ChannelState.CLOSED
        private set

    /** 인증이 거부됐을 때 부른다. **재접속하지 않는다** — 다시 붙는 것은 로그인의 일이다 */
    fun onAuthRejected(handler: () -> Unit) {
        authHandlers += handler
    }

    fun connect() {
        closedByUser = false

        val bearer = token()
        if (bearer == null) {
            // **토큰이 없으면 아예 열지 않는다.** 열어 봐야 거절이고, 거절을 백오프로
            // 되풀이하면 로그인하지 않은 화면이 서버를 계속 두드린다
            transition(ChannelState.CLOSED)
            authHandlers.forEach { it() }
            return
        }

        transition(ChannelState.CONNECTING)
        // 서브프로토콜 둘 — 이름과 값. Hub가 `parts[0] == "bearer"`를 보고 `parts[1]`을 쓴다
        val ws = WebSocket(url, arrayOf(BEARER, bearer))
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
        ws.onclose = { event ->
            transition(ChannelState.CLOSED)
            // **`1008`은 백오프로 풀리지 않는다.** Hub가 토큰을 확인하고 거절한 것이므로
            // 같은 토큰으로 다시 붙어 봐야 같은 답이 온다 — 되풀이하면 서버만 두드린다
            val rejected = (event as? CloseEvent)?.code?.toInt() == POLICY_VIOLATION
            if (rejected) authHandlers.forEach { it() }
            else if (!closedByUser) scheduleReconnect()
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

    private companion object {
        /** 서브프로토콜 이름. Hub의 `tokenOfHandshake`가 이 낱말을 본다 */
        const val BEARER = "bearer"

        /** `1008 Policy Violation` — Hub가 인증 거부에 쓴다 */
        const val POLICY_VIOLATION = 1008
    }

    private fun transition(next: ChannelState) {
        state = next
        outbox.onState(next)
        stateHandlers.forEach { it(next) }
    }
}
