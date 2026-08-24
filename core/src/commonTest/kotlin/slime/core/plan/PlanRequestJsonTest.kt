package slime.core.plan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * JSON → [PlanRequest] (`ADR-1` 안 A).
 *
 * **이 경로가 society와 `core` 사이의 유일한 이음매다.** 여기가 조용히 기본값으로
 * 메우면 **계획이 달라진 것을 아무도 모른다** — 화면은 그려지기 때문이다.
 */
class PlanRequestJsonTest {

    private val minimal = """
        {
          "taskId": "task-1", "stateVersion": 3, "trigger": "userAction",
          "snapshotRef": "snapshot://x",
          "proposal": {
            "proposalId": "p-1", "taskId": "task-1", "agentId": "agent:a",
            "trustTier": "community", "confidence": 0.9,
            "expiresAt": "2030-01-01T00:00:00Z",
            "components": [{ "role": "summary", "contentRef": "artifact://x/1" }]
          },
          "target": { "deviceRef": "device:web", "surface": "web" }
        }
    """.trimIndent()

    @Test
    fun minimalRequestParses() {
        val request = PlanRequestJson.parseRequest(minimal)
        assertEquals("task-1", request.taskId)
        assertEquals(3L, request.stateVersion)
        // 계약 기본값 — 적지 않은 것과 적은 것이 같은 뜻이어야 한다
        assertEquals("low", request.taskRisk)
        assertEquals(setOf(Modality.VISUAL), request.proposal.allowedModalities)
        assertEquals(Density.STANDARD, request.proposal.preferredDensity)
    }

    @Test
    fun missingRequiredFieldThrows() {
        // **기본값으로 메우지 않는다.** `taskId` 없는 요청이 통과하면 계획이 엉뚱한
        // 작업에 붙고, 그것은 화면에서 정상으로 보인다
        val without = minimal.replace("\"taskId\": \"task-1\", ", "")
        assertFailsWith<PlanRequestJson.ParseException> { PlanRequestJson.parseRequest(without) }
    }

    @Test
    fun unknownVocabularyThrows() {
        // 계약에 없는 낱말을 기본값으로 떨어뜨리면 **보내는 쪽의 오타가
        // "기본 밀도로 잘 돌았다"가 된다**
        val typo = minimal.replace("\"confidence\": 0.9", "\"confidence\": 0.9, \"preferredDensity\": \"detailed\"")
        assertFailsWith<PlanRequestJson.ParseException> { PlanRequestJson.parseRequest(typo) }
    }

    @Test
    fun emptyAllowedModalitiesIsNotSilentlyVisual() {
        // 키가 없는 것(기본값 = 시각)과 빈 배열은 **다른 뜻**이다.
        // 빈 배열은 "어떤 수단도 허용하지 않는다"이고, 시각으로 메우면 그 뜻이 사라진다
        val empty = minimal.replace(
            "\"confidence\": 0.9",
            "\"confidence\": 0.9, \"allowedModalities\": []",
        )
        assertTrue(PlanRequestJson.parseRequest(empty).proposal.allowedModalities.isEmpty())
    }

    @Test
    fun unknownKeysAreIgnored() {
        // 보내는 쪽이 필드를 더해도 이쪽이 멈추지 않아야 한다
        val extra = minimal.replace("\"taskId\": \"task-1\",", "\"taskId\": \"task-1\", \"whatIsThis\": 1,")
        assertEquals("task-1", PlanRequestJson.parseRequest(extra).taskId)
    }

    @Test
    fun nestedFactValueBecomesNull() {
        // 규칙은 스칼라 하나와 견준다 — 객체를 넣으면 **맞을 수가 없고**,
        // 조용히 무시되는 것보다 값이 없는 편이 낫다
        val nested = minimal.replace(
            "\"target\":",
            "\"facts\": [{ \"factId\": \"f1\", \"kind\": \"mobility\", " +
                "\"value\": { \"deep\": 1 }, \"confidence\": 0.9 }], \"target\":",
        )
        assertNull(PlanRequestJson.parseRequest(nested).facts[0].value)
    }

    @Test
    fun scalarFactValuesSurvive() {
        val scalars = minimal.replace(
            "\"target\":",
            "\"facts\": [{ \"factId\": \"f1\", \"kind\": \"mobility\", " +
                "\"value\": \"walking\", \"confidence\": 0.9 }], \"target\":",
        )
        assertEquals("walking", PlanRequestJson.parseRequest(scalars).facts[0].value)
    }
}
