package slime.core.bus

import kotlinx.serialization.json.JsonElement

/**
 * CloudEvents 형태의 이벤트 봉투 (아키텍처 §3.2).
 *
 * id는 멱등키 — 동일 id 재발행은 전달되지 않는다.
 * Hub 내부 버스와 디바이스↔Hub 채널이 같은 봉투를 사용하므로 commonMain에 둔다.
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
