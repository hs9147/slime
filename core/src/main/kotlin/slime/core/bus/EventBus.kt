package slime.core.bus

import kotlinx.serialization.json.JsonElement

/**
 * CloudEvents 형태의 이벤트 봉투 (아키텍처 §3.2).
 * id는 멱등키 — 동일 id 재발행은 전달되지 않는다.
 */
data class Envelope(
    val id: String,
    val type: String,
    val source: String,
    val time: String? = null,
    val taskId: String? = null,
    val stateVersion: Long? = null,
    val data: JsonElement? = null,
)

fun interface EventHandler {
    fun handle(event: Envelope)
}

/**
 * 인메모리 이벤트 버스 (M1/M2 Hub 내부용).
 *
 * 보장:
 * - 멱등성: 동일 id의 재발행은 무시된다 (재생·중복 실행 위협 대응)
 * - 순서: 단일 발행자 기준, 구독자는 발행 순서대로 수신한다
 * - 감사: AuditTrail 구독자가 전체 이벤트를 순서대로 기록한다
 *
 * 구독은 type 완전일치 또는 "*" (전체). 전달은 동기식이다 — Hub 프로세스 내
 * 결합만 담당하고, 디바이스 채널(gRPC)은 어댑터가 이 버스에 브리지한다.
 */
class InProcessEventBus {
    private val handlers = mutableMapOf<String, MutableList<EventHandler>>()
    private val seenIds = mutableSetOf<String>()

    @Synchronized
    fun subscribe(type: String, handler: EventHandler) {
        handlers.getOrPut(type) { mutableListOf() }.add(handler)
    }

    /** @return false면 중복 id로 무시됨 */
    @Synchronized
    fun publish(event: Envelope): Boolean {
        if (!seenIds.add(event.id)) return false
        val targets = (handlers["*"].orEmpty() + handlers[event.type].orEmpty())
        targets.forEach { it.handle(event) }
        return true
    }
}

/** 전체 이벤트를 순서대로 기록하는 감사 구독자. Audit Log의 인메모리 전신. */
class AuditTrail : EventHandler {
    private val _events = mutableListOf<Envelope>()
    val events: List<Envelope> get() = synchronized(_events) { _events.toList() }

    override fun handle(event: Envelope) {
        synchronized(_events) { _events.add(event) }
    }

    fun attachTo(bus: InProcessEventBus) = bus.subscribe("*", this)
}
