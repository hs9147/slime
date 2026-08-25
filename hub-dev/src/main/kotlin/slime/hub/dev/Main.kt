package slime.hub.dev

import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.staticFiles
import io.ktor.server.netty.Netty
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import slime.core.bus.Envelope
import slime.core.channel.EnvelopeCodec
import slime.core.continuity.Clock
import slime.core.continuity.ContinuityManager
import slime.core.continuity.DraftPolicy
import slime.core.continuity.Grant
import slime.core.continuity.HandoffResult
import slime.core.continuity.PrepareResult
import slime.core.plan.AgentAttribution
import slime.core.plan.AgentFusion
import slime.core.plan.AgentTier
import slime.core.plan.BearingParty
import slime.core.plan.ContextFactView
import slime.core.plan.Distribution
import slime.core.plan.Density
import slime.core.plan.DeviceView
import slime.core.plan.IntentProposal
import slime.core.plan.Modality
import slime.core.plan.PlanJson
import slime.core.plan.PlanOutcome
import slime.core.plan.PlanRequest
import slime.core.plan.ProposalComponent
import slime.core.plan.VariantPlanner
import slime.core.policy.PolicyCompiler
import slime.core.policy.PolicyEngine
import java.io.File

/**
 * 개발용 Hub 하네스.
 *
 * 웹 렌더러가 실제 채널(WebSocket)로 Hub에 붙는 것을 확인하기 위한 최소 서버다.
 * 계획 수립은 Hub에서만 일어나고, 렌더러는 승인된 UIPlan을 수신해 그리기만 한다
 * (아키텍처 §3 데이터 흐름). 프로덕션 Hub(hub-android)의 대역이며 인증·영속화는 없다.
 *
 * 실행: ./gradlew :hub-dev:run  (기본 포트 8080, -Dslime.port=로 변경)
 */
private const val WEB_DEVICE = "device:web.a"
private const val WATCH_DEVICE = "device:watch.a"
private const val PHONE_DEVICE = "device:phone.b"
private const val TASK_ID = "trip.plan.seoul"

private val policy = PolicyCompiler.compile(
    checkNotNull(object {}.javaClass.getResourceAsStream("/policy.yaml")) {
        "policy.yaml이 클래스패스에 없습니다"
    }.readBytes().decodeToString()
).table

private val planner = VariantPlanner(PolicyEngine())
private val fusion = AgentFusion()

/**
 * 데모 리스 길이. 손으로 볼 때는 T-60초 경고까지 기다릴 수 있어야 하므로 길게 두고,
 * 종단 검증에서는 `-Dslime.lease=`로 줄여 같은 전이를 초 단위로 관찰한다.
 * (프로덕션 기본값은 `ContinuityManager`의 30초이고 하트비트로 갱신된다.)
 */
private val demoLease: Long =
    System.getProperty("slime.lease")?.toLongOrNull() ?: 180_000

/**
 * 되돌릴 수 있는 상태 전부.
 *
 * 한 덩어리로 둔 이유는 **되돌리기 때문**이다. 플래그를 흩어 두면 스냅샷을 뜰 때
 * 하나씩 옮겨 적게 되고, 축이 하나 늘 때 그 목록에서 조용히 빠진다 —
 * "원래대로"가 일부만 되돌리는 실패가 정확히 그렇게 생긴다.
 */
private data class DemoContext(
    val walking: Boolean = false,
    /** 센서 판단이 불확실한 상황 — 신뢰도를 임계 아래로 낮춘다. */
    val uncertain: Boolean = false,
    val bystander: Boolean = false,
    /** 다른 주의 축 — 플래너 코드가 아니라 주의 예산 규칙 표가 처리한다. */
    val oneHand: Boolean = false,
    /**
     * 손을 아예 쓸 수 없다. `oneHand`와 **정도가 아니라 종류가 다르다** —
     * 큰 버튼이 아니라 음성 명령이 답이다(`nontouch-input.md`). 둘 다 켜지면 이쪽이 이긴다.
     */
    val noHands: Boolean = false,
    val eyesBusy: Boolean = false,
    val loud: Boolean = false,
    /** 사용자가 지금 있는 작업 단계. 자리가 모자랄 때 무엇을 남길지 정한다. */
    val checkingWeather: Boolean = false,
    val highRisk: Boolean = false,
    val layoutLock: Boolean = false,
    val confirmed: Boolean = false,
    /** 평가 양식 — 초안을 보관하지 않는 표면 (society 요청서 §3.1). */
    val evaluationForm: Boolean = false,
    /** 사용자가 정한 목표 크기. 상황 추정을 이긴다. */
    val bigTargets: Boolean = false,
    /** 형태 고정 — 맥락 최적화를 멈춘다. 보호(가림·확인)와 표면 제약은 그대로다. */
    val fixedLayout: Boolean = false,
    /** 지금 보고 있는 채널 = 메뉴에서 고른 칸. 되돌리기 스냅샷에 함께 들어간다. */
    val channelId: String = "ch.society",
)

/**
 * 연결된 채널 하나 — **메뉴 한 칸이 된다** (`IR-11`·`IR-13` ①).
 *
 * 프로덕션에서는 society `GET /channels`가 낸다. `participantId`를 받지 않고
 * **토큰이 가리키는 사람의 채널만** 오므로, 여기 있는 것이 곧 그 사람의 메뉴다.
 *
 * **[label]은 society가 낸다.** `kind`(`C1`~`C4`)를 화면 문자열로 바꾸는 표를
 * 렌더러에도 여기에도 두지 않는다 — `agentTier.label`에서 정한 선(`V-4`)이 그대로
 * 걸린다. `kind`는 화면에 나가지 않고 분류로만 실린다.
 *
 * **terra가 없는 것이 규칙의 산물이다** — 채널 멤버가 아니라 이벤트 수신자라서
 * 목록에 나오지 않는다. 메뉴에서 빼는 코드가 따로 있는 것이 아니다.
 */
private data class ChannelSpec(
    val channelId: String,
    val kind: String,
    val label: String,
    /** 이 채널에서 내용을 내는 에이전트. 채널마다 다르므로 선택이 화면을 바꾼다. */
    val agentId: String,
    val contentRole: String,
    val contentLabel: String,
    val summary: String,
    val details: List<String> = emptyList(),
)

private val DEMO_CHANNELS = listOf(
    ChannelSpec(
        "ch.society", "C1", "우리 파티", "mentor.travel",
        "optionComparison", "여행 일정 후보 비교",
        "3박 4일 · 8월 12–15일 · 예상 1,240,000원",
        listOf(
            "항공: 대한항공 KE001 08:40 출발",
            "숙소: 명동 호텔 2박, 강릉 펜션 1박",
            "이동: 서울–강릉 KTX 왕복 포함",
        ),
    ),
    ChannelSpec(
        "ch.guild", "C4", "등산 길드", "society.channel",
        "guildNotice", "길드 공지", "이번 주 정기 모임은 토요일 오전 7시입니다",
    ),
    ChannelSpec(
        "ch.mentor", "C3", "mentor", "mentor.travel",
        "mentorAdvice", "mentor 조언", "일정이 이틀째에 몰려 있습니다 — 하나를 셋째 날로 옮기면 여유가 생깁니다",
    ),
    ChannelSpec(
        "ch.afo", "C3", "afo", "afo.advisor",
        "afoNote", "afo 검토", "제안한 일정에 확인이 필요한 항목이 둘 있습니다",
    ),
    ChannelSpec(
        "ch.ethos", "C3", "ethos", "ethos.advisor",
        "ethosNote", "ethos 검토", "이 결정은 파티 전원에게 비용이 걸립니다",
    ),
)

private fun channelOf(id: String): ChannelSpec =
    DEMO_CHANNELS.firstOrNull { it.channelId == id } ?: DEMO_CHANNELS.first()

/** 연결 하나의 데모 상태. 프로덕션에서는 Context Graph·User Settings가 대신한다. */
private class Session {
    val continuity = ContinuityManager(Clock { System.currentTimeMillis() }, leaseMillis = demoLease)

    var context = DemoContext()

    /**
     * 되돌릴 자리. **직전 하나만 유지한다** (ADR-3).
     *
     * 계획의 `revertToken`이 이 id를 싣고 나가고, 사용자가 "원래대로"를 누르면
     * 그 id로 돌아온다. planId를 쓰지 않는 이유는 planId가 재계획마다 같기 때문이다 —
     * 상수를 토큰이라 부르면 되돌리기가 상태를 식별할 수 없다.
     */
    private var snapshotSeq = 0
    private var snapshotId: String = ""
    private var snapshot: DemoContext = DemoContext()

    /** 지금 상태를 되돌릴 자리로 박아 두고 그 id를 돌려준다. */
    fun mark(): String {
        snapshotId = "snapshot://task/$TASK_ID/${++snapshotSeq}"
        snapshot = context
        return snapshotId
    }

    /** @return 토큰이 지금 들고 있는 스냅샷을 가리키면 되돌리고 true. */
    fun revertTo(token: String?): Boolean {
        if (token == null || token != snapshotId) return false
        context = snapshot
        return true
    }

    /** 계획이 실어 보낼 복귀 토큰. */
    fun currentRevertToken(): String = snapshotId

    /**
     * 미전송 초안. **upsert만** 한다 — 이력도, 리비전도, tombstone도 남기지 않는다.
     *
     * 같은 초안의 체크포인트가 append 의미로 쌓이면 그것만으로 타자 리듬이 복원되므로,
     * 저장 위치를 나누는 것으로는 부족하고 쓰기 의미 자체가 덮어쓰기여야 한다.
     * 감사·이벤트 스트림에도 싣지 않는다: 보내지 않은 말은 남길 사실이 아니다.
     */
    val drafts = mutableMapOf<String, String>()

    fun composeRole(): String = if (context.evaluationForm) "evaluationForm" else "messageCompose"
    /** 웹이 마지막으로 알려준 논리적 초점. 인계 시 토큰에 실어 보낸다. */
    var reportedFocus: String? = null
    /** 인계로 돌려받은 초점 — 다음 렌더 컨텍스트에 한 번 실어 보낸다. */
    var focusToRestore: String? = null
    var previousPlanId = "initial"
    var previousPlan: JsonObject? = null
    var currentPlan: JsonObject? = null
    var outSeq = 0

    /** 지금 이 기기가 쥔 토큰. 하트비트로 리스를 갱신하는 데 쓴다. */
    var tokenId: String? = null
    var leaseUntil: Long = 0

    init {
        val token = continuity.issue(TASK_ID, WEB_DEVICE, stateVersion = 12)
        tokenId = token.tokenId
        leaseUntil = token.leaseUntilMillis
        // 첫 화면에도 되돌릴 자리가 있어야 한다 — PlanGuard가 빈 revertToken을 거부한다
        mark()
    }

    /** @return 갱신 성공 여부. 실패는 리스가 이미 만료됐다는 뜻이다. */
    fun renewLease(): Boolean {
        val renewed = tokenId?.let { continuity.heartbeat(it) } ?: return false
        leaseUntil = renewed.leaseUntilMillis
        return true
    }

    fun nextId(prefix: String) = "$prefix-${++outSeq}"

    fun webGrant(): Grant = continuity.grantOf(TASK_ID, WEB_DEVICE)

    /** 다른 기기가 작업을 가져간 상황을 실제 인계로 재현한다. */
    fun setObserving(observing: Boolean) {
        val holder = if (continuity.grantOf(TASK_ID, WEB_DEVICE) == Grant.INTERACTIVE) WEB_DEVICE else PHONE_DEVICE
        val target = if (observing) PHONE_DEVICE else WEB_DEVICE
        if (holder == target) return

        val result = continuity.handoff(TASK_ID, target, reason = "demoToggle") {
            // 떠나는 기기의 자리를 토큰에 실어 보낸다
            PrepareResult.Committed(12, "snapshot://task/$TASK_ID/v12", reportedFocus)
        }
        // 웹이 다시 받았다면 그 자리로 초점을 되돌리게 한다
        if (target == WEB_DEVICE && result is HandoffResult.Transferred) {
            focusToRestore = result.token.handoff?.focusComponentId
            tokenId = result.token.tokenId
            leaseUntil = result.token.leaseUntilMillis
        }
    }
}

/**
 * 고른 채널의 내용 제안. **메뉴를 바꾸면 이것이 바뀐다** — 목록만 그리고 고르면
 * 아무 일도 안 일어나면 그것은 메뉴가 아니라 메뉴 그림이다.
 */
private fun channelProposal(channel: ChannelSpec) = IntentProposal(
    proposalId = "demo-web",
    taskId = TASK_ID,
    agentId = channel.agentId,
    trustTier = "domain",
    components = listOf(
        ProposalComponent(
            role = channel.contentRole,
            contentRef = "artifact://${channel.channelId}/1",
            actions = listOf("select", "expand", "save"),
            risk = "low",
            privacy = "personal",
            label = channel.contentLabel,
            servesNode = "itineraryReview",
            summary = channel.summary,
            details = channel.details,
            actionLabels = mapOf(
                "select" to "이 일정 선택",
                "expand" to "자세히 보기",
                "save" to "저장",
            ),
        )
    ),
    preferredDensity = Density.STANDARD,
    allowedModalities = setOf(Modality.VISUAL, Modality.SPEECH),
    mustNotExpose = listOf("passportNumber"),
    confidence = 0.91,
    expiresAt = "2026-12-31T00:00:00+09:00",
)

/** 커뮤니티 등급 보조 에이전트. 공개 정보만 얹는다. */
private fun weatherProposal() = IntentProposal(
    proposalId = "demo-weather",
    taskId = TASK_ID,
    agentId = "weather.advisor",
    trustTier = "community",
    components = listOf(
        ProposalComponent(
            role = "weatherNote",
            contentRef = "artifact://weather/seoul",
            risk = "low",
            privacy = "public",
            label = "여행 기간 날씨",
            servesNode = "weatherCheck",
            summary = "8월 12–15일 서울 흐림, 강릉 소나기 예보",
        )
    ),
    preferredDensity = Density.STANDARD,
    allowedModalities = setOf(Modality.VISUAL, Modality.SPEECH),
    confidence = 0.72,
    expiresAt = "2026-12-31T00:00:00+09:00",
)

/**
 * 사용자가 직접 쓰는 자리. society의 `messageCompose`·`evaluationForm` 대역이다.
 *
 * 보관 여부는 계획이 선언한다 — 평가 양식은 보관하지 않으므로 리스 만료가 곧 유실이고,
 * 렌더러는 그 사실을 상시 표시하고 만료 전에 미리 알린다.
 */
private fun Session.composeProposal() = IntentProposal(
    proposalId = "demo-compose",
    taskId = TASK_ID,
    agentId = "society.channel",
    trustTier = "domain",
    components = listOf(
        ProposalComponent(
            role = composeRole(),
            contentRef = "artifact://society/channel/42/draft",
            actions = listOf("send"),
            privacy = "personal",
            label = if (context.evaluationForm) "평가 작성" else "메시지 작성",
            // 저장된 초안을 그대로 돌려준다 — 돌아온 사용자가 이어 쓰는 자리다
            summary = drafts[composeRole()],
            compose = if (context.evaluationForm) DraftPolicy.NOT_PERSISTED else DraftPolicy.PERSISTED,
            // 입력 영역은 에이전트의 추정이 아니다 (society 요청서 §2)
            factual = true,
            actionLabels = mapOf("send" to "보내기"),
        )
    ),
    preferredDensity = Density.STANDARD,
    allowedModalities = setOf(Modality.VISUAL, Modality.SPEECH),
    confidence = 1.0,
    expiresAt = "2026-12-31T00:00:00+09:00",
)

/** Agent Fusion을 실제로 태운다 — 제안이 하나여도 같은 경로를 지난다. */
private fun Session.fusedProposal(): AgentFusion.Result {
    val channel = channelOf(context.channelId)
    // 날씨는 여행 채널에만 얹는다 — 길드 공지 옆의 강릉 소나기는 맥락이 아니라 소음이다
    val extras = if (channel.channelId == "ch.society") listOf(weatherProposal()) else emptyList()
    return fusion.fuse(listOf(channelProposal(channel)) + extras + composeProposal())
}

/** 같은 작업을 웹과 워치 두 표면에 동시에 배치한다. */
private fun Session.distributeNow(): Distribution = planner.distribute(
    policy,
    planRequest(),
    listOf(DeviceView(WEB_DEVICE, "web"), DeviceView(WATCH_DEVICE, "watch")),
    interactiveDevice = if (webGrant() == Grant.INTERACTIVE) WEB_DEVICE else PHONE_DEVICE,
)

/**
 * 등급·부담 파티 조회의 **대역**이다. 정본이 아니다.
 *
 * 진짜 값은 ANS(등급)와 society(부담 파티)가 낸다. 표시 문자열을 계획에 싣는 자리는
 * Hub이고 Hub가 어디 서는지는 `ADR-1`이므로, 그때까지 여기 적힌 한글 라벨은
 * **society가 낼 값을 흉내 낸 것**이다 — 시작 로그가 그 사실을 알린다.
 *
 * 제안에 담지 않고 여기 두는 이유는 하나다: 자기 등급을 자기가 선언하는 필드를
 * 만들지 않는다(카드 규격 §4). `travelProposal()`이 이 값을 실어 보낼 수 있으면
 * 에이전트가 스스로 공인을 주장할 수 있다는 뜻이 된다.
 *
 * **모양을 지킬 것 — 이 표는 에이전트 id로 찾는 표이지 `value → label` 표가 아니다.**
 * `"certified"`와 `"공인"`이 나란히 반복되므로 둘을 매핑으로 뽑아내고 싶어지는데,
 * 그 순간 **표가 Hub로 옮겨간 것**이 되어 `V-4` 위반이다(`Q6` 회신). Hub는 라벨을
 * **나르는 자리이지 만드는 자리가 아니다** — 여기 짝지어 적힌 것은 society가 등급과
 * 표시 문자열을 **한 덩어리로 낸다**는 사실의 재현이지, 등급에서 이름을 얻는 규칙이
 * 아니다. 진짜 Hub도 society의 산출을 받아 옮기기만 한다.
 */
private fun demoAttribution(): Map<String, AgentAttribution> {
    // 조회 시점이 곧 판정 시점이다 — 계획마다 새로 뜨는 것이 실제 동작에 가깝다.
    val now = java.time.OffsetDateTime.now().withNano(0).toString()
    val solo = BearingParty("party:solo.demo", "내 계정")
    return mapOf(
        "mentor.travel" to AgentAttribution(AgentTier("certified", "공인", now), solo),
        // 두 값이 화면에서 어떻게 다른지 보이도록 하나는 등록으로 둔다
        "weather.advisor" to AgentAttribution(AgentTier("registered", "등록", now), solo),
        "afo.advisor" to AgentAttribution(AgentTier("registered", "등록", now), solo),
        "ethos.advisor" to AgentAttribution(
            AgentTier("certified", "공인", now),
            BearingParty("party:channel.42", "채널 42"),
        ),
        "society.channel" to AgentAttribution(
            AgentTier("certified", "공인", now),
            BearingParty("party:channel.42", "채널 42"),
        ),
    )
}

private fun Session.planRequest(): PlanRequest = run {
    PlanRequest(
        taskId = TASK_ID,
        stateVersion = 12,
        taskRisk = if (context.highRisk) "high" else "low",
        activeNode = if (context.checkingWeather) "weatherCheck" else "itineraryReview",
        proposal = fusedProposal().proposal!!,
        target = DeviceView(WEB_DEVICE, "web"),
        attribution = demoAttribution(),
        facts = buildList {
            if (context.walking) {
                add(
                    ContextFactView(
                        "cf-mob", "mobility", "walking", if (context.uncertain) 0.55 else 0.86,
                        sources = listOf("watch.imu"), sensitivity = "behavioral",
                    )
                )
            }
            if (context.bystander) {
                add(
                    ContextFactView(
                        "cf-soc", "socialContext", "bystanderPresent", 0.9,
                        sources = listOf("glasses.camera"), sensitivity = "social",
                    )
                )
            }
            if (context.eyesBusy) {
                add(
                    ContextFactView(
                        "cf-gaze", "gazeAvailability", "unavailable", 0.9,
                        sources = listOf("glasses.eyetracker"), sensitivity = "biometric",
                    )
                )
            }
            if (context.loud) {
                add(
                    ContextFactView(
                        "cf-noise", "noiseLevel", "loud", 0.8,
                        sources = listOf("watch.mic"), sensitivity = "environmental",
                    )
                )
            }
            // 둘은 같은 kind라 하나만 실린다. 규칙 표가 먼저 맞는 것을 쓰므로
            // 여기서 갈라야 «손을 못 쓴다»가 «한 손»에 가려지지 않는다.
            if (context.noHands) {
                add(
                    ContextFactView(
                        "cf-hand", "handAvailability", "none", 0.9,
                        sources = listOf("watch.imu"), sensitivity = "behavioral",
                    )
                )
            } else if (context.oneHand) {
                add(
                    ContextFactView(
                        "cf-hand", "handAvailability", "oneHand", 0.9,
                        sources = listOf("watch.imu"), sensitivity = "behavioral",
                    )
                )
            }
        },
        userSettings = buildMap {
            put("layoutStabilityLock", context.layoutLock)
            // 사용자가 정했으면 상황 추정보다 앞선다 — 없으면 아예 넣지 않는다
            if (context.bigTargets) put("targetSize", "large")
            // 계약의 adaptationLevel 어휘를 그대로 쓴다 — 기본은 가변이므로 넣지 않는다
            if (context.fixedLayout) put("adaptation", "fixed")
        },
        trigger = if (context.walking) "context:mobility" else "demo:init",
        // 되돌릴 자리의 실제 id. 이 토큰으로 돌아온다.
        snapshotRef = currentRevertToken(),
    )
}

fun main() {
    val port = System.getProperty("slime.port")?.toIntOrNull() ?: 8080
    val webDist = System.getProperty("slime.webdist")
        ?: "renderer-web/build/dist/js/productionExecutable"

    embeddedServer(Netty, port = port) { slimeHub(webDist) }.start(wait = true)
}

/**
 * Hub 모듈. `main()`과 통합 테스트가 공유한다 —
 * 테스트가 실제 채널 프로토콜을 그대로 구동하도록 하기 위해 분리했다.
 *
 * @param webDist 정적 산출물 경로. null이거나 없는 경로면 정적 서빙을 생략한다.
 */
fun Application.slimeHub(webDist: String?) {
    val appLog = log // routing 블록 안에서는 Application 수신자가 가려진다
    install(WebSockets)
    routing {
        // **서브프로토콜을 골라 돌려준다.** 렌더러가 `["bearer", <token>]`을 보내는데
        // 서버가 하나도 고르지 않으면 **브라우저가 연결을 실패시킨다**(RFC 6455).
        // 이 대역은 토큰을 **검사하지 않는다** — 검사는 society Hub의 일이고,
        // 여기서 흉내 내면 대역이 진짜인 척하게 된다.
        webSocket("/channel", protocol = "bearer") {
            val session = Session()
            suspend fun push(envelope: Envelope) = send(Frame.Text(EnvelopeCodec.encode(envelope)))

            // 렌더 컨텍스트(grant·승인 상태)는 항상 계획보다 먼저 보낸다 —
            // 렌더러가 최신 컨텍스트로 계획을 그리도록 순서를 고정한다.
            suspend fun pushRenderContext() {
                push(
                    Envelope(
                        id = session.nextId("ctx"),
                        type = "slime.render.context",
                        source = "hub.continuity",
                        taskId = TASK_ID,
                        data = buildJsonObject {
                            put("grant", JsonPrimitive(session.webGrant().name.lowercase()))
                            put("confirmed", JsonPrimitive(session.context.confirmed))
                            // 렌더러가 같은 DraftCheckpoint 함수로 저장·경고 시점을 판단한다
                            put("leaseUntil", JsonPrimitive(session.leaseUntil))
                            // 데모 전용: 되돌린 뒤 토글이 실제 맥락과 어긋나면
                            // 화면이 사실과 다른 것을 말하게 된다. 프로덕션에서는
                            // 맥락이 센서에서 오므로 이 되먹임이 필요 없다.
                            put("demoContext", buildJsonObject {
                                val c = session.context
                                put("walking", JsonPrimitive(c.walking))
                                put("uncertain", JsonPrimitive(c.uncertain))
                                put("bystander", JsonPrimitive(c.bystander))
                                put("oneHand", JsonPrimitive(c.oneHand))
                                put("noHands", JsonPrimitive(c.noHands))
                                put("eyesBusy", JsonPrimitive(c.eyesBusy))
                                put("loud", JsonPrimitive(c.loud))
                                put("checkingWeather", JsonPrimitive(c.checkingWeather))
                                put("highRisk", JsonPrimitive(c.highRisk))
                                put("layoutLock", JsonPrimitive(c.layoutLock))
                                put("evaluationForm", JsonPrimitive(c.evaluationForm))
                                put("bigTargets", JsonPrimitive(c.bigTargets))
                                put("fixedLayout", JsonPrimitive(c.fixedLayout))
                            })
                            session.focusToRestore?.let { put("restoreFocus", JsonPrimitive(it)) }
                        },
                    )
                )
                session.focusToRestore = null // 복귀 지시는 한 번만
            }

            suspend fun pushPlan() {
                val distribution = session.distributeNow()
                // 배치 사실을 먼저 알리고, 기기별 계획을 각각 보낸다
                push(
                    Envelope(
                        id = session.nextId("dist"),
                        type = "slime.ui-distribution",
                        source = "hub.variant-planner",
                        taskId = TASK_ID,
                        stateVersion = distribution.stateVersion,
                        data = PlanJson.toJson(distribution),
                    )
                )
                for (assignment in distribution.assignments) {
                    when (val outcome = assignment.outcome) {
                        is PlanOutcome.Planned -> {
                            val json = PlanJson.toJson(outcome.plan)
                            if (assignment.device.deviceRef == WEB_DEVICE) {
                                session.previousPlan = session.currentPlan
                                session.currentPlan = json
                                session.previousPlanId = outcome.plan.planId
                            }
                            push(
                                Envelope(
                                    id = session.nextId("plan"),
                                    type = "slime.ui-plan",
                                    source = "hub.variant-planner",
                                    taskId = TASK_ID,
                                    stateVersion = outcome.plan.stateVersion,
                                    data = json,
                                )
                            )
                        }
                        is PlanOutcome.Blocked -> push(
                            Envelope(
                                id = session.nextId("blocked"),
                                type = "slime.ui-blocked",
                                source = "hub.policy-gate",
                                taskId = TASK_ID,
                                data = buildJsonObject {
                                    put("device", JsonPrimitive(assignment.device.deviceRef))
                                    put("explanations", JsonPrimitive(outcome.explanations.joinToString(" / ")))
                                },
                            )
                        )
                    }
                }
            }

            /**
             * 연결된 채널 목록 = 메뉴. **계획이 아니다.**
             *
             * 셸은 `UIPlan` 계약 밖이므로(회신 §1) 계획 봉투로 싣지 않는다 —
             * `taskId`도 `revertToken`도 없는 것을 계획이라 부르면 방어선이
             * 지키는 것이 형식만 남는다. 채널 프로토콜의 봉투 하나로 보내고
             * **계약 스키마는 늘지 않는다.**
             */
            suspend fun pushChannels() {
                push(
                    Envelope(
                        id = session.nextId("chan"),
                        type = "slime.channel.list",
                        source = "hub.society",
                        taskId = TASK_ID,
                        data = buildJsonObject {
                            put("selected", JsonPrimitive(session.context.channelId))
                            put("channels", kotlinx.serialization.json.buildJsonArray {
                                DEMO_CHANNELS.forEach { c ->
                                    add(buildJsonObject {
                                        put("channelId", JsonPrimitive(c.channelId))
                                        put("kind", JsonPrimitive(c.kind))
                                        put("label", JsonPrimitive(c.label))
                                    })
                                }
                            })
                        },
                    )
                )
            }

            pushRenderContext()
            pushChannels()
            pushPlan()

            for (frame in incoming) {
                if (frame !is Frame.Text) continue
                val envelope = runCatching { EnvelopeCodec.decode(frame.readText()) }.getOrNull()
                    ?: continue
                val data = envelope.data as? JsonObject
                when (envelope.type) {
                    "slime.channel.select" -> {
                        // 메뉴를 고른 것은 사용자의 이동이지 자동 적응이 아니다.
                        // 그래도 되돌릴 자리는 박는다 — 채널이 스냅샷 안에 있으므로
                        // "원래대로"가 고르기 전 화면으로 돌아간다.
                        val picked = data?.str("channelId")
                        if (picked == null || picked == session.context.channelId) continue
                        session.mark()
                        session.context = session.context.copy(
                            channelId = channelOf(picked).channelId,
                            confirmed = false,
                        )
                    }
                    "slime.context.fact" -> {
                        // 바꾸기 전 상태를 되돌릴 자리로 박는다 — 이 계획의 revertToken이 된다
                        session.mark()
                        var c = session.context.copy(confirmed = false)
                        data?.bool("walking")?.let { c = c.copy(walking = it) }
                        data?.bool("uncertain")?.let { c = c.copy(uncertain = it) }
                        data?.bool("bystander")?.let { c = c.copy(bystander = it) }
                        data?.bool("oneHand")?.let { c = c.copy(oneHand = it) }
                        data?.bool("noHands")?.let { c = c.copy(noHands = it) }
                        data?.bool("eyesBusy")?.let { c = c.copy(eyesBusy = it) }
                        data?.bool("loud")?.let { c = c.copy(loud = it) }
                        data?.bool("checkingWeather")?.let { c = c.copy(checkingWeather = it) }
                        session.context = c
                    }
                    "slime.user.setting" -> {
                        session.mark()
                        var c = session.context
                        data?.bool("highRisk")?.let { c = c.copy(highRisk = it, confirmed = false) }
                        data?.bool("layoutLock")?.let { c = c.copy(layoutLock = it) }
                        data?.bool("evaluationForm")?.let { c = c.copy(evaluationForm = it) }
                        data?.bool("bigTargets")?.let { c = c.copy(bigTargets = it) }
                        data?.bool("fixedLayout")?.let { c = c.copy(fixedLayout = it) }
                        session.context = c
                        // 소유권 이전은 맥락이 아니다 — 되돌리기 대상에 넣지 않는다
                        data?.bool("observing")?.let { session.setObserving(it) }
                    }
                    "slime.render.focus" -> {
                        session.reportedFocus = data?.str("componentId")
                        continue // 초점 보고만으로 다시 계획하지 않는다
                    }
                    "slime.continuity.heartbeat" -> {
                        session.renewLease()
                        // 리스만 갱신한다. 계획을 다시 밀면 10초마다 화면이 새로 그려져
                        // 쓰던 자리가 흔들린다 — 하트비트는 화면에 대한 사건이 아니다.
                        pushRenderContext()
                        continue
                    }
                    "slime.draft.checkpoint" -> {
                        val componentId = data?.str("componentId")
                        val text = data?.str("text")
                        // upsert만 한다. 이력을 남기지 않고, 감사·이벤트 스트림에도 싣지 않는다.
                        if (componentId != null && text != null) session.drafts[componentId] = text
                        // 저장했다고 화면을 다시 그리면 타이핑 중에 입력란이 갈린다
                        continue
                    }
                    "slime.user.action" -> {
                        // 보낸 글은 더 이상 초안이 아니다 — 즉시 지운다 (요청서 §1.1)
                        if (data?.str("actionId") == "act.send") {
                            session.drafts.remove(session.composeRole())
                        } else continue
                    }
                    "slime.user.override" -> when (data?.str("action")) {
                        "confirm" -> session.context = session.context.copy(confirmed = true)
                        "takeover" -> session.setObserving(false)
                        "undo" -> {
                            // 토큰이 가리키는 자리로 돌아간다. 어떤 맥락이 화면을 바꿨든
                            // 같은 경로로 되돌아온다 — 특정 플래그를 짚어 되돌리지 않는다.
                            val token = data.str("revertToken")
                            if (!session.revertTo(token)) {
                                appLog.warn("되돌릴 수 없는 토큰: $token (직전 하나만 유지한다)")
                                continue
                            }
                            // 되돌린 자리도 다시 되돌릴 수 있어야 한다
                            session.mark()
                        }
                    }
                    else -> continue
                }
                pushRenderContext()
                // 채널은 스냅샷 안에 있다 — "원래대로"가 고르기 전 채널로 돌아가면
                // 메뉴의 선택 표시도 함께 돌아와야 화면이 사실을 말한다.
                pushChannels()
                pushPlan()
            }
        }
        // 하네스에 넣은 라벨이 정본처럼 굳으면, 나중에 society가 다른 말을 낼 때
        // 이미 여기 적힌 말로 화면을 본 사람들이 생긴다. 매번 알린다.
        appLog.warn(
            "등급·부담 파티 라벨은 하네스 값이다 — 정본은 ANS(등급)와 society(부담 파티)가 " +
                "내고, 계획에 싣는 자리는 ADR-1이 정해지는 Hub다"
        )
        val dist = webDist?.let(::File)
        if (dist != null && dist.isDirectory) {
            staticFiles("/", dist)
            appLog.info("정적 산출물: ${dist.absolutePath}")
        } else if (dist != null) {
            // 조용히 넘어가면 배포한 사람은 빈 404만 보고 원인을 알 수 없다.
            // 채널은 살아 있으므로 서버를 세우지는 않는다 — 렌더러만 못 받는 상태다.
            appLog.warn(
                "정적 산출물이 없다: ${dist.absolutePath} — " +
                    "채널(/channel)은 동작하지만 페이지는 404다. " +
                    "-Dslime.webdist=로 jsBrowserDistribution 산출물 경로를 지정할 것"
            )
        }
    }
}

private fun JsonObject.bool(key: String): Boolean? =
    runCatching { this[key]?.jsonPrimitive?.content?.toBooleanStrictOrNull() }.getOrNull()

private fun JsonObject.str(key: String): String? =
    runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()
