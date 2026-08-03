package slime.renderer.web

import kotlinx.browser.document
import kotlinx.serialization.json.JsonObject
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import slime.core.plan.ContextFactView
import slime.core.plan.Density
import slime.core.plan.DeviceView
import slime.core.plan.IntentProposal
import slime.core.plan.PlanJson
import slime.core.plan.PlanOutcome
import slime.core.plan.PlanRequest
import slime.core.plan.ProposalComponent
import slime.core.plan.VariantPlanner
import slime.core.policy.PolicyEngine
import slime.core.policy.PolicyJson

/**
 * 웹 렌더러 데모 하네스.
 *
 * 실제 배치에서 계획 수립은 Hub에서 일어나고 웹은 승인된 UIPlan을 채널로
 * 수신한다. 이 데모는 Hub 역할(플래너+정책)을 페이지 안에서 시뮬레이션해
 * core가 브라우저에서 그대로 동작함을 보이는 것이 목적이다.
 */
private val table = PolicyJson.parseTable(
    """
    {
      "gateVersion": "pol-web-demo",
      "rules": [
        {
          "id": "acc.layout-stability", "tier": "accessibility",
          "when": {"userSetting.layoutStabilityLock": true},
          "deny": ["densityChange"], "explanation": "레이아웃 고정 설정이 켜져 있습니다"
        },
        {
          "id": "integrity.high-risk-confirm", "tier": "taskIntegrity",
          "when": {"risk": "high"},
          "requireConfirmation": ["*"], "explanation": "고위험 작업의 변경은 확인이 필요합니다"
        }
      ]
    }
    """.trimIndent()
)

private val planner = VariantPlanner(PolicyEngine())
private val device = DeviceView("device:web.a", "web")

private object DemoState {
    var walking = false
    var observing = false
    var highRisk = false
    var layoutLock = false
    var confirmed = false
    var currentPlan: JsonObject? = null
    var previousPlan: JsonObject? = null
}

private fun proposal() = IntentProposal(
    proposalId = "demo-web",
    taskId = "trip.plan.seoul",
    agentId = "mentor.travel",
    trustTier = "domain",
    components = listOf(
        ProposalComponent(
            role = "optionComparison",
            contentRef = "artifact://travel/options/7",
            actions = listOf("select", "expand", "save"),
            risk = "low",
            privacy = "personal",
        )
    ),
    preferredDensity = Density.STANDARD,
    confidence = 0.91,
    expiresAt = "2026-12-31T00:00:00+09:00",
)

private fun computePlan(): PlanOutcome {
    val prevId = DemoState.previousPlan?.let {
        (it["planId"] as? kotlinx.serialization.json.JsonPrimitive)?.content
    } ?: "initial"
    return planner.plan(
        table,
        PlanRequest(
            taskId = "trip.plan.seoul",
            stateVersion = 12,
            taskRisk = if (DemoState.highRisk) "high" else "low",
            proposal = proposal(),
            target = device,
            facts = if (DemoState.walking) {
                listOf(ContextFactView("cf-demo", "mobility", "walking", 0.86))
            } else emptyList(),
            userSettings = mapOf("layoutStabilityLock" to DemoState.layoutLock),
            trigger = if (DemoState.walking) "context:mobility" else "demo:init",
            snapshotRef = "snapshot://plan/$prevId",
        )
    )
}

private fun log(message: String) {
    val list = document.getElementById("log") ?: return
    val item = document.createElement("li")
    item.textContent = message
    list.insertBefore(item, list.firstChild)
}

private fun refresh() {
    val app = document.getElementById("app") as? HTMLElement ?: return
    when (val outcome = computePlan()) {
        is PlanOutcome.Blocked -> {
            app.innerHTML =
                """<div class="plan-rejected" role="alert"><strong>정책 차단 — 기존 UI 유지</strong>""" +
                    "<ul>" + outcome.explanations.joinToString("") { "<li>$it</li>" } + "</ul></div>"
            log("차단됨: ${outcome.deniedBy}")
        }
        is PlanOutcome.Planned -> {
            DemoState.previousPlan = DemoState.currentPlan
            val json = PlanJson.toJson(outcome.plan)
            DemoState.currentPlan = json
            app.innerHTML = HtmlRenderer.render(
                json,
                RenderContext(
                    deviceRef = device.deviceRef,
                    grant = if (DemoState.observing) "observe" else "interactive",
                    confirmed = DemoState.confirmed,
                ),
            )
            wire(app)
        }
    }
}

private fun wire(app: HTMLElement) {
    app.querySelectorAll(".semantic-action").asList().forEach { node ->
        (node as HTMLElement).addEventListener("click", {
            log("행동 실행: ${node.getAttribute("data-action-id")}")
        })
    }
    (app.querySelector(".undo") as? HTMLElement)?.addEventListener("click", {
        val previous = DemoState.previousPlan
        if (previous != null) {
            log("Undo: ${DemoState.walkingLabel()} 이전 상태로 복귀")
            DemoState.walking = false
            (document.getElementById("toggle-walking") as? HTMLInputElement)?.checked = false
            DemoState.currentPlan = previous
            DemoState.previousPlan = null
            refresh()
        } else {
            log("Undo: 이전 스냅샷 없음")
        }
    })
    (app.querySelector("[data-takeover]") as? HTMLElement)?.addEventListener("click", {
        DemoState.observing = false
        (document.getElementById("toggle-observe") as? HTMLInputElement)?.checked = false
        log("가져오기: 이 기기가 interactive 획득 (시뮬레이션)")
        refresh()
    })
    (app.querySelector("[data-confirm]") as? HTMLElement)?.addEventListener("click", {
        DemoState.confirmed = true
        log("사용자 승인 — 계획 적용")
        refresh()
    })
}

private fun DemoState.walkingLabel() = if (walking) "요약" else "표준"

private fun bindToggle(id: String, onChange: (Boolean) -> Unit) {
    (document.getElementById(id) as? HTMLInputElement)?.addEventListener("change", { event ->
        onChange((event.target as HTMLInputElement).checked)
        refresh()
    })
}

fun main() {
    if (js("typeof document === 'undefined'") as Boolean) return
    bindToggle("toggle-walking") { DemoState.walking = it; DemoState.confirmed = false }
    bindToggle("toggle-observe") { DemoState.observing = it }
    bindToggle("toggle-risk") { DemoState.highRisk = it; DemoState.confirmed = false }
    bindToggle("toggle-lock") { DemoState.layoutLock = it }
    refresh()
}

private fun org.w3c.dom.NodeList.asList(): List<org.w3c.dom.Node> =
    (0 until length).mapNotNull { item(it) }
