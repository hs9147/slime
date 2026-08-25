package slime.core.plan

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 렌더러 측 최후 방어선 (아키텍처 P3·P5의 이중 방어).
 *
 * 모든 디바이스 렌더러(웹·워치·폴더블·iOS)는 수신한 UIPlan을 렌더링하기 전에
 * 이 검증을 통과시켜야 한다. Hub가 오작동하거나 채널이 오염되어도, 정책 판정과
 * 복귀 토큰이 없는 계획은 디바이스에서 거부된다.
 */
object PlanGuard {

    /** 1차 컴포넌트 라이브러리 — 이 밖의 패턴은 렌더링을 거부한다 (악성 UI 인젝션 방어). */
    val KNOWN_PATTERNS: Set<String> = setOf(
        "SemanticAction", "GlanceCapsule", "ProgressiveReveal", "PrivacyVeil",
        "DeviceHandoff", "SplitAttentionGuard", "ConfidenceBadge", "ExplainUndoChip",
        "DegradedModeShell", "List", "Detail", "StepFlow",
    )

    private val SPEC_VERSION = Regex("^slime\\.ui-plan/1\\.[0-9]+$")

    sealed class Result {
        /** verdict는 allow 또는 requireConfirmation — deny는 여기 도달할 수 없다. */
        data class Accepted(val verdict: String, val plan: JsonObject) : Result()
        data class Rejected(val reasons: List<String>) : Result()
    }

    fun validate(plan: JsonObject, expectedDevice: String? = null): Result {
        val reasons = mutableListOf<String>()

        val spec = plan.str("specVersion")
        if (spec == null || !SPEC_VERSION.matches(spec)) {
            reasons += "specVersion이 slime.ui-plan/1.x가 아님: $spec"
        }

        val decision = plan["policyDecision"] as? JsonObject
        val verdict = decision?.str("verdict")
        when {
            decision == null -> reasons += "policyDecision 없음 — 게이트를 거치지 않은 계획"
            verdict !in setOf("allow", "requireConfirmation") ->
                reasons += "허용되지 않는 verdict: $verdict"
            decision.str("gateVersion").isNullOrEmpty() -> reasons += "gateVersion 없음"
        }

        reasons += confirmChannelReasons(plan, verdict)

        val adaptation = plan["adaptation"] as? JsonObject
        when {
            adaptation == null -> reasons += "adaptation 없음"
            adaptation.str("revertToken").isNullOrEmpty() ->
                reasons += "revertToken 없음 — 복귀 불가능한 자동 변경은 금지 (P5)"
            adaptation.str("explanation").isNullOrEmpty() ->
                reasons += "explanation 없음 — 이유 없는 자동 변경은 금지"
        }

        val components = runCatching { plan["components"]?.jsonArray }.getOrNull()
        if (components.isNullOrEmpty()) {
            reasons += "components 비어 있음"
        } else {
            components.forEachIndexed { i, el ->
                val component = runCatching { el.jsonObject }.getOrNull()
                val pattern = component?.str("pattern")
                if (pattern !in KNOWN_PATTERNS) {
                    reasons += "components[$i]: 허용 목록 밖의 패턴 '$pattern'"
                }
                // 행동은 이름이 없으면 보조 기술로 조작할 수 없다 (HIG §10)
                if (pattern == "SemanticAction") {
                    val name = (component?.get("accessibility") as? JsonObject)?.str("name")
                    if (name.isNullOrEmpty()) {
                        reasons += "components[$i]: SemanticAction에 accessibility.name 없음"
                    }
                }
                // 신뢰도 없는 추정 배지는 "추정"이라는 말만 남기고 정보를 주지 않는다
                if (pattern == "ConfidenceBadge" && component?.get("confidence") == null) {
                    reasons += "components[$i]: ConfidenceBadge에 confidence 없음"
                }
                // 에이전트가 낸 내용에는 신뢰 표기가 따라와야 한다.
                // 이 요구는 조용히 실패하는 종류다 — 표기가 빠져도 화면은 멀쩡해 보인다.
                // 확정 사실(factual)로 선언한 것은 면제한다: 시스템 공지에 신뢰도를 붙이면
                // 오히려 사실을 추정처럼 보이게 만든다.
                val agentSourced = component?.str("sourceAgent")?.isNotEmpty() == true
                val factual = (component?.get("factual") as? JsonPrimitive)?.content == "true"
                if (agentSourced && !factual && component?.get("confidence") == null) {
                    reasons += "components[$i]: 에이전트가 낸 내용에 신뢰 표기 없음 " +
                        "(확정 사실이면 factual로 선언할 것)"
                }
                // 공인 등급은 확정 사실에도 붙는다. factual이 면제하는 것은 신뢰도이고,
                // "이 말을 한 것이 공인된 에이전트인가"는 추정이든 사실이든 같은 물음이다.
                if (agentSourced) {
                    reasons += tierReasons(i, component?.get("agentTier") as? JsonObject)
                    reasons += bearingPartyReasons(i, component?.get("bearingParty") as? JsonObject)
                }
                // 작성 영역은 미전송 입력의 운명을 밝혀야 한다. 밝히지 않으면 렌더러가
                // 짐작하게 되고, 짐작이 틀리면 사용자는 없는 안전을 믿고 글을 쓴다.
                if (component?.str("implementation") == "composeField" &&
                    component.str("draft") !in setOf("persisted", "notPersisted")
                ) {
                    reasons += "components[$i]: 작성 영역에 draft 정책 없음 " +
                        "(미전송 입력을 보관하는지 밝힐 것)"
                }
                val textCount = runCatching { (component?.get("text") as? JsonArray)?.size }
                    .getOrNull() ?: 0
                // 내용을 그대로 실어 보내면 화면에서 가려도 기기에 도착한 것이다
                if (pattern == "PrivacyVeil" && textCount > 0) {
                    reasons += "components[$i]: PrivacyVeil이 내용을 싣고 있음 — 가림이 아니다"
                }
                // 펼칠 것이 없는 공개 컴포넌트는 빈 서랍이다
                if (pattern == "ProgressiveReveal" && textCount == 0) {
                    reasons += "components[$i]: ProgressiveReveal에 펼칠 text 없음"
                }
            }
        }

        // 수단을 바꿔도 시각 표현은 남겨야 한다 — 하나의 감각만 강요하지 않는다 (HIG §10).
        val modality = plan.str("modality") ?: "visual"
        if (modality != "visual") {
            val hasVisualText = runCatching {
                plan["components"]?.jsonArray?.any { el ->
                    ((el.jsonObject["text"]) as? JsonArray)?.isNotEmpty() == true
                }
            }.getOrNull() ?: false
            if (!hasVisualText) {
                reasons += "modality=${modality}에 시각 표현이 없음 — 대체 수단이 아니라 유일 수단이 된다"
            }
        }

        // 센싱을 근거로 삼았다면 무엇을 썼는지 밝혀야 한다 (제안서 §프라이버시 원칙).
        // 밝히지 않은 계획은 사용자가 관찰 사실을 알 방법이 없으므로 거부한다.
        val usedFacts = runCatching {
            ((plan["basedOn"] as? JsonObject)?.get("contextFacts") as? JsonArray)?.size
        }.getOrNull() ?: 0
        val disclosed = runCatching { (plan["sensing"] as? JsonArray)?.size }.getOrNull() ?: 0
        if (usedFacts > 0 && disclosed == 0) {
            reasons += "센싱을 근거로 삼았으나 sensing 공개가 없음 — 관찰 사실을 숨긴 계획"
        }

        if (expectedDevice != null) {
            val target = plan.str("target")
            if (target != expectedDevice) {
                reasons += "다른 장치의 계획: target=$target, 이 장치=$expectedDevice (혼동 공격 방어)"
            }
        }

        return if (reasons.isEmpty()) Result.Accepted(verdict!!, plan)
        else Result.Rejected(reasons)
    }

    /**
     * 확인 채널 검사 (`nontouch-input.md` §2.1).
     *
     * **확인 수단이 실행 수단과 같으면 확인이 아니다.** 음성으로 오인식된 명령을 음성으로
     * 되읽어 주면 소음·억양·동음이의라는 **원인이 확인 단계에서도 그대로 작동한다** —
     * 두 번 물어 두 번 잘못 알아듣는 것은 한 번 잘못 아는 것보다 **나쁘다**. 사용자가
     * 확인했다는 기록이 남기 때문이다.
     *
     * **관문과 같은 층에서 본다.** 확인은 계획 하나에 하나 뜨므로 채널도 하나이고,
     * «실행 수단»은 조각들이 말한다 — 음성으로 부르는 조각이 **하나라도** 있으면
     * 그 계획의 확인은 음성일 수 없다.
     *
     * **여기가 렌더러 쪽 최후 방어선인 이유:** 계획을 내는 쪽이 실수해도 화면은 멀쩡해
     * 보인다 — 확인 배너가 뜨고 사용자는 확인을 받았다고 믿는다. **조용히 실패하는
     * 종류이므로 형태로 잡는다.**
     *
     * 관문이 없으면(`allow`) 아무것도 요구하지 않는다. 모든 계획에 확인 채널을 요구하면
     * 되읽을 것이 없는데도 값을 적게 되고, 그 값은 아무것도 뜻하지 않는다.
     */
    private fun confirmChannelReasons(plan: JsonObject, verdict: String?): List<String> {
        if (verdict != "requireConfirmation") return emptyList()
        val channel = (plan["policyDecision"] as? JsonObject)?.str("confirmVia")
        if (channel.isNullOrEmpty()) {
            return listOf(
                "확인이 필요한 계획에 확인 채널 없음 (policyDecision.confirmVia) — " +
                    "무엇으로 되읽는지 밝히지 않으면 렌더러가 짐작한다"
            )
        }
        if (channel !in Modality.WIRE_VALUES) {
            return listOf("계약 밖의 확인 채널 '$channel'")
        }
        val spokenAction = runCatching {
            plan["components"]?.jsonArray?.any { it.jsonObject.str("implementation") == "voiceCommand" }
        }.getOrNull() ?: false
        // 실행이 음성이면 되읽기도 음성일 수 없다 — 같은 원인으로 함께 무너진다.
        if (spokenAction && channel == "speech") {
            return listOf(
                "확인 수단이 실행 수단과 같음 (음성으로 부르고 음성으로 되읽음) — " +
                    "오인식의 원인이 확인 단계에서도 그대로 작동한다"
            )
        }
        return emptyList()
    }

    /**
     * 공인 등급 검사 (K-1).
     *
     * 계약의 말로 검사한다 — 값이 열거 안인지 본다. 열거를 고정해 두면 **모르는 값이
     * 화면에 그대로 새는 것**을 여기서 막는다.
     *
     * 표시 문자열도 함께 본다. 등급이 있는데 표시할 말이 없으면 화면은 등급을 못 보이고,
     * 그러면 계약이 요구한 것이 화면에서는 지켜지지 않은 것이 된다. 다만 **문자열의 내용은
     * 검사하지 않는다** — 사용자 언어의 정본은 society가 낸다 (V-4).
     *
     * 판정 시점도 함께 본다. 저장된 등급은 실제 등급이 아니므로(ANS 규격 §5.3), 시점
     * 없는 등급은 만료된 공인을 계속 공인으로 보이게 한다.
     */
    private fun tierReasons(i: Int, tier: JsonObject?): List<String> {
        if (tier == null) {
            return listOf("components[$i]: 에이전트가 낸 내용에 공인 등급 없음 (agentTier)")
        }
        val reasons = mutableListOf<String>()
        val value = tier.str("value")
        if (value !in AgentTier.VALUES) {
            reasons += "components[$i]: 계약 밖의 등급 값 '$value' " +
                "(${AgentTier.VALUES.joinToString("·")} 중 하나여야 함)"
        }
        if (tier.str("label").isNullOrEmpty()) {
            reasons += "components[$i]: 등급 표시 문자열 없음 — 렌더러가 만들지 않는다"
        }
        if (tier.str("evaluatedAt").isNullOrEmpty()) {
            reasons += "components[$i]: 등급 판정 시점 없음 — 만료된 공인이 공인으로 보인다"
        }
        return reasons
    }

    /** 부담 파티 검사 (G-8). 누가 비용을 지는지는 화면이 감추면 안 되는 사실이다. */
    private fun bearingPartyReasons(i: Int, party: JsonObject?): List<String> {
        if (party == null) {
            return listOf("components[$i]: 에이전트가 낸 내용에 부담 파티 없음 (bearingParty)")
        }
        val reasons = mutableListOf<String>()
        if (party.str("partyId").isNullOrEmpty()) reasons += "components[$i]: 부담 파티 id 없음"
        if (party.str("label").isNullOrEmpty()) {
            reasons += "components[$i]: 부담 파티 표시 문자열 없음 — 렌더러가 만들지 않는다"
        }
        return reasons
    }

    private fun JsonObject.str(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()
}
