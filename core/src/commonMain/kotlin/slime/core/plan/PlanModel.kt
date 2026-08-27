package slime.core.plan

import slime.core.continuity.DraftPolicy
import slime.core.policy.Verdict

/** contracts/ui-intent-proposal.schema.json의 도메인 표현 (Planner 입력). */
data class IntentProposal(
    val proposalId: String,
    val taskId: String,
    val agentId: String,
    val trustTier: String,
    val components: List<ProposalComponent>,
    val preferredDensity: Density = Density.STANDARD,
    /** 이 작업을 전달해도 되는 수단. 여기 없는 수단으로는 바꾸지 않는다. */
    val allowedModalities: Set<Modality> = setOf(Modality.VISUAL),
    val mustShow: List<String> = emptyList(),
    val mustNotExpose: List<String> = emptyList(),
    val requiresConfirmation: Boolean = false,
    val confidence: Double,
    val expiresAt: String,
)

/**
 * 삽입할 화면 조각의 자리.
 *
 * **높이를 선언으로 받는 이유** — 교차 오리진 프레임은 자기 높이를 부모에게 알릴 수
 * 없다. `postMessage` 왕복을 만들면 에이전트가 그 규약까지 구현해야 하고, 그것은
 * «있는 웹사이트를 그대로 쓴다»는 이 기능의 이유와 어긋난다.
 */
/**
 * 그림 하나로 보이는 자리.
 *
 * **프레임을 들일 수 없을 때의 착지점이다.** 스크립트도 자격도 오리진도 없이
 * «무엇이 있는지»만 보인다 — 그 대신 **입력을 받지 못하므로 출력에만 쓴다.**
 *
 * `src`는 data URI다. 주소를 두면 브라우저가 다시 부르는데 **그 요청에는 자격이
 * 실리지 않아** 사용자별 그림이 열리지 않는다.
 */
data class ImageSurface(
    val src: String,
    /** 그림이 못 뜰 때 읽히는 말. **화면 읽기에는 이것이 전부다** */
    val alt: String,
)

data class EmbedSurface(
    val url: String,
    val height: Int? = null,
)

data class ProposalComponent(
    val role: String,
    val contentRef: String,
    val actions: List<String> = emptyList(),
    val risk: String = "low",
    val privacy: String = "personal",
    /** 사람이 읽는 이름. 생략하면 role을 쓴다. */
    val label: String? = null,
    /** 한 줄 요약. 어느 밀도에서든 보인다. */
    val summary: String? = null,
    /** 상세 내용. 요약 밀도에서는 접어 두고 요청 시에만 편다 (ProgressiveReveal). */
    val details: List<String> = emptyList(),
    /** 행동 ID → 사람이 읽는 이름. 생략한 행동은 행동 ID를 쓴다. */
    val actionLabels: Map<String, String> = emptyMap(),
    /** 이 조각을 낸 에이전트. Agent Fusion이 채운다 — 감사에서 제안자를 가릴 수 있어야 한다. */
    val sourceAgent: String? = null,
    /**
     * 이 조각의 신뢰도. 에이전트 응답처럼 추정이 섞인 내용에 붙인다.
     * 생략하면 제안 전체의 confidence를 쓴다.
     */
    val confidence: Double? = null,
    /**
     * 확정 사실임을 선언한다. 시스템 공지처럼 추정이 아닌 내용은 신뢰 표기가
     * 오히려 의미를 흐리므로, 이 선언이 있으면 표기를 요구하지 않는다.
     */
    val factual: Boolean = false,
    /**
     * 이 조각이 사용자가 직접 쓰는 작성 영역임을 선언하고, 미전송 입력의 처리를 정한다.
     *
     * 작성 영역은 SemanticAction이 아니다 — 행동 하나가 아니라 입력을 받는 자리이며,
     * 전송·첨부는 별도의 SemanticAction으로 분리한다.
     */
    val compose: DraftPolicy? = null,
    /**
     * 이 조각의 행동을 **제안자가 실행할 수 없다**는 선언.
     *
     * 배포 표면(호스트)이 대신 실행한다 — 상대의 자격이 필요한 일이 그 예이고,
     * 그 자격이 어디서 오는지는 배포마다 다르다. **계획기도 렌더러도 왜인지
     * 모른다.** 아는 것은 «어디로 보낼지»뿐이다.
     */
    val byHost: Boolean = false,
    /**
     * 이 조각을 **에이전트 자신의 화면 조각으로** 보일 수 있다는 선언.
     *
     * **«보인다»가 아니라 «보일 수 있다»다.** 그 안은 계획이 통제하지 못한다 —
     * 밀도 적응도, 가림도, 음성 대체도, 확인 관문도 적용되지 않는다. 그래서
     * **들일지는 계획이 정한다**: 웹에서만 들이고 워치·글래스에서는 무시하고
     * 글로 보인다. 안을 통제하지 못하니 **들일지 말지를** 통제한다.
     */
    val embed: EmbedSurface? = null,
    /** 프레임을 들일 수 없을 때 대신 보일 그림. **출력에만 쓴다** */
    val image: ImageSurface? = null,
    /**
     * 이 조각이 섬기는 작업 단계(Task Graph 노드).
     *
     * 자리가 모자랄 때 무엇을 남길지는 **지금 하려는 일**이 정한다.
     * 선언하지 않으면 특정 단계에 매이지 않는 조각으로 본다.
     */
    val servesNode: String? = null,
)

enum class Density(val wire: String) {
    SUMMARY("summary"), STANDARD("standard"), DETAIL("detail");
}

/**
 * 조작 목표의 최소 크기. 입력 정밀도 축의 산출이다.
 *
 * 밀도가 "얼마나 보여줄까"라면 이것은 "얼마나 정확히 누를 수 있다고 볼까"다.
 * 실제 치수는 렌더러가 표면에 맞게 정한다 — 계획은 등급만 정한다.
 */
enum class TargetSize(val wire: String) {
    STANDARD("standard"), LARGE("large");
}

/** 출력 수단. contracts/common.schema.json의 modality와 같은 어휘. */
enum class Modality(val wire: String) {
    VISUAL("visual"), SPEECH("speech"), AUDIO("audio"), HAPTIC("haptic");

    companion object {
        /** 계약의 값들. `PlanGuard`가 모르는 값이 화면에 새는 것을 여기서 막는다. */
        val WIRE_VALUES: Set<String> = entries.map { it.wire }.toSet()
    }
}

/** 계획 대상 디바이스의 최소 뷰. Capability Registry의 M2 축약형. */
data class DeviceView(val deviceRef: String, val surface: String)

/**
 * 에이전트의 ANS 공인 등급 (K-1).
 *
 * 세 값이 함께여야 성립한다. 저장된 등급은 실제 등급이 아니므로(ANS 규격 §5.3),
 * 판정 시점 없이 등급만 나르면 만료된 공인이 화면에서 계속 공인이다.
 *
 * [label]은 화면에 그대로 나가는 문자열이고 **여기서 만들지 않는다** — 사용자 언어의
 * 정본은 society가 낸다(V-4). 렌더러가 `certified → 공인` 표를 들면 표를 든 표면이
 * 늘어날 때마다 같은 에이전트가 화면마다 다르게 불린다.
 */
data class AgentTier(val value: String, val label: String, val evaluatedAt: String) {
    companion object {
        /** 계약이 고정한 열거. 모르는 값이 화면에 그대로 새지 않게 방어선이 이것을 본다. */
        val VALUES: Set<String> = setOf("registered", "certified")
    }
}

/** 이 조각의 비용을 지는 파티 (G-8). society가 정해 실어 보낸다. */
data class BearingParty(val partyId: String, val label: String)

/**
 * Hub가 에이전트 id로 찾아 붙이는 표시 사실.
 *
 * **제안에 담기지 않는다.** 자기 등급을 자기가 선언하는 필드를 만들지 않는 것과 같은
 * 이유다(카드 규격 §4) — 등급은 ANS가, 부담 파티는 society가 판정한다.
 */
data class AgentAttribution(val tier: AgentTier, val bearingParty: BearingParty)

data class ContextFactView(
    val factId: String,
    val kind: String,
    val value: Any?,
    val confidence: Double,
    /** 이 추정을 만든 센서. 사용자에게 무엇이 관찰되고 있는지 밝히는 근거다. */
    val sources: List<String> = emptyList(),
    val sensitivity: String = "environmental",
)

/**
 * 이 계획이 근거로 삼은 센싱 (제안서 §프라이버시 원칙).
 *
 * 화면 형태를 바꿨는지와 무관하게, **수집·사용했다면 밝힌다**.
 * (형태를 바꿨을 때만 붙는 ConfidenceBadge와는 목적이 다르다.)
 */
data class SensingDisclosure(
    val kind: String,
    val sources: List<String>,
    val sensitivity: String,
)

data class PlanRequest(
    val taskId: String,
    val stateVersion: Long,
    val taskRisk: String,
    /** 사용자가 지금 있는 작업 단계. 조각의 우선순위를 정한다. */
    val activeNode: String? = null,
    val proposal: IntentProposal,
    val target: DeviceView,
    val facts: List<ContextFactView> = emptyList(),
    /** 에이전트 id → 등급·부담 파티. Hub가 채운다 (제안이 아니라 조회의 산출이다). */
    val attribution: Map<String, AgentAttribution> = emptyMap(),
    val userSettings: Map<String, Any?> = emptyMap(),
    val emergencyActive: Boolean = false,
    val trigger: String,
    val snapshotRef: String,
)

/** contracts/ui-plan.schema.json의 도메인 표현 (Planner 출력). */
data class UiPlan(
    val planId: String,
    val taskId: String,
    val stateVersion: Long,
    val contextFactIds: List<String>,
    val target: String,
    /** 이 계획의 주 전달 수단. 시각이 아니어도 시각 표현은 함께 유지된다. */
    val modality: Modality = Modality.VISUAL,
    val components: List<PlanComponent>,
    val trigger: String,
    val explanation: String,
    val revertToken: String,
    val minHoldMs: Int,
    val gateVersion: String,
    val verdict: Verdict,
    /**
     * 확인 관문을 **어느 채널로 되읽는가** (`nontouch-input.md` §2.1).
     * `verdict = REQUIRE_CONFIRMATION`일 때만 뜻이 있다.
     *
     * **확인 수단이 실행 수단과 같으면 확인이 아니다.** 음성으로 오인식된 명령을
     * 음성으로 되읽어 주면 소음·억양·동음이의라는 **원인이 확인 단계에서도 그대로
     * 작동한다** — 두 번 물어 두 번 잘못 알아듣는 것은 한 번 잘못 아는 것보다
     * **나쁘다**(사용자가 확인했다는 기록이 남는다).
     *
     * **관문과 같은 층에 둔다.** 관문은 계획 하나에 하나 뜨므로 되읽기 채널도 하나다 —
     * 조각마다 다른 채널을 말하면 화면이 무엇으로 되읽을지 고를 수 없다.
     *
     * 되읽기 채널이지 **응답 채널이 아니다.** 응답은 손을 못 쓰는 한 음성뿐이고
     * (§2.4 *"진동은 절반만 닫는다"*), 나머지 절반은 §2.2(명시적 긍정만 통과)가 멘다.
     */
    val confirmVia: Modality? = null,
    val auditRef: String,
    val sensing: List<SensingDisclosure> = emptyList(),
)

data class PlanComponent(
    val componentId: String,
    val pattern: String,
    val density: Density? = null,
    val implementation: String? = null,
    /** 작성 영역의 미전송 입력 처리. implementation=composeField이면 반드시 있다. */
    val draft: DraftPolicy? = null,
    /**
     * `implementation=embeddedSurface`일 때 들일 자리. 그 밖에는 없다.
     *
     * **계획이 «들이기로 정한 것»만 여기 실린다** — 제안에 선언이 있어도 표면이
     * 맞지 않으면 싣지 않는다. 그래야 렌더러가 «있으면 들인다»로 단순해진다.
     */
    val embed: EmbedSurface? = null,
    /**
     * `implementation=imageSurface`일 때 보일 그림. 그 밖에는 없다.
     *
     * 계획이 «보이기로 정한 것»만 실린다 — 프레임을 들일 수 있으면 그쪽이 낫고,
     * 그림은 **입력을 받지 못하므로** 착지점이다.
     */
    val image: ImageSurface? = null,
    val actionId: String? = null,
    /** 조작 목표의 최소 크기. 상황이 정밀도를 깎았을 때만 STANDARD 밖으로 나간다. */
    val targetSize: TargetSize? = null,
    val risk: String? = null,
    /** 이 조각을 낸 에이전트. 신뢰 표기·등급·부담 파티 강제의 판단 근거가 된다. */
    val sourceAgent: String? = null,
    /** 에이전트의 공인 등급과 판정 시점 (K-1). sourceAgent가 있으면 반드시 있다. */
    val agentTier: AgentTier? = null,
    /** 이 조각의 비용을 지는 파티 (G-8). sourceAgent가 있으면 반드시 있다. */
    val bearingParty: BearingParty? = null,
    /** 확정 사실 선언 — 추정이 아니므로 신뢰 표기를 요구하지 않는다. */
    val factual: Boolean = false,
    /**
     * 이 컴포넌트가 표시할 실제 텍스트.
     *
     * 가려진 컴포넌트(PrivacyVeil)에는 **비어 있어야 한다** — 가림은 화면에서 숨기는 것이
     * 아니라 내용을 기기로 보내지 않는 것이다.
     */
    val text: List<String> = emptyList(),
    /** ConfidenceBadge가 표시하는 추정 신뢰도(0~1). 추정 기반 컴포넌트에만 있다. */
    val confidence: Double? = null,
    val accessibility: Accessibility? = null,
)

/**
 * 표현 형태와 분리된 의미 정보 (HIG §10).
 *
 * 버튼이든 음성 명령이든 공간 라벨이든 같은 이름·설명을 갖는다.
 * 렌더러는 이 값을 보조 기술에 그대로 전달해야 한다.
 */
data class Accessibility(val name: String, val description: String? = null)

sealed class PlanOutcome {
    /** 렌더러로 전달 가능한 계획. verdict는 ALLOW(즉시 적용) 또는 REQUIRE_CONFIRMATION(Propose 경로). */
    data class Planned(val plan: UiPlan) : PlanOutcome()

    /** 모든 후보가 차단됨 — 기존 UI 유지 (상태 머신의 Blocked). deny 전체가 감사 대상. */
    data class Blocked(
        val gateVersion: String,
        val deniedBy: Map<String, String?>,
        val explanations: List<String>,
    ) : PlanOutcome()
}
