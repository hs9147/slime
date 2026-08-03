package slime.core.policy

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 컴파일된 규칙 테이블·평가 입력의 JSON 파서.
 * Hub의 정책 컴파일러(YAML→테이블)와 골든 테스트가 공유한다.
 */
object PolicyJson {
    private val json = Json { ignoreUnknownKeys = false }

    fun parseTable(text: String): RuleTable = parseTable(json.parseToJsonElement(text))

    fun parseTable(el: JsonElement): RuleTable {
        val obj = el.jsonObject
        return RuleTable(
            gateVersion = obj.getValue("gateVersion").jsonPrimitive.content,
            rules = obj.getValue("rules").jsonArray.map { parseRule(it.jsonObject) },
        )
    }

    private fun parseRule(obj: JsonObject): Rule {
        val effects = listOf("deny", "requireConfirmation", "allow").filter { it in obj }
        require(effects.size == 1) {
            "rule ${obj["id"]}: exactly one of deny/requireConfirmation/allow required, got $effects"
        }
        val effectKey = effects.single()
        return Rule(
            id = obj.getValue("id").jsonPrimitive.content,
            tier = Tier.valueOf(camelToEnum(obj.getValue("tier").jsonPrimitive.content)),
            conditions = obj["when"]?.jsonObject.orEmpty()
                .mapValues { (_, v) -> parseCondition(v) },
            effect = when (effectKey) {
                "deny" -> Verdict.DENY
                "requireConfirmation" -> Verdict.REQUIRE_CONFIRMATION
                else -> Verdict.ALLOW
            },
            adaptations = obj.getValue(effectKey).jsonArray
                .map { it.jsonPrimitive.content }.toSet(),
            explanation = obj.getValue("explanation").jsonPrimitive.content,
        )
    }

    private fun parseCondition(el: JsonElement): Condition = when (el) {
        is JsonObject -> when {
            "gte" in el -> Condition.Gte(el.getValue("gte").jsonPrimitive.double())
            "lte" in el -> Condition.Lte(el.getValue("lte").jsonPrimitive.double())
            else -> error("unsupported condition object: $el")
        }
        else -> Condition.Eq(scalar(el))
    }

    fun parseInput(el: JsonElement): PolicyInput {
        val obj = el.jsonObject
        return PolicyInput(
            adaptations = obj.getValue("adaptations").jsonArray
                .map { it.jsonPrimitive.content },
            surface = obj["surface"]?.jsonPrimitive?.content,
            risk = obj["risk"]?.jsonPrimitive?.content,
            emergencyActive = obj["emergencyActive"]?.jsonPrimitive?.booleanOrNull ?: false,
            userSettings = obj["userSettings"]?.jsonObject.orEmpty()
                .mapValues { (_, v) -> scalar(v) },
            facts = obj["facts"]?.jsonObject.orEmpty().mapValues { (_, v) ->
                val f = v.jsonObject
                FactView(
                    value = scalar(f.getValue("value")),
                    confidence = f.getValue("confidence").jsonPrimitive.double(),
                )
            },
        )
    }

    private fun scalar(el: JsonElement): Any? {
        val p = el as? JsonPrimitive ?: error("scalar expected: $el")
        if (p is JsonNull) return null
        return p.booleanOrNull ?: p.doubleOrNull ?: p.content
    }

    private fun JsonPrimitive.double(): Double =
        doubleOrNull ?: error("number expected: $this")

    private fun JsonObject?.orEmpty(): Map<String, JsonElement> = this ?: emptyMap()

    /** "legalSafety" -> "LEGAL_SAFETY" */
    private fun camelToEnum(s: String): String =
        s.replace(Regex("([a-z])([A-Z])"), "$1_$2").uppercase()
}
