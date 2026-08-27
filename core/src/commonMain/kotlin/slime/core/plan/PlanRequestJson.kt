package slime.core.plan

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import slime.core.continuity.DraftPolicy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * JSON → [PlanRequest] (`ADR-1` 안 A).
 *
 * **[PlanJson]은 나가는 쪽만 있었다.** Hub가 Kotlin이던 동안에는 요청을 코드로
 * 조립했으므로 들어오는 쪽이 필요 없었다. **society가 Hub가 되면서 그 자리가 생긴다** —
 * society는 Node이고, `PlanRequest`는 `Map<String, Any?>`를 품고 있어
 * **`@JsExport`로 내보낼 수 없다.** 그래서 경계를 **JSON 하나**로 좁힌다.
 *
 * **`PolicyJson`과 같은 수동 파서다.** `@Serializable`을 쓰려면 컴파일러 플러그인이
 * 필요한데, `core`는 *"JsonElement 트리 파싱만 사용 — 컴파일러 플러그인 불필요"*로
 * 서 있고 그 판단이 JS·Native 지원을 떠받친다.
 *
 * **모르는 키는 무시한다.** 보내는 쪽이 필드를 더해도 이쪽이 멈추지 않아야 한다 —
 * 대신 **필수 필드가 없으면 던진다.** 기본값으로 메우면 계획이 조용히 달라진다.
 */
object PlanRequestJson {

    class ParseException(message: String) : Exception(message)

    private val json = Json { ignoreUnknownKeys = true }

    /** `contracts/ui-intent-proposal.schema.json`의 `specVersion` 접두 */
    private const val SPEC_PREFIX = "slime.ui-intent/1."

    fun parseRequest(text: String): PlanRequest {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }
            .getOrElse { throw ParseException("JSON 객체가 아니다") }
        return parseRequest(root)
    }

    fun parseRequest(obj: JsonObject): PlanRequest = PlanRequest(
        taskId = obj.str("taskId"),
        stateVersion = obj.long("stateVersion"),
        taskRisk = obj.strOr("taskRisk", "low"),
        activeNode = obj.strOrNull("activeNode"),
        // **`labels`는 제안 밖에 있다.** 계약(`ui-intent-proposal`)의
        // `semanticComponents[]`는 `additionalProperties: false`라 **사람이 읽을 말이
        // 들어갈 칸이 없고**, 그것은 **Hub가 붙이는 값**이다 — `AgentFusion`이
        // `sourceAgent`를 채우는 것과 같은 자리다.
        // **제출된 것과 Hub가 붙인 것을 섞지 않는다.**
        //
        // ```json
        // "labels": { "party.transition": {
        //     "name": "파티 진행", "summary": "모집 중 · 역할 1자리 비어 있음",
        //     "actions": { "Recruiting": "모집 시작" } } }
        // ```
        //
        // **곁길을 하나로 둔다.** 이름과 요약과 행동 이름이 각각 다른 길로 오면
        // *"사람이 읽을 말이 세 군데서 온다"*가 된다
        proposal = parseProposal(obj.obj("proposal"), obj.objOrNull("labels")),
        target = parseDevice(obj.obj("target")),
        facts = obj.arrayOrEmpty("facts").map { parseFact(it.asObject("facts[]")) },
        attribution = obj.objOrNull("attribution")?.mapValues { (key, value) ->
            parseAttribution(value.asObject("attribution.$key"))
        } ?: emptyMap(),
        userSettings = obj.objOrNull("userSettings")?.mapValues { (_, value) -> scalar(value) }
            ?: emptyMap(),
        emergencyActive = obj.boolOr("emergencyActive", false),
        trigger = obj.str("trigger"),
        snapshotRef = obj.str("snapshotRef"),
    )

    /**
     * **계약 형식을 받는다** — `contracts/ui-intent-proposal.schema.json`.
     *
     * **`IntentProposal`(Kotlin)과 모양이 다르다.** 계약은 에이전트가 제출하는 형식이고
     * Kotlin 타입은 Hub 내부 표현이다 — `agent`가 객체이고, 조각이 `semanticComponents`이며,
     * 표현 선호와 제약이 각각 하나로 묶여 있다. **받는 쪽이 계약을 따르는 것이 맞다.**
     *
     * **계약에 없는 것은 여기서 오지 않는다.** `label`·`summary`·`details`·`sourceAgent`는
     * Kotlin 타입에 있지만 계약(`additionalProperties: false`)에는 없다 —
     * **Hub가 채우는 자리**이지 제출자가 보내는 값이 아니다.
     */
    private fun parseProposal(obj: JsonObject, labels: JsonObject?): IntentProposal {
        // **`specVersion`을 본다.** 계약의 필수 필드이고, 형식이 바뀌면 여기서 걸려야
        // 한다 — 안 보면 다음 판이 조용히 섞인다
        val version = obj.str("specVersion")
        if (!version.startsWith(SPEC_PREFIX)) {
            throw ParseException("모르는 제안 형식: " + version)
        }

        val agent = obj.obj("agent")
        val presentation = obj.objOrNull("preferredPresentation")
        val constraints = obj.objOrNull("constraints")

        return IntentProposal(
            proposalId = obj.str("proposalId"),
            taskId = obj.str("taskId"),
            agentId = agent.str("id"),
            trustTier = agent.str("trustTier"),
            components = obj.arrayOrEmpty("semanticComponents")
                .map { parseComponent(it.asObject("semanticComponents[]"), labels) },
            preferredDensity = presentation?.strOrNull("density")?.let { density(it) }
                ?: Density.STANDARD,
            // **비어 있으면 시각으로 떨어뜨리지 않는다.** 키가 없는 것(기본값)과 빈 배열을
            // 가른다 — 빈 배열은 "어떤 수단도 허용하지 않는다"이고 계획이 서지 않는 뜻이다
            allowedModalities = presentation?.get("modalities")?.let { element ->
                element.asArray("modalities").map { modality(it.string("modalities[]")) }.toSet()
            } ?: setOf(Modality.VISUAL),
            mustShow = constraints?.stringsOrEmpty("mustShow") ?: emptyList(),
            mustNotExpose = constraints?.stringsOrEmpty("mustNotExpose") ?: emptyList(),
            requiresConfirmation = constraints?.boolOr("requiresConfirmation", false) ?: false,
            confidence = obj.double("confidence"),
            expiresAt = obj.str("expiresAt"),
        )
    }

    /**
     * 계약의 `semanticComponents[]`.
     *
     * **`risk`·`privacy`가 필수다** — 계약이 그렇게 적고 있고, 기본값으로 메우면
     * **위험도를 말하지 않은 조각이 "낮음"으로 들어간다.**
     */
    private fun parseComponent(obj: JsonObject, labels: JsonObject?): ProposalComponent {
        val role = obj.str("role")
        // **`role`로 찾는다.** 제안 안에 사람이 읽을 말을 넣을 자리가 없으므로
        // 바깥에서 짝짓는다. 없으면 아무것도 안 붙고, 그때 화면은 **`role`을 제목으로,
        // 행동 ID를 버튼 이름으로 그대로 보인다**
        val mine = labels?.get(role) as? JsonObject
        return ProposalComponent(
            role = role,
            contentRef = obj.str("contentRef"),
            actions = obj.stringsOrEmpty("actions"),
            risk = obj.str("risk"),
            privacy = obj.str("privacy"),
            // **작성 영역 선언.** 없으면 `null`이고 그러면 읽는 자리다.
            // `from`이 모르는 낱말도 `null`로 떨어뜨린다 — 지어낸 정책으로 작성
            // 영역을 열면 **보관 여부를 아무도 말하지 않은 입력칸**이 생긴다
            compose = DraftPolicy.from(obj.strOrNull("compose")),
            byHost = obj["byHost"]?.let { (it as? JsonPrimitive)?.booleanOrNull } ?: false,
            // **주소가 없으면 선언이 없는 것으로 본다.** 반쪽 선언을 «들일 수 있다»로
            // 읽으면 프레임이 빈 화면을 띄우고, 그 빈칸이 무엇인지 아무도 말하지 않는다
            // **`src`와 `alt`가 둘 다 있어야 한다.** `alt` 없는 그림은 화면 읽기에
            // 아무것도 남기지 않고, 그것은 «보인다»가 아니라 «보이는 사람에게만
            // 보인다»는 뜻이다
            image = (obj["image"] as? JsonObject)?.let { i ->
                val src = i.strOrNull("src") ?: return@let null
                val alt = i.strOrNull("alt") ?: return@let null
                ImageSurface(src = src, alt = alt)
            },
            embed = (obj["embed"] as? JsonObject)?.let { e ->
                val url = e.strOrNull("url") ?: return@let null
                EmbedSurface(
                    url = url,
                    height = (e["height"] as? JsonPrimitive)?.intOrNull,
                )
            },
            label = mine?.strOrNull("name"),
            // **한 줄 요약은 어느 밀도에서든 보인다**(`ProposalComponent.summary`) —
            // 그래서 조각이 **무엇을 말하는지**가 워치에서도 남는다
            summary = mine?.strOrNull("summary"),
            actionLabels = (mine?.get("actions") as? JsonObject)
                ?.mapValues { (key, value) -> value.string("labels.$role.actions.$key") }
                ?: emptyMap(),
        )
    }

    /**
     * `contracts/common.schema.json#/$defs/surface`의 낱말.
     *
     * **[DeviceView.surface]가 `String`이라 여기가 유일한 방어선이다.** 플래너는
     * 이 값으로 **행동 개수를 자른다**(워치 1·글래스 0) — 모르는 낱말이 오면
     * `else` 가지로 떨어져 **«3개까지»가 되고, 화면은 멀쩡해 보인다.**
     */
    private val SURFACES = setOf(
        "watch", "foldable", "glasses", "phone", "web", "publicDisplay", "drivingHUD",
    )

    private fun parseDevice(obj: JsonObject): DeviceView {
        val surface = obj.str("surface")
        // `density`·`modality`와 같은 규칙이다 — **계약에 없는 낱말을 기본값으로
        // 떨어뜨리지 않는다.** 종전에는 `surface`만 이 검사를 안 받고 있었다
        if (surface !in SURFACES) throw ParseException("모르는 surface: $surface")
        return DeviceView(deviceRef = obj.str("deviceRef"), surface = surface)
    }

    private fun parseFact(obj: JsonObject): ContextFactView = ContextFactView(
        factId = obj.str("factId"),
        kind = obj.str("kind"),
        // **`value`는 무엇이든 올 수 있다**(`Any?`). 규칙이 문자열로 비교하므로
        // 스칼라만 받는다 — 객체·배열을 넣으면 규칙이 절대 맞지 않고 조용히 무시된다
        value = obj["value"]?.let { scalar(it) },
        confidence = obj.double("confidence"),
        sources = obj.stringsOrEmpty("sources"),
        sensitivity = obj.strOr("sensitivity", "environmental"),
    )

    private fun parseAttribution(obj: JsonObject): AgentAttribution = AgentAttribution(
        tier = obj.obj("tier").let {
            AgentTier(
                value = it.str("value"),
                label = it.str("label"),
                evaluatedAt = it.str("evaluatedAt"),
            )
        },
        bearingParty = obj.obj("bearingParty").let {
            BearingParty(partyId = it.str("partyId"), label = it.str("label"))
        },
    )

    // ── 어휘 ────────────────────────────────────────────────────────────
    //
    // **지어내지 않는다.** 계약(`common.schema.json`)에 없는 낱말이 오면 던진다 —
    // 기본값으로 떨어뜨리면 보내는 쪽의 오타가 *"기본 밀도로 잘 돌았다"*가 된다.

    private fun density(wire: String): Density =
        Density.entries.firstOrNull { it.wire == wire }
            ?: throw ParseException("모르는 density: $wire")

    private fun modality(wire: String): Modality =
        Modality.entries.firstOrNull { it.wire == wire }
            ?: throw ParseException("모르는 modality: $wire")

    // ── 꺼내기 ──────────────────────────────────────────────────────────

    private fun JsonObject.str(key: String): String =
        strOrNull(key) ?: throw ParseException("필수 필드 누락: $key")

    private fun JsonObject.strOrNull(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.strOr(key: String, fallback: String): String = strOrNull(key) ?: fallback

    private fun JsonObject.double(key: String): Double =
        doubleOrNull(key) ?: throw ParseException("필수 필드 누락(수): $key")

    private fun JsonObject.doubleOrNull(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.long(key: String): Long =
        (this[key] as? JsonPrimitive)?.longOrNull ?: throw ParseException("필수 필드 누락(정수): $key")

    private fun JsonObject.boolOr(key: String, fallback: Boolean): Boolean =
        (this[key] as? JsonPrimitive)?.booleanOrNull ?: fallback

    private fun JsonObject.obj(key: String): JsonObject =
        objOrNull(key) ?: throw ParseException("필수 필드 누락(객체): $key")

    private fun JsonObject.objOrNull(key: String): JsonObject? = this[key] as? JsonObject

    private fun JsonObject.arrayOrEmpty(key: String): List<JsonElement> =
        (this[key] as? JsonArray)?.toList() ?: emptyList()

    private fun JsonObject.stringsOrEmpty(key: String): List<String> =
        arrayOrEmpty(key).map { it.string(key) }

    private fun JsonElement.asObject(where: String): JsonObject =
        this as? JsonObject ?: throw ParseException("$where 는 객체여야 한다")

    private fun JsonElement.asArray(where: String): List<JsonElement> =
        (this as? JsonArray)?.toList() ?: throw ParseException("$where 는 배열이어야 한다")

    private fun JsonElement.string(where: String): String =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw ParseException("$where 는 문자열이어야 한다")

    /**
     * 규칙이 비교할 수 있는 값만 남긴다.
     *
     * **객체·배열은 `null`이 된다.** 규칙(`ContextRule.value`)이 문자열 하나와
     * 견주므로, 중첩 구조를 넣어도 **맞을 수가 없다.** 조용히 무시되는 것보다
     * 애초에 값이 없는 편이 낫다 — `confidence`가 있어도 규칙이 안 걸린다.
     */
    private fun scalar(element: JsonElement): Any? = when (element) {
        is JsonNull -> null
        is JsonPrimitive ->
            if (element.isString) element.content
            else element.booleanOrNull ?: element.longOrNull ?: element.doubleOrNull
        else -> null
    }
}
