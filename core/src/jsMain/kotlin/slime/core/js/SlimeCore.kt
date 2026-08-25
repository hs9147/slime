@file:OptIn(ExperimentalJsExport::class)

package slime.core.js

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import slime.core.plan.PlanJson
import slime.core.plan.PlanOutcome
import slime.core.plan.PlanRequestJson
import slime.core.plan.VariantPlanner
import slime.core.policy.PolicyEngine
import slime.core.policy.PolicyJson

/**
 * society가 Node에서 부르는 표면 (`ADR-1` 안 A).
 *
 * **경계를 문자열 하나로 좁혔다.** `PlanRequest`는 `Map<String, Any?>`를 품고 있어
 * `@JsExport`로 내보낼 수 없고, 내보낼 수 있게 모양을 바꾸면 **Kotlin 쪽 타입이
 * JS의 사정으로 휘어진다.** JSON은 이미 이 저장소의 계약 형식이므로 새 개념이 아니다.
 *
 * **계획은 여기서 만들지 않는다.** 이 파일이 하는 일은 **파싱과 전달**뿐이고
 * 계산은 전부 `VariantPlanner`가 한다 — 그래야 **계획을 내는 곳이 하나로 남는다.**
 * society가 TypeScript로 다시 구현하지 않은 이유가 이것이다.
 *
 * @see docs/work-order.md
 */
@JsExport
object SlimeCore {

    /**
     * 계획 하나를 낸다.
     *
     * @param policyJson 컴파일된 정책 테이블. **`policy.yaml`이 아니다** — YAML 파서는
     *   `jvmMain`에만 있고 디바이스·JS는 **컴파일 결과만 받는다**(아키텍처 §5.1).
     * @param requestJson `PlanRequest` 형식
     * @return `contracts/ui-plan.schema.json` 형식. **막히면 계획 대신 사유가 온다** —
     *   아래 [planOrNull] 참조
     * @throws Throwable 파싱 실패. **삼키지 않는다** — 요청이 틀렸는데 계획이 나오면
     *   무엇이 틀렸는지 아무도 모른다
     */
    fun plan(policyJson: String, requestJson: String): String {
        val table = PolicyJson.parseTable(policyJson)
        val request = PlanRequestJson.parseRequest(requestJson)
        val planner = VariantPlanner(PolicyEngine())
        return when (val outcome = planner.plan(table, request)) {
            is PlanOutcome.Planned -> PlanJson.toJson(outcome.plan).toString()
            // **막힌 것을 계획처럼 돌려주지 않는다.** 부르는 쪽이 구분할 수 있어야 한다
            is PlanOutcome.Blocked -> blocked(outcome)
        }
    }

    /**
     * 정책이 막았을 때. 계획과 **모양이 달라야** 부르는 쪽이 가른다.
     *
     * **사유를 버리지 않는다.** `explanations`가 *"왜 화면이 안 바뀌었는가"*의 유일한
     * 답이고, 그것을 삼키면 사용자에게 **아무 일도 일어나지 않은 것**으로 보인다.
     */
    private fun blocked(outcome: PlanOutcome.Blocked): String = buildJsonObject {
        put("blocked", JsonPrimitive(true))
        put("gateVersion", JsonPrimitive(outcome.gateVersion))
        put("explanations", buildJsonArray { outcome.explanations.forEach { add(JsonPrimitive(it)) } })
    }.toString()
}
