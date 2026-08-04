package slime.core.channel

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import slime.core.bus.Envelope

/**
 * 봉투의 와이어 형식 (CloudEvents 1.0 구조화 모드).
 *
 * 전송 수단(gRPC·WebSocket·Watch Connectivity)이 무엇이든 바이트 위의 표현은
 * 이 하나다 — 전송 어댑터 교체 비용을 어댑터 계층에 가두는 근거 (ADR-6).
 */
object EnvelopeCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(envelope: Envelope): String = buildJsonObject {
        put("specversion", JsonPrimitive("1.0"))
        put("id", JsonPrimitive(envelope.id))
        put("type", JsonPrimitive(envelope.type))
        put("source", JsonPrimitive(envelope.source))
        envelope.time?.let { put("time", JsonPrimitive(it)) }
        envelope.taskId?.let { put("slimetaskid", JsonPrimitive(it)) }
        envelope.stateVersion?.let { put("slimestateversion", JsonPrimitive(it)) }
        envelope.data?.let { put("data", it) }
    }.toString()

    /** @throws CodecException 필수 필드 누락·형식 오류 시. 호출자는 봉투를 폐기해야 한다 (P7). */
    fun decode(text: String): Envelope {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }
            .getOrElse { throw CodecException("JSON 객체가 아님") }
        return Envelope(
            id = obj.required("id"),
            type = obj.required("type"),
            source = obj.required("source"),
            time = obj.optional("time"),
            taskId = obj.optional("slimetaskid"),
            stateVersion = obj["slimestateversion"]?.let {
                runCatching { it.jsonPrimitive.longOrNull }.getOrNull()
            },
            data = obj["data"]?.takeIf { it !is JsonNull },
        )
    }

    class CodecException(message: String) : Exception(message)

    private fun JsonObject.required(key: String): String =
        optional(key) ?: throw CodecException("필수 필드 누락: $key")

    private fun JsonObject.optional(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()
}
