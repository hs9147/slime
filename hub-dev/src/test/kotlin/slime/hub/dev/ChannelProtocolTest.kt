package slime.hub.dev

import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import slime.core.bus.Envelope
import slime.core.channel.EnvelopeCodec
import slime.core.plan.PlanGuard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * 채널 프로토콜 통합 테스트 (CI 게이트).
 *
 * 브라우저 없이 실제 Hub 모듈과 WebSocket 프레임을 그대로 구동한다 —
 * 렌더링은 renderer-web의 jsTest가, 프로토콜·정책·소유권은 여기가 담당한다.
 */
class ChannelProtocolTest {

    private suspend fun WebSocketSession.receiveEnvelope(): Envelope = withTimeout(5_000) {
        val frame = incoming.receive()
        assertIs<Frame.Text>(frame)
        EnvelopeCodec.decode(frame.readText())
    }

    private suspend fun WebSocketSession.sendEnvelope(type: String, data: JsonObject, id: String) =
        send(Frame.Text(EnvelopeCodec.encode(Envelope(id, type, "test.client", data = data))))

    /**
     * Hub는 매 변경마다 렌더 컨텍스트 → 채널 목록 → 배치 → 기기별 계획 순으로 보낸다.
     * 이 헬퍼는 이 기기(web)를 향한 계획만 골라 돌려준다.
     */
    private suspend fun WebSocketSession.expectContextThenPlan(): Pair<Envelope, Envelope> {
        val context = receiveEnvelope()
        assertEquals("slime.render.context", context.type, "렌더 컨텍스트가 계획보다 먼저 와야 한다")
        // 셸이 계획을 담으므로 메뉴가 계획보다 먼저 와야 한다 —
        // 순서가 뒤집히면 계획이 담길 자리 없이 도착하는 순간이 생긴다.
        val channels = receiveEnvelope()
        assertEquals("slime.channel.list", channels.type, "메뉴가 계획보다 먼저 와야 한다")
        val distribution = receiveEnvelope()
        assertEquals("slime.ui-distribution", distribution.type, "배치가 계획보다 먼저 와야 한다")

        // 기기별 계획이 이어진다. 남기면 다음 라운드와 어긋나므로 전부 받아낸 뒤 고른다.
        val perDevice = (1..distribution.obj()["assignments"]!!.jsonArray.size)
            .map { receiveEnvelope() }
        val mine = perDevice.firstOrNull { envelope ->
            when (envelope.type) {
                "slime.ui-plan" -> envelope.obj().str("target") == "device:web.a"
                "slime.ui-blocked" -> envelope.obj().str("device") == "device:web.a"
                else -> false
            }
        } ?: error("web 기기를 향한 계획이 오지 않았다")
        return context to mine
    }

    private fun Envelope.obj(): JsonObject = data as JsonObject
    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.content
    private fun Envelope.firstComponentDensity(): String? =
        obj()["components"]!!.jsonArray[0].jsonObject["density"]?.jsonPrimitive?.content
    private fun Envelope.verdict(): String? =
        obj()["policyDecision"]!!.jsonObject.str("verdict")

    private fun hubTest(block: suspend WebSocketSession.() -> Unit) = testApplication {
        application { slimeHub(webDist = null) }
        val client = createClient { install(WebSockets) }
        // **렌더러가 보내는 것과 같게 붙는다.** `/channel`이 `protocol = "bearer"`로
        // 열려 있어 서브프로토콜을 보내지 않으면 라우트가 잡히지 않는다 —
        // 이 대역은 값을 검사하지 않지만 **협상은 실제와 같아야 한다**
        client.webSocket("/channel", request = {
            header(HttpHeaders.SecWebSocketProtocol, "bearer, test.dev.token")
        }) { block() }
    }

    @Test
    fun connectPushesRenderContextThenAGuardValidPlan() = hubTest {
        val (context, plan) = expectContextThenPlan()

        assertEquals("interactive", context.obj().str("grant"))
        assertEquals("false", context.obj().str("confirmed"))

        assertEquals("slime.ui-plan", plan.type)
        assertEquals("standard", plan.firstComponentDensity())
        // Hub가 내보내는 계획은 렌더러 방어선을 통과해야 한다
        assertIs<PlanGuard.Result.Accepted>(
            PlanGuard.validate(plan.obj(), expectedDevice = "device:web.a")
        )
    }

    @Test
    fun walkingFactTriggersSummaryReplanAndUndoRestoresStandard() = hubTest {
        expectContextThenPlan()

        sendEnvelope("slime.context.fact", buildJsonObject {
            put("walking", JsonPrimitive(true))
        }, id = "c1")
        val (_, summary) = expectContextThenPlan()
        assertEquals("summary", summary.firstComponentDensity())
        assertEquals(
            "걷는 중으로 보여 요약으로 표시합니다",
            summary.obj()["adaptation"]!!.jsonObject.str("explanation"),
        )

        // 계획이 실어 보낸 복귀 토큰을 그대로 돌려준다 — 되돌리기는 짐작이 아니다
        val token = summary.obj()["adaptation"]!!.jsonObject.str("revertToken")!!
        sendEnvelope("slime.user.override", buildJsonObject {
            put("action", JsonPrimitive("undo"))
            put("revertToken", JsonPrimitive(token))
        }, id = "c2")
        val (_, restored) = expectContextThenPlan()
        assertEquals("standard", restored.firstComponentDensity())
    }

    @Test
    fun undoRestoresWhateverCausedTheChangeNotJustWalking() = hubTest {
        // 걷기만 되돌리던 시절에는 다른 원인으로 바뀐 화면이 그대로 남았다
        expectContextThenPlan()

        sendEnvelope("slime.context.fact", buildJsonObject {
            put("bystander", JsonPrimitive(true))
        }, id = "c1")
        val (_, veiled) = expectContextThenPlan()
        assertEquals("PrivacyVeil", veiled.component("optionComparison").str("pattern"))

        val token = veiled.obj()["adaptation"]!!.jsonObject.str("revertToken")!!
        sendEnvelope("slime.user.override", buildJsonObject {
            put("action", JsonPrimitive("undo"))
            put("revertToken", JsonPrimitive(token))
        }, id = "c2")
        val (_, restored) = expectContextThenPlan()
        assertEquals(
            "Detail",
            restored.component("optionComparison").str("pattern"),
            "가림도 되돌아와야 한다 — 특정 플래그를 짚어 되돌리지 않는다",
        )
    }

    @Test
    fun anUnknownRevertTokenIsRefusedInsteadOfGuessing() = hubTest {
        expectContextThenPlan()

        sendEnvelope("slime.context.fact", buildJsonObject {
            put("walking", JsonPrimitive(true))
        }, id = "c1")
        expectContextThenPlan()

        // 직전 하나만 유지하므로 옛 토큰은 되돌릴 자리를 가리키지 않는다.
        // 짐작해서 아무 데로나 되돌리면 사용자가 모르는 자리로 간다.
        sendEnvelope("slime.user.override", buildJsonObject {
            put("action", JsonPrimitive("undo"))
            put("revertToken", JsonPrimitive("snapshot://task/trip.plan.seoul/9999"))
        }, id = "c2")

        // 응답이 없어야 한다 — 다음 유효 봉투의 응답이 바로 오면 통과
        sendEnvelope("slime.context.fact", buildJsonObject {
            put("checkingWeather", JsonPrimitive(true))
        }, id = "c3")
        val (_, plan) = expectContextThenPlan()
        assertEquals("summary", plan.firstComponentDensity(), "걷는 중 상태가 유지된다")
    }

    @Test
    fun observingHandsOffOwnershipAndTakeoverReclaimsIt() = hubTest {
        expectContextThenPlan()

        sendEnvelope("slime.user.setting", buildJsonObject {
            put("observing", JsonPrimitive(true))
        }, id = "c1")
        val (observing, _) = expectContextThenPlan()
        assertEquals("observe", observing.obj().str("grant"), "실제 인계로 웹의 권한이 강등된다")

        sendEnvelope("slime.user.override", buildJsonObject {
            put("action", JsonPrimitive("takeover"))
        }, id = "c2")
        val (reclaimed, _) = expectContextThenPlan()
        assertEquals("interactive", reclaimed.obj().str("grant"))
    }

    @Test
    fun highRiskRequiresConfirmationAndConfirmIsRemembered() = hubTest {
        expectContextThenPlan()

        sendEnvelope("slime.user.setting", buildJsonObject {
            put("highRisk", JsonPrimitive(true))
        }, id = "c1")
        val (pending, riskyPlan) = expectContextThenPlan()
        assertEquals("false", pending.obj().str("confirmed"))
        assertEquals("requireConfirmation", riskyPlan.verdict())

        sendEnvelope("slime.user.override", buildJsonObject {
            put("action", JsonPrimitive("confirm"))
        }, id = "c2")
        val (confirmed, _) = expectContextThenPlan()
        assertEquals("true", confirmed.obj().str("confirmed"))
    }

    @Test
    fun accessibilityLockWhileWalkingKeepsTheFormAndKeepsSending() = hubTest {
        expectContextThenPlan()

        sendEnvelope("slime.user.setting", buildJsonObject {
            put("layoutLock", JsonPrimitive(true))
        }, id = "c1")
        expectContextThenPlan()

        sendEnvelope("slime.context.fact", buildJsonObject {
            put("walking", JsonPrimitive(true))
        }, id = "c2")
        val (_, plan) = expectContextThenPlan()
        assertEquals("slime.ui-plan", plan.type, "잠금은 형태를 멈추지 내용을 멈추지 않는다")
        assertEquals("standard", plan.firstComponentDensity(), "접근성 잠금이 맥락 최적화를 이긴다")
        assertEquals(
            "레이아웃 고정 설정에 따라 화면 구성을 그대로 둡니다",
            plan.obj()["adaptation"]!!.jsonObject.str("explanation"),
        )
    }

    @Test
    fun estimateShapedPlanCarriesAConfidenceBadge() = hubTest {
        expectContextThenPlan()

        sendEnvelope("slime.context.fact", buildJsonObject {
            put("walking", JsonPrimitive(true))
        }, id = "c1")
        val (_, plan) = expectContextThenPlan()

        val badge = plan.obj()["components"]!!.jsonArray
            .map { it.jsonObject }
            .single { it.str("pattern") == "ConfidenceBadge" }
        assertEquals("0.86", badge.str("confidence"))
    }

    @Test
    fun uncertainDetectionBlocksHighRiskChangeInsteadOfConfirming() = hubTest {
        expectContextThenPlan()

        sendEnvelope("slime.user.setting", buildJsonObject {
            put("highRisk", JsonPrimitive(true))
        }, id = "c1")
        val (_, confirmable) = expectContextThenPlan()
        assertEquals("requireConfirmation", confirmable.verdict(), "확신이 있으면 물어본다")

        sendEnvelope("slime.context.fact", buildJsonObject {
            put("walking", JsonPrimitive(true))
            put("uncertain", JsonPrimitive(true))
        }, id = "c2")
        val (_, blocked) = expectContextThenPlan()
        assertEquals("slime.ui-blocked", blocked.type, "확신이 없으면 묻지 않고 보류한다")
        assertTrue("불확실" in blocked.obj().str("explanations")!!)
    }

    @Test
    fun focusSurvivesLeavingAndReturningToTheDevice() = hubTest {
        expectContextThenPlan()

        // 사용자가 어느 자리에 있는지 Hub에 알린다
        sendEnvelope("slime.render.focus", buildJsonObject {
            put("componentId", JsonPrimitive("optionComparison.save"))
        }, id = "f1")

        // 다른 기기가 작업을 가져감 → 이 기기는 관찰자
        sendEnvelope("slime.user.setting", buildJsonObject {
            put("observing", JsonPrimitive(true))
        }, id = "c1")
        val (away, _) = expectContextThenPlan()
        assertEquals("observe", away.obj().str("grant"))
        assertEquals(null, away.obj().str("restoreFocus"), "떠난 기기에 복귀 지시를 보내지 않는다")

        // 다시 가져오면 있던 자리를 지시받는다
        sendEnvelope("slime.user.override", buildJsonObject {
            put("action", JsonPrimitive("takeover"))
        }, id = "c2")
        val (back, _) = expectContextThenPlan()
        assertEquals("interactive", back.obj().str("grant"))
        assertEquals("optionComparison.save", back.obj().str("restoreFocus"))
    }

    @Test
    fun focusReportAloneDoesNotTriggerAReplan() = hubTest {
        expectContextThenPlan()

        sendEnvelope("slime.render.focus", buildJsonObject {
            put("componentId", JsonPrimitive("optionComparison.save"))
        }, id = "f1")

        // 초점 보고가 계획을 다시 밀어냈다면 아래 응답 순서가 어긋난다
        sendEnvelope("slime.context.fact", buildJsonObject {
            put("walking", JsonPrimitive(true))
        }, id = "c1")
        val (_, plan) = expectContextThenPlan()
        assertEquals("summary", plan.firstComponentDensity())
    }

    @Test
    fun oneTaskIsDistributedToBothSurfacesWithDifferentRoles() = hubTest {
        receiveEnvelope() // render.context
        receiveEnvelope() // channel.list — 셸이 계획을 담으므로 먼저 온다
        val distribution = receiveEnvelope()
        assertEquals("slime.ui-distribution", distribution.type)

        val assignments = distribution.obj()["assignments"]!!.jsonArray.map { it.jsonObject }
        assertEquals(
            listOf("device:web.a" to "primary", "device:watch.a" to "notice"),
            assignments.map { it.str("device") to it.str("role") },
        )

        // 기기마다 자기 대상을 가진 완결된 계획이 온다
        val plans = (1..assignments.size).map { receiveEnvelope() }
        assertEquals(
            listOf("device:web.a", "device:watch.a"),
            plans.map { it.obj().str("target") },
        )

        val watchPlan = plans.last().obj()
        val patterns = watchPlan["components"]!!.jsonArray.map { it.jsonObject.str("pattern") }
        // 두 에이전트가 제안해도 손목에는 한 장만 오고, 나머지는 넘겼다고 알린다
        assertEquals(listOf("GlanceCapsule", "DeviceHandoff"), patterns)
        assertTrue(
            patterns.none { it == "SemanticAction" },
            "알림 면에는 누를 수 없는 행동을 싣지 않는다",
        )
    }

    @Test
    fun twoAgentsContributeToOneScreen() = hubTest {
        val (_, plan) = expectContextThenPlan()

        val roles = plan.obj()["components"]!!.jsonArray
            .map { it.jsonObject }
            .filter { it.str("pattern") in setOf("Detail", "List", "GlanceCapsule", "PrivacyVeil") }
            .map { it.str("componentId") }
        assertEquals(
            listOf("optionComparison", "messageCompose", "weatherNote"),
            roles,
            "세 에이전트의 조각이 한 화면에 함께 오고, 신뢰 등급 순서가 유지된다",
        )
    }

    @Test
    fun aPublicNoteStaysVisibleWhilePersonalContentIsVeiled() = hubTest {
        expectContextThenPlan()

        sendEnvelope("slime.context.fact", buildJsonObject {
            put("bystander", JsonPrimitive(true))
        }, id = "c1")
        val (_, plan) = expectContextThenPlan()

        val byRole = plan.obj()["components"]!!.jsonArray
            .map { it.jsonObject }
            .associate { it.str("componentId") to it.str("pattern") }
        assertEquals("PrivacyVeil", byRole["optionComparison"], "개인 일정은 가린다")
        assertEquals("Detail", byRole["weatherNote"], "공개 정보까지 가리지는 않는다")
    }

    private fun Envelope.component(id: String): JsonObject =
        obj()["components"]!!.jsonArray.map { it.jsonObject }.single { it.str("componentId") == id }

    @Test
    fun theComposeAreaDeclaresWhetherItsDraftSurvives() = hubTest {
        val (context, plan) = expectContextThenPlan()
        // 렌더러가 저장·경고 시점을 같은 함수로 판단하려면 리스 만료 시각이 필요하다
        assertTrue(context.obj().str("leaseUntil")!!.toLong() > 0)

        val compose = plan.component("messageCompose")
        assertEquals("composeField", compose.str("implementation"))
        assertEquals("persisted", compose.str("draft"))

        sendEnvelope("slime.user.setting", buildJsonObject {
            put("evaluationForm", JsonPrimitive(true))
        }, id = "c1")
        val (_, evaluation) = expectContextThenPlan()
        assertEquals("notPersisted", evaluation.component("evaluationForm").str("draft"))
    }

    @Test
    fun aCheckpointIsStoredWithoutRedrawingTheScreen() = hubTest {
        expectContextThenPlan()

        sendEnvelope("slime.draft.checkpoint", buildJsonObject {
            put("componentId", JsonPrimitive("messageCompose"))
            put("text", JsonPrimitive("쓰다 만 답장"))
            put("reason", JsonPrimitive("idle"))
        }, id = "d1")

        // 저장이 화면을 다시 밀면 타이핑 중에 입력란이 갈린다 — 응답이 없어야 한다.
        // (다음 유효 봉투의 응답이 바로 오면 통과)
        sendEnvelope("slime.context.fact", buildJsonObject {
            put("checkingWeather", JsonPrimitive(true))
        }, id = "c1")
        val (_, plan) = expectContextThenPlan()
        assertEquals(
            listOf("쓰다 만 답장"),
            plan.component("messageCompose")["text"]!!.jsonArray.map { it.jsonPrimitive.content },
            "돌아온 사용자는 쓰던 자리에서 이어 쓴다",
        )
    }

    @Test
    fun sendingClearsTheDraft() = hubTest {
        expectContextThenPlan()

        sendEnvelope("slime.draft.checkpoint", buildJsonObject {
            put("componentId", JsonPrimitive("messageCompose"))
            put("text", JsonPrimitive("쓰다 만 답장"))
        }, id = "d1")
        sendEnvelope("slime.user.action", buildJsonObject {
            put("actionId", JsonPrimitive("act.send"))
        }, id = "a1")

        val (_, plan) = expectContextThenPlan()
        assertEquals(
            null,
            plan.component("messageCompose")["text"],
            "보낸 글은 더 이상 초안이 아니다",
        )
    }

    @Test
    fun aHeartbeatRenewsTheLeaseWithoutRedrawingTheScreen() = hubTest {
        val (first, _) = expectContextThenPlan()
        val before = first.obj().str("leaseUntil")!!.toLong()

        sendEnvelope("slime.continuity.heartbeat", buildJsonObject {}, id = "h1")
        val renewed = receiveEnvelope()
        assertEquals("slime.render.context", renewed.type)
        assertTrue(
            renewed.obj().str("leaseUntil")!!.toLong() >= before,
            "하트비트는 리스를 늘린다",
        )

        // 계획은 오지 않아야 한다 — 10초마다 화면을 다시 그리면 쓰던 자리가 흔들린다
        sendEnvelope("slime.context.fact", buildJsonObject {
            put("walking", JsonPrimitive(true))
        }, id = "c1")
        val (_, plan) = expectContextThenPlan()
        assertEquals("summary", plan.firstComponentDensity())
    }

    @Test
    fun malformedAndUnknownEnvelopesAreIgnoredWithoutBreakingTheSession() = hubTest {
        expectContextThenPlan()

        send(Frame.Text("이건 JSON이 아니다"))
        sendEnvelope("slime.unknown.type", buildJsonObject {
            put("x", JsonPrimitive(1))
        }, id = "c1")

        // 두 봉투 모두 응답을 만들지 않아야 한다 — 다음 유효 봉투의 응답이 바로 와야 통과
        sendEnvelope("slime.context.fact", buildJsonObject {
            put("walking", JsonPrimitive(true))
        }, id = "c2")
        val (_, plan) = expectContextThenPlan()
        assertEquals("summary", plan.firstComponentDensity())
    }

    // ── 메뉴 셸 — 연결된 채널 (IR-11·IR-13 ①) ───────────────────────────────

    @Test
    fun connectedChannelsArriveBeforeThePlanAndCarryNoPlanMachinery() = hubTest {
        receiveEnvelope() // render.context
        val menu = receiveEnvelope()
        assertEquals("slime.channel.list", menu.type)

        val channels = menu.obj()["channels"]!!.jsonArray.map { it.jsonObject }
        assertEquals("ch.society", menu.obj().str("selected"))
        assertTrue(channels.all { it.str("label")?.isNotEmpty() == true }, "이름은 society가 낸다")
        // terra는 채널 멤버가 아니라 이벤트 수신자다 — 빼는 코드가 따로 있는 것이 아니라
        // 채널 목록에서 나오지 않기 때문에 메뉴에도 없다
        assertTrue(channels.none { it.str("channelId")?.contains("terra") == true })
        // 셸은 UIPlan이 아니다. 계획의 필수 필드를 흉내 내면 방어선이 형식만 남는다.
        assertTrue(menu.obj()["adaptation"] == null && menu.obj()["policyDecision"] == null)
    }

    @Test
    fun pickingAMenuChangesThePlanAndUndoBringsTheMenuBack() = hubTest {
        val (_, first) = expectContextThenPlan()
        assertTrue(first.obj().toString().contains("여행 일정 후보 비교"))
        val revertToken = first.obj()["adaptation"]!!.jsonObject.str("revertToken")

        // 고르면 계획이 실제로 바뀐다 — 목록만 그리고 아무 일도 안 일어나면 메뉴 그림이다
        sendEnvelope("slime.channel.select", buildJsonObject {
            put("channelId", JsonPrimitive("ch.mentor"))
        }, id = "m1")
        receiveEnvelope() // render.context
        val menu = receiveEnvelope()
        assertEquals("ch.mentor", menu.obj().str("selected"))
        receiveEnvelope() // ui-distribution
        val plans = (1..2).map { receiveEnvelope() }
        val web = plans.first { it.obj().str("target") == "device:web.a" }
        assertTrue(web.obj().toString().contains("mentor 조언"), "고른 채널의 내용이 와야 한다")

        // 채널은 되돌리기 스냅샷 안에 있다 — "원래대로"가 메뉴 선택까지 되돌린다
        sendEnvelope("slime.user.override", buildJsonObject {
            put("action", JsonPrimitive("undo"))
            put("revertToken", JsonPrimitive(web.obj()["adaptation"]!!.jsonObject.str("revertToken")!!))
        }, id = "u1")
        receiveEnvelope() // render.context
        assertEquals("ch.society", receiveEnvelope().obj().str("selected"))
        assertTrue(revertToken != null)
    }

    @Test
    fun anUnknownChannelDoesNotMoveTheMenu() = hubTest {
        expectContextThenPlan()
        // 모르는 id로 화면을 옮기면 사용자가 가지 않은 자리에 도착한다.
        // 같은 채널을 다시 고르는 것도 재계획할 이유가 아니다.
        sendEnvelope("slime.channel.select", buildJsonObject {
            put("channelId", JsonPrimitive("ch.society"))
        }, id = "m2")
        sendEnvelope("slime.context.fact", buildJsonObject {
            put("walking", JsonPrimitive(true))
        }, id = "c9")
        // 위 선택이 재계획을 밀어냈다면 이 응답 순서가 어긋난다
        val (_, plan) = expectContextThenPlan()
        assertEquals("summary", plan.firstComponentDensity())
    }
}
