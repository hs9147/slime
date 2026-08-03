package slime.core.policy

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.security.MessageDigest

/**
 * 정책 컴파일러 (아키텍처 §5.1).
 *
 * 사람이 작성하는 YAML 소스를 검증하고 정규화된 규칙 테이블로 컴파일한다.
 * 평가기(PolicyEngine)는 YAML을 알지 못한다 — 런타임 정책 주입 경로를 없애기
 * 위해 배포되는 것은 컴파일된 테이블뿐이다.
 *
 * 소스 형식:
 * ```yaml
 * gateVersion: pol-2026-08-01
 * rules:
 *   - id: acc.layout-stability
 *     tier: accessibility
 *     when:
 *       userSetting.layoutStabilityLock: true
 *       fact.mobility.confidence: ">= 0.8"   # 선택: ">= n" / "<= n"
 *     deny: [reposition, densityChange]      # 효과는 deny/requireConfirmation/allow
 *     allow: [contentUpdate]                 # 한 규칙에 여러 효과 가능 (대상은 서로소)
 *     explanation: "레이아웃 고정 설정이 켜져 있습니다"
 * ```
 *
 * 컴파일 규칙:
 * - 여러 효과를 가진 소스 규칙은 효과별 규칙으로 분리된다 (id에 #deny 등 접미사).
 * - 소스 선언 순서가 보존된다 — 같은 tier 안의 우선순위가 된다.
 * - digest는 정규화된 테이블의 SHA-256. 배포 시 서명 대상이 된다.
 */
object PolicyCompiler {

    data class CompiledPolicy(val table: RuleTable, val digest: String) {
        fun toJson(): String = buildString {
            append("{\"gateVersion\":").append(quote(table.gateVersion))
            append(",\"digest\":").append(quote(digest))
            append(",\"rules\":[")
            table.rules.forEachIndexed { i, rule ->
                if (i > 0) append(",")
                append(ruleJson(rule))
            }
            append("]}")
        }
    }

    class PolicyCompileException(val errors: List<String>) :
        Exception("policy compile failed:\n" + errors.joinToString("\n") { "  - $it" })

    private val allowedPathPrefixes = listOf("surface", "risk", "emergencyActive", "userSetting.", "fact.")
    private val effectKeys = mapOf(
        "deny" to Verdict.DENY,
        "requireConfirmation" to Verdict.REQUIRE_CONFIRMATION,
        "allow" to Verdict.ALLOW,
    )

    fun compile(yamlText: String): CompiledPolicy {
        val errors = mutableListOf<String>()
        val root = Yaml(SafeConstructor(LoaderOptions())).load<Any?>(yamlText)
        val doc = root as? Map<*, *>
            ?: throw PolicyCompileException(listOf("최상위는 매핑이어야 합니다"))

        val gateVersion = doc["gateVersion"] as? String
            ?: throw PolicyCompileException(listOf("gateVersion(문자열)이 필요합니다"))
        val sourceRules = doc["rules"] as? List<*>
            ?: throw PolicyCompileException(listOf("rules(목록)가 필요합니다"))

        val compiled = mutableListOf<Rule>()
        val seenIds = mutableSetOf<String>()

        sourceRules.forEachIndexed { index, raw ->
            val rule = raw as? Map<*, *>
            if (rule == null) {
                errors += "rules[$index]: 매핑이 아닙니다"
                return@forEachIndexed
            }
            val id = rule["id"] as? String ?: run {
                errors += "rules[$index]: id가 필요합니다"
                return@forEachIndexed
            }
            if (!seenIds.add(id)) errors += "$id: 중복된 id"

            // tier가 잘못돼도 나머지 검증을 계속해 오류를 한 번에 모아 보고한다
            val tier = parseTier(rule["tier"], id, errors)
            val conditions = parseConditions(rule["when"], id, errors)
            val explanation = rule["explanation"] as? String
            if (explanation.isNullOrBlank()) errors += "$id: explanation이 필요합니다 (모든 판정은 설명 가능해야 한다)"

            val effects = effectKeys.keys.filter { rule.containsKey(it) }
            if (effects.isEmpty()) {
                errors += "$id: deny/requireConfirmation/allow 중 최소 하나가 필요합니다"
                return@forEachIndexed
            }

            val adaptationsByEffect = effects.associateWith { key ->
                val list = (rule[key] as? List<*>)?.filterIsInstance<String>() ?: emptyList()
                if (list.isEmpty()) errors += "$id.$key: adaptation 목록이 비어 있습니다"
                list
            }
            checkDisjoint(id, adaptationsByEffect, errors)

            val unknownKeys = rule.keys.map { it.toString() } -
                setOf("id", "tier", "when", "explanation") - effectKeys.keys
            unknownKeys.forEach { errors += "$id: 알 수 없는 키 '$it'" }

            if (tier == null) return@forEachIndexed

            for (effectKey in effects) {
                val compiledId = if (effects.size == 1) id else "$id#$effectKey"
                compiled += Rule(
                    id = compiledId,
                    tier = tier,
                    conditions = conditions,
                    effect = effectKeys.getValue(effectKey),
                    adaptations = adaptationsByEffect.getValue(effectKey).toSet(),
                    explanation = explanation ?: "",
                )
            }
        }

        if (errors.isNotEmpty()) throw PolicyCompileException(errors)

        val table = RuleTable(gateVersion, compiled)
        return CompiledPolicy(table, digest(table))
    }

    private fun parseTier(raw: Any?, id: String, errors: MutableList<String>): Tier? {
        val name = raw as? String ?: run {
            errors += "$id: tier가 필요합니다"
            return null
        }
        val enumName = name.replace(Regex("([a-z])([A-Z])"), "$1_$2").uppercase()
        return Tier.entries.firstOrNull { it.name == enumName } ?: run {
            errors += "$id: 알 수 없는 tier '$name' (허용: ${Tier.entries.joinToString { camel(it) }})"
            null
        }
    }

    private fun parseConditions(
        raw: Any?,
        id: String,
        errors: MutableList<String>,
    ): Map<String, Condition> {
        val map = when (raw) {
            null -> return emptyMap()
            is Map<*, *> -> raw
            else -> {
                errors += "$id.when: 매핑이어야 합니다"
                return emptyMap()
            }
        }
        val result = linkedMapOf<String, Condition>()
        for ((k, v) in map) {
            val path = k.toString()
            if (allowedPathPrefixes.none { path == it.removeSuffix(".") || path.startsWith(it) }) {
                errors += "$id.when: 지원하지 않는 경로 '$path'"
                continue
            }
            if (path.startsWith("fact.")) {
                val parts = path.split(".")
                if (parts.size != 3 || parts[2] !in setOf("value", "confidence")) {
                    errors += "$id.when: fact 경로는 fact.<kind>.value 또는 fact.<kind>.confidence 형식이어야 합니다: '$path'"
                    continue
                }
            }
            result[path] = when {
                v is String && v.trim().startsWith(">=") ->
                    parseNumeric(v, id, path, errors) { Condition.Gte(it) } ?: continue
                v is String && v.trim().startsWith("<=") ->
                    parseNumeric(v, id, path, errors) { Condition.Lte(it) } ?: continue
                v is String || v is Boolean || v is Number -> Condition.Eq(v)
                else -> {
                    errors += "$id.when.$path: 지원하지 않는 값 '$v'"
                    continue
                }
            }
        }
        return result
    }

    private fun parseNumeric(
        raw: String,
        id: String,
        path: String,
        errors: MutableList<String>,
        build: (Double) -> Condition,
    ): Condition? {
        val num = raw.trim().drop(2).trim().toDoubleOrNull()
        if (num == null) {
            errors += "$id.when.$path: 숫자 비교식이 아닙니다 '$raw'"
            return null
        }
        return build(num)
    }

    private fun checkDisjoint(
        id: String,
        byEffect: Map<String, List<String>>,
        errors: MutableList<String>,
    ) {
        val seen = mutableMapOf<String, String>()
        for ((effect, adaptations) in byEffect) {
            for (a in adaptations) {
                val prev = seen.put(a, effect)
                if (prev != null) errors += "$id: adaptation '$a'가 $prev 와 $effect 에 중복 지정"
            }
        }
    }

    private fun digest(table: RuleTable): String {
        val canonical = buildString {
            append(table.gateVersion)
            table.rules.forEach { r ->
                append('|').append(r.id).append(';').append(r.tier.name).append(';')
                    .append(r.effect.name).append(';')
                    .append(r.adaptations.sorted().joinToString(","))
                    .append(';')
                r.conditions.entries.sortedBy { it.key }.forEach { (k, c) ->
                    append(k).append('=').append(c).append(',')
                }
                append(';').append(r.explanation)
            }
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun ruleJson(rule: Rule): String = buildString {
        append("{\"id\":").append(quote(rule.id))
        append(",\"tier\":").append(quote(camel(rule.tier)))
        append(",\"when\":{")
        rule.conditions.entries.forEachIndexed { i, (path, cond) ->
            if (i > 0) append(",")
            append(quote(path)).append(":").append(
                when (cond) {
                    is Condition.Eq -> scalarJson(cond.value)
                    is Condition.Gte -> "{\"gte\":${cond.value}}"
                    is Condition.Lte -> "{\"lte\":${cond.value}}"
                }
            )
        }
        append("},")
        val effectKey = effectKeys.entries.first { it.value == rule.effect }.key
        append(quote(effectKey)).append(":[")
        append(rule.adaptations.sorted().joinToString(",") { quote(it) })
        append("],\"explanation\":").append(quote(rule.explanation))
        append("}")
    }

    private fun scalarJson(v: Any?): String = when (v) {
        null -> "null"
        is Boolean, is Number -> v.toString()
        else -> quote(v.toString())
    }

    private fun quote(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun camel(tier: Tier): String =
        tier.name.lowercase().split("_")
            .mapIndexed { i, part -> if (i == 0) part else part.replaceFirstChar { it.uppercase() } }
            .joinToString("")
}
