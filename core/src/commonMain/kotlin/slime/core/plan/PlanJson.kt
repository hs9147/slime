package slime.core.plan

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import slime.core.policy.Verdict

/** UiPlan → contracts/ui-plan.schema.json 형식 직렬화. */
object PlanJson {

    /** contracts/ui-distribution.schema.json 형식. 계획 본문이 아니라 배치 사실만 담는다. */
    fun toJson(distribution: Distribution): JsonObject = buildJsonObject {
        put("specVersion", "slime.ui-distribution/1.0")
        put("taskId", distribution.taskId)
        put("stateVersion", distribution.stateVersion)
        put("assignments", buildJsonArray {
            distribution.assignments.forEach { assignment ->
                add(buildJsonObject {
                    put("device", assignment.device.deviceRef)
                    put("surface", assignment.device.surface)
                    put("role", assignment.role.wire)
                    when (val outcome = assignment.outcome) {
                        is PlanOutcome.Planned -> put("planId", outcome.plan.planId)
                        is PlanOutcome.Blocked -> put("blocked", true)
                    }
                })
            }
        })
    }

    fun toJson(plan: UiPlan): JsonObject = buildJsonObject {
        put("specVersion", "slime.ui-plan/1.0")
        put("planId", plan.planId)
        put("taskId", plan.taskId)
        put("basedOn", buildJsonObject {
            put("stateVersion", plan.stateVersion)
            put("contextFacts", buildJsonArray {
                plan.contextFactIds.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
            })
        })
        put("target", plan.target)
        put("modality", plan.modality.wire)
        put("components", buildJsonArray {
            plan.components.forEach { c ->
                add(buildJsonObject {
                    put("componentId", c.componentId)
                    put("pattern", c.pattern)
                    c.density?.let { put("density", it.wire) }
                    c.implementation?.let { put("implementation", it) }
                    c.draft?.let { put("draft", it.wire) }
                    c.image?.let {
                        put("image", buildJsonObject {
                            put("src", it.src)
                            put("alt", it.alt)
                        })
                    }
                    c.embed?.let {
                        put("embed", buildJsonObject {
                            put("url", it.url)
                            it.height?.let { h -> put("height", h) }
                        })
                    }
                    c.actionId?.let { put("actionId", it) }
                    c.targetSize?.let { put("targetSize", it.wire) }
                    c.risk?.let { put("risk", it) }
                    c.sourceAgent?.let { put("sourceAgent", it) }
                    c.agentTier?.let { t ->
                        put("agentTier", buildJsonObject {
                            put("value", t.value)
                            put("label", t.label)
                            put("evaluatedAt", t.evaluatedAt)
                        })
                    }
                    c.bearingParty?.let { p ->
                        put("bearingParty", buildJsonObject {
                            put("partyId", p.partyId)
                            put("label", p.label)
                        })
                    }
                    if (c.factual) put("factual", true)
                    if (c.text.isNotEmpty()) {
                        put("text", buildJsonArray {
                            c.text.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                        })
                    }
                    c.confidence?.let { put("confidence", it) }
                    c.accessibility?.let { a ->
                        put("accessibility", buildJsonObject {
                            put("name", a.name)
                            a.description?.let { put("description", it) }
                        })
                    }
                })
            }
        })
        put("adaptation", buildJsonObject {
            put("trigger", plan.trigger)
            put("explanation", plan.explanation)
            put("revertToken", plan.revertToken)
            put("minHoldMs", plan.minHoldMs)
        })
        if (plan.sensing.isNotEmpty()) {
            put("sensing", buildJsonArray {
                plan.sensing.forEach { s ->
                    add(buildJsonObject {
                        put("kind", s.kind)
                        put("sensitivity", s.sensitivity)
                        put("sources", buildJsonArray {
                            s.sources.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
                        })
                    })
                }
            })
        }
        put("policyDecision", buildJsonObject {
            put("gateVersion", plan.gateVersion)
            put("verdict", when (plan.verdict) {
                Verdict.ALLOW -> "allow"
                Verdict.REQUIRE_CONFIRMATION -> "requireConfirmation"
                Verdict.DENY -> error("deny된 Plan은 직렬화 대상이 아니다")
            })
            plan.confirmVia?.let { put("confirmVia", it.wire) }
            put("auditRef", plan.auditRef)
        })
    }
}
