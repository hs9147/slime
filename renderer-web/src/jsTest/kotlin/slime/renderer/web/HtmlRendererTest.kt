package slime.renderer.web

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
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
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HtmlRendererTest {

    private val planner = VariantPlanner(PolicyEngine())

    private fun plan(taskRisk: String = "low", role: String = "optionComparison"): JsonObject {
        val table = PolicyJson.parseTable(
            """
            {"gateVersion":"pol-t","rules":[
              {"id":"integrity.high","tier":"taskIntegrity","when":{"risk":"high"},
               "requireConfirmation":["*"],"explanation":"확인 필요"}
            ]}
            """.trimIndent()
        )
        val request = PlanRequest(
            taskId = "t1", stateVersion = 3, taskRisk = taskRisk,
            proposal = IntentProposal(
                proposalId = "p1", taskId = "t1", agentId = "a", trustTier = "domain",
                components = listOf(
                    ProposalComponent(role, "artifact://x/1", actions = listOf("select", "save"))
                ),
                preferredDensity = Density.STANDARD,
                confidence = 0.9, expiresAt = "2026-08-03T11:00:00+09:00",
            ),
            target = DeviceView("device:web.a", "web"),
            trigger = "demo", snapshotRef = "snapshot://t1/v3",
        )
        return PlanJson.toJson((planner.plan(table, request) as PlanOutcome.Planned).plan)
    }

    private val interactive = RenderContext("device:web.a", "interactive")

    @Test
    fun interactiveAllowRendersEnabledActionsAndUndoChip() {
        val html = HtmlRenderer.render(plan(), interactive)
        assertTrue("semantic-action" in html)
        assertFalse("disabled" in html, "interactive+allow에서는 어떤 것도 비활성화되지 않는다")
        assertTrue("explain-undo-chip" in html)
        assertTrue("""data-revert="snapshot://t1/v3"""" in html)
        assertTrue("""data-action-id="act.select"""" in html)
    }

    @Test
    fun observeGrantDisablesActionsAndOffersTakeover() {
        val html = HtmlRenderer.render(plan(), RenderContext("device:web.a", "observe"))
        assertTrue("observe-notice" in html)
        assertTrue("data-takeover" in html, "가져오기는 명시 요청 — 암묵 강탈 금지")
        assertTrue("""<button class="semantic-action"""" in html)
        assertTrue(Regex("""semantic-action[^>]*disabled""").containsMatchIn(html))
    }

    @Test
    fun requireConfirmationShowsBannerUntilConfirmed() {
        val pending = HtmlRenderer.render(plan(taskRisk = "high"), interactive)
        assertTrue("confirm-banner" in pending)
        assertTrue(Regex("""semantic-action[^>]*disabled""").containsMatchIn(pending), "승인 전 행동 비활성")

        val confirmed = HtmlRenderer.render(
            plan(taskRisk = "high"),
            RenderContext("device:web.a", "interactive", confirmed = true),
        )
        assertFalse("confirm-banner" in confirmed)
        assertFalse(Regex("""semantic-action[^>]*disabled""").containsMatchIn(confirmed))
    }

    @Test
    fun tamperedPlanWithoutPolicyDecisionIsRejected() {
        val stripped = buildJsonObject {
            plan().filterKeys { it != "policyDecision" }.forEach { (k, v) -> put(k, v) }
        }
        val html = HtmlRenderer.render(stripped, interactive)
        assertTrue("plan-rejected" in html)
        assertFalse("semantic-action" in html, "거부된 계획의 행동은 렌더링되지 않는다")
    }

    @Test
    fun planForAnotherDeviceIsRejected() {
        val html = HtmlRenderer.render(plan(), RenderContext("device:web.b", "interactive"))
        assertTrue("plan-rejected" in html)
    }

    @Test
    fun contentStringsAreHtmlEscaped() {
        val html = HtmlRenderer.render(plan(role = "x<script>alert(1)</script>"), interactive)
        assertFalse("<script>" in html, "계획에서 온 문자열은 이스케이프되어야 한다")
        assertTrue("&lt;script&gt;" in html)
    }
}
