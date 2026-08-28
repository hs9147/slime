package slime.renderer.web

import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.w3c.dom.CustomEvent
import org.w3c.dom.CustomEventInit
import org.w3c.dom.HTMLDetailsElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLTextAreaElement
import slime.core.bus.Envelope
import slime.core.channel.ChannelState
import slime.core.channel.EnvelopeChannel
import slime.core.continuity.DraftCheckpoint
import slime.core.continuity.DraftPolicy
import slime.core.plan.FocusContinuity

/**
 * 웹 렌더러 진입점.
 *
 * 렌더러는 계획을 세우지 않는다 — Hub가 정책 게이트를 통과시킨 UIPlan을 채널로
 * 수신해 그리고, 사용자 입력은 봉투로 되돌려 보낸다 (아키텍처 §3 데이터 흐름).
 */
private const val DEVICE = "device:web.a"
private const val WATCH_DEVICE = "device:watch.a"

private object ClientState {
    var grant: String = "observe"      // Hub의 render.context가 도착하기 전까지는 보수적으로
    var confirmed: Boolean = false
    var connected: Boolean = false
    /** Hub가 인계 토큰으로 돌려준 초점 — 다음 렌더에서 한 번 사용한다. */
    var pendingFocus: String? = null
    var lastReportedFocus: String? = null
    /** 렌더러가 스스로 초점을 옮기는 중 — 사용자가 이동한 것이 아니므로 보고하지 않는다. */
    var restoringFocus: Boolean = false
    var currentPlan: JsonObject? = null
    /**
     * 이 방에 오간 말. **계획과 따로 산다** — 계획은 «지금 무엇을 할 수 있는가»이고
     * 말은 그것과 무관하게 쌓인다. 방을 바꾸면 비운다.
     */
    var chatLines: MutableList<ChatShell.Line> = mutableListOf()
    /** 이 방에 말할 상대가 있는가. Hub의 메뉴가 `ansName`으로 알려 준다. */
    var chatEnabled: Boolean = false
    /**
     * 이력을 펴 두었는가. **다시 그려도 그대로 둔다** — 말이 올 때마다 접힘이
     * 풀리면 접은 사람의 뜻이 매번 무시된다.
     */
    var chatOpen: Boolean = true
    /** 같은 작업이 배치된 다른 표면의 계획. 이 기기의 것과 섞이지 않게 따로 둔다. */
    var watchPlan: JsonObject? = null
    var seq: Int = 0
    fun nextId(prefix: String) = "web-$prefix-${++seq}"

    /** Hub가 알려 준 현재 리스 만료 시각. 없으면 이 기기가 작업을 쥐고 있지 않다. */
    var leaseUntil: Double? = null
    /** 하트비트를 멈춘 상태 — 백그라운드 탭을 재현하는 데모 스위치. */
    var heartbeatPaused: Boolean = false

    /** 작성 영역의 로컬 상태. 서버 사본보다 항상 새롭다. */
    var draftComponentId: String? = null
    var draftPolicy: DraftPolicy = DraftPolicy.PERSISTED
    var draftText: String? = null
    var lastEditAt: Double = 0.0
    var lastFlushAt: Double = 0.0
    var lossWarned: Boolean = false

    /** 마지막으로 낭독한 계획. 재렌더마다 다시 읽으면 소음이다. */
    var spokenPlanId: String? = null

    /** 마지막으로 진동한 계획. 낭독과 같은 이유로 한 번만 울린다. */
    var vibratedPlanId: String? = null

    /**
     * 듣고 있는 `SpeechRecognition` 인스턴스. null이면 **마이크가 닫혀 있다** —
     * 이 필드가 곧 `nontouch-input.md` §1이 말한 경계다.
     *
     * `dynamic`이 아니라 `Any?`로 둔다 — `dynamic` 필드는 `!= null` 비교마저
     * dynamic 연산이 되어 타입 추론이 깨진다. 쓸 때만 `asDynamic()`한다.
     */
    var recognition: Any? = null
    /** 이 기기에서 음성 입력을 쓸 수 없다고 판정했다. 한 번 정해지면 다시 묻지 않는다. */
    var voiceUnavailable: Boolean = false

    /** 확인 되읽기를 이미 울린 계획. 재렌더마다 다시 울리면 그것이 소음이다. */
    var confirmVibratedPlanId: String? = null

    /** 연결된 채널 목록 = 메뉴. 계획이 아니므로 계획 상태와 따로 둔다. */
    var channels: JsonObject? = null

    /** 정책이 변경을 막았을 때의 설명. 화면은 그대로 두고 이것만 얹는다. */
    var blockedExplanation: String? = null

    /**
     * Hub가 요청을 거부한 사유. **정책 차단과 다른 사실이라 따로 둔다.**
     *
     * 종전에는 `slime.channel.error`를 받는 가지가 아예 없어 **사유가 조용히
     * 사라졌다** — 빈 메시지를 보내도 아무 일도 안 일어난 것처럼 보였다.
     */
    var channelError: String? = null
}

private lateinit var channel: EnvelopeChannel

private fun log(message: String) {
    val list = document.getElementById("log") ?: return
    val item = document.createElement("li")
    item.textContent = message
    list.insertBefore(item, list.firstChild)
    while (list.childElementCount > 40) list.lastElementChild?.let { list.removeChild(it) }
}

private fun setConnectionState(state: ChannelState) {
    val badge = document.getElementById("conn") as? HTMLElement ?: return
    badge.textContent = when (state) {
        ChannelState.OPEN -> "연결됨"
        ChannelState.CONNECTING -> "연결 중…"
        ChannelState.CLOSED -> "끊김 — 재접속 대기"
    }
    badge.className = "conn-${state.name.lowercase()}"
}

private fun send(type: String, data: JsonObject) {
    channel.send(
        Envelope(
            id = ClientState.nextId(type.substringAfterLast('.')),
            type = type,
            source = "renderer.web",
            taskId = "trip.plan.seoul",
            data = data,
        )
    )
}

private fun renderCurrent() {
    val app = document.getElementById("app") as? HTMLElement ?: return
    val plan = ClientState.currentPlan ?: return

    // 인계로 돌아온 자리가 있으면 그것을 쓰고, 없으면 지금 초점을 기억한다.
    // (기기를 떠나 있는 동안에는 이 기기의 activeElement가 자리를 알지 못한다)
    val previousFocus = ClientState.pendingFocus
        ?: (document.activeElement as? HTMLElement)?.getAttribute("data-component-id")
    ClientState.pendingFocus = null
    // 쓰던 자리는 컴포넌트 단위보다 정밀하다 — 다시 그린 뒤 글자 사이로 돌려놓는다
    val caret = (document.activeElement as? HTMLTextAreaElement)?.selectionStart

    val apply: () -> Unit = {
        app.innerHTML = HtmlRenderer.render(
            plan,
            RenderContext(
                DEVICE, ClientState.grant, ClientState.confirmed, ClientState.connected,
                draftLossImminent = ClientState.lossWarned,
                blockedExplanation = ClientState.blockedExplanation,
                channelError = ClientState.channelError,
            ),
        )
        nameForMorph(app, "a-")
        adoptComposeField(app)
        wire(app)
        restoreFocus(app, previousFocus)
        if (caret != null) {
            (document.activeElement as? HTMLTextAreaElement)?.setSelectionRange(caret, caret)
        }
    }
    morph(apply)
    // 첫 도착의 입장 연출은 한 번이다 — 이후의 변화는 형태 전환이 맡는다
    document.body?.classList?.add("slime-settled")
}

/**
 * 계획 사이 형태 전환.
 *
 * 계획이 바뀌면 화면이 다시 그려지는 것이 아니라 **흘러 옮겨간다** — 같은
 * 컴포넌트는 옛 자리에서 새 자리로 이동하고, 커진 버튼은 커지는 것이 보인다.
 * 움직임은 설명의 연장이다: explanation이 말로 하는 것을 눈으로 보여준다.
 *
 * 세 경우에는 전환 없이 즉시 그린다 — 사실이 움직임을 기다리지 않는다.
 *   · 사용자가 움직임을 줄여 달라고 했다 (표면 특성 1층 — 묻지 않고 따른다)
 *   · 브라우저가 View Transitions를 모른다 (기능이지 요구사항이 아니다)
 *   · 첫 도착이다 (옮겨올 옛 화면이 없다)
 */
private fun morph(apply: () -> Unit) {
    val reduced = window.matchMedia("(prefers-reduced-motion: reduce)").matches
    val supported = document.asDynamic().startViewTransition != null
    val first = document.body?.classList?.contains("slime-settled") != true
    if (reduced || !supported || first) {
        apply()
    } else {
        document.asDynamic().startViewTransition(apply)
    }
}

/**
 * 컴포넌트마다 view-transition-name을 붙인다 — 이 이름이 있어야 브라우저가
 * "같은 것이 옮겨갔다"를 알고 개별 morph를 만든다. 이름은 문서 안에서 유일해야
 * 하므로 면(prefix)을 붙이고, componentId의 CSS 밖 문자는 치환한다.
 */
private fun nameForMorph(root: HTMLElement, prefix: String) {
    root.querySelectorAll("[data-component-id]").asList().forEach { node ->
        val el = node as? HTMLElement ?: return@forEach
        val id = el.getAttribute("data-component-id") ?: return@forEach
        el.style.asDynamic().viewTransitionName =
            prefix + id.replace(Regex("[^A-Za-z0-9_-]"), "-")
    }
}

/**
 * 다시 그린 작성 영역에 로컬 입력을 되돌린다.
 *
 * 계획이 싣고 온 텍스트는 Hub에 마지막으로 저장된 사본이므로, 아직 보내지 않은
 * 로컬 입력보다 오래되었다. 그대로 두면 다시 그릴 때마다 방금 친 글자가 사라진다.
 */
private fun adoptComposeField(app: HTMLElement) {
    val field = app.querySelector(".compose-field") as? HTMLTextAreaElement
    if (field == null) {
        ClientState.draftComponentId = null
        return
    }
    ClientState.draftComponentId = field.getAttribute("data-component-id")
    ClientState.draftPolicy =
        DraftPolicy.from(field.getAttribute("data-draft")) ?: DraftPolicy.PERSISTED
    ClientState.draftText?.let { field.value = it }
}

/**
 * 메뉴 셸을 그린다. **계획과 따로 그린다** — 채널 목록은 계획이 아니므로
 * 계획이 다시 오지 않아도 서 있고, 계획이 막혀도(`ui-blocked`) 사라지지 않는다.
 *
 * 고른 칸은 Hub로 보낸다. 목록만 그리고 고르면 아무 일도 안 일어나면
 * 그것은 메뉴가 아니라 **메뉴 그림**이다.
 */
/**
 * 방이 골라졌음을 **호스트에 알린다** — `slime.login`과 대칭인 이음매.
 *
 * **내용을 해석하지 않는다.** 목록 항목을 그대로 넘기고, 그 안에 무엇이 있는지는
 * Hub와 호스트 사이의 일이다. 여기서 칸을 골라 넘기면 **렌더러가 배포의 어휘를
 * 알게 되고**, 그것은 `login-host.js`를 번들 밖에 둔 이유와 정면으로 어긋난다.
 */
private fun notifySelected(channelId: String) {
    val channel = ClientState.channels?.get("channels")?.let { it as? JsonArray }
        ?.firstOrNull { (it as? JsonObject)?.str("channelId") == channelId }

    // **방을 바꾸면 오간 말을 비운다.** 안 비우면 새 방에 남의 방 말이 남고,
    // 곧이어 목록이 오지만 그 사이가 거짓말이 된다.
    ClientState.chatLines = mutableListOf()
    // **상대가 있어야 말을 건다.** 메뉴가 `ansName`으로 그것을 알려 준다 —
    // 셸이 방의 종류를 알아야 한다면 그 지식이 두 곳에 살게 된다.
    ClientState.chatEnabled = (channel as? JsonObject)?.str("ansName") != null
    renderChat()
    val detail = js("({})")
    detail.channelId = channelId
    // 목록 항목이 있으면 통째로 싣는다. 없으면 id만으로도 호스트가 할 일이 있다
    if (channel != null) detail.channel = JSON.parse<Any>(channel.toString())
    document.dispatchEvent(CustomEvent("slime.channel.selected", CustomEventInit(detail = detail)))
}

/**
 * 오간 말 한 줄 — **계약값을 그대로 쓴다.**
 *
 * `authorKind`가 `user`·`agent`·`system` 셋이다(society `messaging.ts`).
 * 셸이 그 낱말을 사람의 말로 바꾸지 않는다 — 정본은 society에 있다(`V-4`).
 */
private fun chatLineOf(message: JsonObject): ChatShell.Line? {
    val body = message.str("body") ?: return null
    return ChatShell.Line(
        id = message.str("id") ?: body,
        authorKind = message.str("authorKind") ?: "user",
        // **이름을 지어내지 않는다.** Hub가 안 주면 종류가 곧 이름이다.
        authorName = message.str("authorName") ?: (message.str("authorKind") ?: "user"),
        body = body,
    )
}

/**
 * 채팅 셸을 그린다 — **계획 아래, 늘 같은 자리.**
 *
 * 계획을 다시 그리지 않는다. 말이 올 때마다 계획까지 다시 그리면 **쓰던 입력이
 * 사라지고** 초점이 튄다.
 */
private fun renderChat() {
    val host = document.getElementById("chat") as? HTMLElement ?: return
    val typed = (document.getElementById("chat-input") as? HTMLTextAreaElement)?.value
    host.innerHTML = ChatShell.render(ClientState.chatLines, ClientState.chatEnabled, open = ClientState.chatOpen)
    // **쓰던 말을 잃지 않는다.** 남의 말이 도착했다고 내 초안이 사라지면
    // 그 자리에서 다시 쓰게 된다.
    (document.getElementById("chat-input") as? HTMLTextAreaElement)?.let { field ->
        if (!typed.isNullOrEmpty()) field.value = typed
    }
    wireChat()
    // 새 말은 아래에 쌓인다 — 보이는 자리를 따라간다
    (document.getElementById("chat-lines") as? HTMLElement)?.let { it.scrollTop = it.scrollHeight.toDouble() }
    placeChat()
}

/**
 * 떠 있는 채팅창의 **가로 자리와 본문이 비울 높이**를 잰다.
 *
 * CSS만으로는 못 한다 — 본문의 폭도, 말이 쌓인 뒤의 높이도 그리기 전에는
 * 모른다. **재서 변수에 적고 CSS가 그것을 쓴다.**
 *
 * 비우지 않으면 **마지막 조각이 채팅창 뒤에 영영 가린다.**
 */
/**
 * 창 크기가 바뀌면 다시 잰다 — **한 번만 붙인다.**
 *
 * 다시 그릴 때마다 붙이면 청취자가 쌓이고, 창을 한 번 줄일 때마다 그만큼
 * 다시 잰다. 붙였는지는 이 플래그가 안다.
 */
private var chatPlacementWatched = false

private fun placeChat() {
    if (!chatPlacementWatched) {
        chatPlacementWatched = true
        window.addEventListener("resize", { placeChat() })
    }
    val host = document.getElementById("chat") as? HTMLElement ?: return
    val shell = host.querySelector(".chat-shell") as? HTMLElement
    val root = document.documentElement as? HTMLElement ?: return

    if (shell == null) {
        root.style.setProperty("--slime-chat-space", "0px")
        return
    }
    // 가로는 본문을 따라간다. 본문을 못 찾으면 채팅창 자신의 부모를 쓴다 —
    // 어느 쪽도 없으면 CSS 기본값(뷰포트 전체)이 그대로 남는다.
    val column = (document.getElementById("stage") as? HTMLElement) ?: host
    val box = column.getBoundingClientRect()
    root.style.setProperty("--slime-chat-left", "${box.left}px")
    root.style.setProperty("--slime-chat-width", "${box.width}px")
    root.style.setProperty("--slime-chat-space", "${shell.offsetHeight + 12}px")
}

/** 보낸 말은 **호스트가 아니라 Hub로** 간다 — 방과 사람은 소켓이 이미 안다. */
private fun wireChat() {
    // **접힘은 사람의 뜻이라 기억한다.** 그리고 접거나 펴면 창의 높이가 달라지니
    // 본문이 비울 자리도 다시 잰다 — 안 그러면 접었는데 아래가 비어 있다.
    (document.getElementById("chat-history") as? HTMLDetailsElement)?.addEventListener("toggle", {
        ClientState.chatOpen = (document.getElementById("chat-history") as? HTMLDetailsElement)?.open ?: true
        placeChat()
    })
    (document.getElementById("chat-form") as? HTMLElement)?.addEventListener("submit", { event ->
        event.preventDefault()
        val field = document.getElementById("chat-input") as? HTMLTextAreaElement
        val body = field?.value?.trim().orEmpty()
        if (body.isEmpty()) return@addEventListener
        // **비운 뒤에 보낸다.** 보내고 비우면 실패했을 때 글이 사라진다 —
        // 여기서는 반대로, 실패하면 거부 사유가 화면에 뜬다.
        field?.value = ""
        send("slime.channel.message", buildJsonObject { put("body", JsonPrimitive(body)) })
        // **말한 것이 카드 선정의 입력이다.** 그런데 상대의 표면을 다시 읽으려면
        // 대리 토큰이 필요하고, Hub는 그것을 들고 있지 않다 — 화면이 그때 새로
        // 받아 온다. `slime.host.action`과 같은 이음매다.
        if (ClientState.chatEnabled) {
            val detail = js("({})")
            detail.body = body
            document.dispatchEvent(CustomEvent("slime.chat.ask", CustomEventInit(detail = detail)))
        }
    })
}

private fun renderMenu() {
    val host = document.getElementById("menu") as? HTMLElement ?: return
    host.innerHTML = MenuShell.render(ClientState.channels)
    host.querySelectorAll(".menu-item").asList().forEach { node ->
        val button = node as? HTMLElement ?: return@forEach
        val id = button.getAttribute("data-channel-id") ?: return@forEach
        button.addEventListener("click", {
            // **자기 기기를 함께 말한다.** Hub는 이 값으로 밀도·목표 크기·수단을
            // 고르고 **행동 개수를 자른다**(워치 1·글래스 0). 안 보내면 Hub가
            // 기본값을 쓰고, 그러면 **워치에도 데스크톱 화면이 온다.**
            send(
                "slime.channel.select",
                buildJsonObject {
                    put("channelId", JsonPrimitive(id))
                    put("deviceRef", JsonPrimitive(DEVICE))
                    // `contracts/common.schema.json#/$defs/surface`의 낱말이다.
                    // **이 렌더러는 웹이다** — 기기를 짐작하지 않는다
                    put("surface", JsonPrimitive("web"))
                },
            )
            // **호스트에게도 알린다.** `slime.login`과 같은 이음매다.
            //
            // 배포에 따라 방을 여는 데 **그 상대의 자격**이 필요할 수 있고, 그것을
            // 어디서 어떻게 얻는지는 배포의 문제다 — 렌더러가 알 일이 아니다.
            // 호스트가 이 자리에서 끼어들어 Hub에 따로 건넨다.
            //
            // **목록 항목을 그대로 실어 보낸다.** 렌더러는 `channelId`·`label`·
            // `kind`만 읽지만 Hub는 더 실을 수 있고, **모르는 칸을 여기서 잘라내면
            // 호스트가 그것을 못 본다.** 무엇이 실렸는지는 그 둘 사이의 일이다.
            notifySelected(id)
        })
    }
}

/** 알림 면은 조작할 수 없다 — observe로 그려 이 기기가 주 기기가 아님을 드러낸다. */
private fun renderWatch() {
    val pane = document.getElementById("watch") as? HTMLElement ?: return
    val plan = ClientState.watchPlan ?: return
    pane.innerHTML = HtmlRenderer.render(
        plan,
        RenderContext(WATCH_DEVICE, "observe", confirmed = true, connected = ClientState.connected),
    )
    // 전환 이름은 문서 전체에서 유일해야 한다 — 같은 컴포넌트가 두 면에 있으므로
    // 면마다 다른 접두를 쓴다. 겹치면 브라우저가 전환 자체를 건너뛴다.
    nameForMorph(pane, "w-")
}

/**
 * **조각 단위 이동** — slime이 하는 일이 이것이다.
 *
 * 계획은 조각의 묶음이고, 각 조각은 그 자체로 읽을 수 있는 하나다(`role="region"`).
 * 화면은 묶음을 한꺼번에 보이지만, **읽는 사람은 하나씩 지나간다** — 그 이동을
 * 표면이 제공하지 않으면 긴 계획에서 길을 잃고, 화면 읽기 사용자는 지역 사이를
 * 오갈 방법이 없다.
 *
 * **밀도로 접는 것과 다른 축이다.** 밀도는 *무엇을 보일지*를 계획이 정하는 것이고,
 * 이동은 *보인 것들 사이를 어떻게 지나갈지*를 사람이 정하는 것이다. 그래서 이것은
 * 계획에 묻지 않는다 — 계획을 바꾸지 않기 때문이다.
 *
 * `Alt+↓`·`Alt+↑`로 옮긴다. 맨 끝에서 멈춘다 — **되감으면 처음인지 끝인지 모른다.**
 */
private fun browseComponents(app: HTMLElement, forward: Boolean) {
    val items = app.querySelectorAll("[data-component-id]").asList()
        .mapNotNull { it as? HTMLElement }
        .filterNot { it.hasAttribute("disabled") }
    if (items.isEmpty()) return

    val current = items.indexOfFirst { it.contains(document.activeElement) || it == document.activeElement }
    val next = when {
        current < 0 -> 0
        forward -> minOf(current + 1, items.size - 1)
        else -> maxOf(current - 1, 0)
    }
    val target = items[next]
    target.focus()
    // **어디쯤인지 말한다.** 화면으로는 보이지만 화면 읽기에는 «몇 번째»가 없다.
    // `aria-label`을 고치지 않고 따로 알린다 — 이름을 바꾸면 그 조각이 다른 것이 된다
    announce("${target.getAttribute("aria-label") ?: "조각"} · ${next + 1} / ${items.size}")
}

/** 화면 읽기에만 들리는 알림. 시각 화면은 이미 초점 이동으로 그것을 보인다. */
private fun announce(text: String) {
    val live = document.getElementById("browse-live") as? HTMLElement ?: run {
        val created = document.createElement("p") as HTMLElement
        created.id = "browse-live"
        created.className = "sr-only"
        created.setAttribute("role", "status")
        created.setAttribute("aria-live", "polite")
        document.body?.appendChild(created)
        created
    }
    live.textContent = text
}

/** 자동 적응이 키보드 사용자의 자리를 빼앗지 않게 한다 (HIG §10). */
private fun restoreFocus(app: HTMLElement, previousFocus: String?) {
    // 비활성 요소는 초점을 받지 못한다 — 후보에서 빼야 상위 컴포넌트로 올라간다.
    // (observe로 전환되면 행동이 비활성화되므로 이 경로가 실제로 쓰인다)
    val available = app.querySelectorAll("[data-component-id]").asList()
        .mapNotNull { it as? HTMLElement }
        .filterNot { it.hasAttribute("disabled") }
        .mapNotNull { it.getAttribute("data-component-id") }

    val target = FocusContinuity.nextFocus(previousFocus, available)
    val element = target?.let {
        app.querySelector("[data-component-id=\"$it\"]") as? HTMLElement
    }
    // 복원 중의 focusin은 사용자의 이동이 아니다 — Hub에 보고하면 원래 자리를 덮어쓴다
    ClientState.restoringFocus = true
    when {
        element != null -> element.focus()
        // 되돌릴 자리가 없으면 최소한 화면 컨테이너까지만 올린다 — 문서 처음으로 튕기지 않게
        previousFocus != null -> (app.querySelector(".ui-plan") as? HTMLElement)?.focus()
    }
    ClientState.restoringFocus = false
}

private fun wire(app: HTMLElement) {
    // **조각 사이를 오간다.** `Alt`를 함께 요구하는 것은 작성 영역 때문이다 —
    // 맨 화살표를 잡으면 글을 쓰다가 커서를 움직일 수 없다.
    app.addEventListener("keydown", { event ->
        val key = event.asDynamic().key as? String
        val alt = event.asDynamic().altKey as? Boolean ?: false
        if (alt && (key == "ArrowDown" || key == "ArrowUp")) {
            event.preventDefault()
            browseComponents(app, key == "ArrowDown")
        }
    })

    app.querySelectorAll(".semantic-action").asList().forEach { node ->
        (node as HTMLElement).addEventListener("click", {
            val actionId = node.getAttribute("data-action-id") ?: return@addEventListener
            log("행동 실행: $actionId")
            // **호스트가 실행하는 행동은 Hub로 보내지 않는다.** 계획이 그렇게 말했고
            // (`implementation: hostAction`), 렌더러는 왜인지 모른 채 자리만 옮긴다 —
            // `slime.login`이 호스트로 가는 것과 같은 층이다.
            //
            // **작성 영역의 값을 함께 싣는다.** 그것이 없으면 호스트가 화면을 뒤져야
            // 하고, 그러면 마크업에 기대는 결합이 생긴다.
            if (node.hasAttribute("data-host-action")) {
                val detail = js("({})")
                detail.actionId = actionId
                detail.componentId = node.getAttribute("data-component-id")
                detail.value = (app.querySelector(".compose-field") as? HTMLTextAreaElement)?.value
                document.dispatchEvent(
                    CustomEvent("slime.host.action", CustomEventInit(detail = detail)),
                )
                return@addEventListener
            }
            // 보낸 글은 더 이상 초안이 아니다 — 로컬 사본도 함께 비운다
            if (actionId == "act.send") {
                ClientState.draftText = null
                ClientState.lastEditAt = 0.0
                ClientState.lastFlushAt = 0.0
                ClientState.lossWarned = false
            }
            // **작성 칸이 있으면 그 값을 함께 보낸다.**
            //
            // 종전에는 `actionId` 하나뿐이었고, 값은 `slime.host.action`으로만
            // 갔다 — 그쪽은 «화면이 상대의 자격으로 실행하는» 자리다. Hub가
            // 스스로 처리하는 행동(파티 이름 짓기 같은)은 그 길로 갈 수 없는데,
            // **값을 실을 자리가 없어 작성 칸이 무용지물이었다.**
            //
            // 없으면 안 싣는다 — 빈 문자열을 보내면 받는 쪽이 «비워서 보냈다»와
            // «칸이 없다»를 가리지 못한다.
            val typed = (app.querySelector(".compose-field") as? HTMLTextAreaElement)?.value
            send("slime.user.action", buildJsonObject {
                put("actionId", JsonPrimitive(actionId))
                typed?.let { put("value", JsonPrimitive(it)) }
            })
        })
    }
    (app.querySelector(".undo") as? HTMLElement)?.let { undo ->
        undo.addEventListener("click", {
            // 계획이 실어 보낸 복귀 토큰을 그대로 돌려준다. 이것을 보내지 않으면
            // Hub는 어느 자리로 돌아갈지 알 수 없고, 되돌리기가 짐작이 된다.
            val token = undo.getAttribute("data-revert")
            log("Undo 요청 전송: $token")
            send("slime.user.override", buildJsonObject {
                put("action", JsonPrimitive("undo"))
                token?.let { put("revertToken", JsonPrimitive(it)) }
            })
        })
    }
    (app.querySelector("[data-takeover]") as? HTMLElement)?.addEventListener("click", {
        log("가져오기 요청 전송")
        send("slime.user.override", buildJsonObject { put("action", JsonPrimitive("takeover")) })
        (document.getElementById("toggle-observe") as? HTMLInputElement)?.checked = false
    })
    (app.querySelector("[data-confirm]") as? HTMLElement)?.addEventListener("click", {
        log("승인 전송")
        send("slime.user.override", buildJsonObject { put("action", JsonPrimitive("confirm")) })
    })
    // 「유지」에는 핸들러가 없었다 — 그리기만 하고 누르면 아무 일도 안 났다.
    // 음성 확인이 이 자리를 쓰게 되면서 드러났다: 「취소」라고 말할 곳이 필요하다.
    // **Hub에 보낼 것은 없다.** 확인을 안 한 것이 곧 «유지»이고, 배너를 걷는 것으로
    // 족하다 — 새 봉투를 만들면 «거절»이라는 없던 상태가 생긴다.
    (app.querySelector("[data-dismiss]") as? HTMLElement)?.addEventListener("click", {
        log("확인하지 않음 — 하던 화면을 그대로 둡니다")
        (app.querySelector(".confirm-banner") as? HTMLElement)?.remove()
    })
    (app.querySelector(".compose-field") as? HTMLTextAreaElement)?.addEventListener("input", { event ->
        ClientState.draftText = (event.target as HTMLTextAreaElement).value
        ClientState.lastEditAt = js("Date.now()") as Double
    })
}

/**
 * 초안 저장과 유실 경고의 시계.
 *
 * 저장 시점 판단은 `core`의 [DraftCheckpoint]가 한다 — Hub와 같은 함수를 쓰므로
 * 어느 쪽이 구현하든 판단이 갈리지 않는다.
 */
private fun tickDraft() {
    val componentId = ClientState.draftComponentId ?: return
    val now = js("Date.now()") as Double
    val lease = ClientState.leaseUntil

    val decision = DraftCheckpoint.decide(
        now = now.toLong(),
        lastEditAt = ClientState.lastEditAt.toLong(),
        lastFlushAt = ClientState.lastFlushAt.toLong(),
        leaseUntil = lease?.toLong(),
        policy = ClientState.draftPolicy,
    )
    if (decision is DraftCheckpoint.Decision.Flush) {
        ClientState.lastFlushAt = now
        send("slime.draft.checkpoint", buildJsonObject {
            put("componentId", JsonPrimitive(componentId))
            put("text", JsonPrimitive(ClientState.draftText ?: ""))
            put("reason", JsonPrimitive(decision.reason.name.lowercase()))
        })
        log("초안 저장 (${decision.reason.name.lowercase()})")
    }

    val warn = DraftCheckpoint.shouldWarnOfLoss(
        now = now.toLong(),
        leaseUntil = lease?.toLong(),
        hasInput = !ClientState.draftText.isNullOrEmpty(),
        policy = ClientState.draftPolicy,
    )
    // 경고가 바뀔 때만 다시 그린다 — 매 초 다시 그리면 쓰던 자리가 계속 흔들린다
    if (warn != ClientState.lossWarned) {
        ClientState.lossWarned = warn
        renderCurrent()
    }
}

private fun onEnvelope(envelope: Envelope) {
    val data = envelope.data as? JsonObject
    when (envelope.type) {
        "slime.render.context" -> {
            ClientState.grant = data?.str("grant") ?: ClientState.grant
            ClientState.confirmed = data?.str("confirmed")?.toBooleanStrictOrNull() ?: false
            ClientState.leaseUntil = data?.str("leaseUntil")?.toDoubleOrNull()
            (data?.get("demoContext") as? JsonObject)?.let(::syncToggles)
            data?.str("restoreFocus")?.let {
                ClientState.pendingFocus = it
                log("인계된 초점 복귀: $it")
            }
        }
        "slime.ui-plan" -> {
            // 계획은 각각 자기 기기를 향한다 — 대상으로 갈라 보낸다
            when (data?.str("target")) {
                WATCH_DEVICE -> {
                    ClientState.watchPlan = data
                    renderWatch()
                }
                DEVICE -> {
                    ClientState.currentPlan = data
                    // 새 계획이 왔다는 것은 더 이상 막혀 있지 않다는 뜻이다
                    ClientState.blockedExplanation = null
                    // 거부 사유도 함께 내린다 — 새 계획은 새 상태이고, 옛 거부는
                    // 더 이상 무엇도 설명하지 않는다. 남겨 두면 화면이 거짓말을 한다
                    ClientState.channelError = null
                    log("계획 수신: ${data.str("planId")}")
                    renderCurrent()
                    // 수단이 음성이면 실제로 읽는다 — 표시만 하고 말하지 않으면 거짓말이다
                    speakIfPlanned(data)
                    vibrateIfPlanned(data)
                    // 손을 쓸 수 없는 계획이면 듣기 시작하고, 아니면 마이크를 닫는다
                    listenIfPlanned(data)
                    // 확인이 필요한데 되읽기 채널이 진동이면 울린다 (§2.1).
                    // 낭독·진동과 달리 **계획이 아니라 관문이 조건**이라 따로 판단한다.
                    vibrateConfirmIfNeeded(data)
                }
            }
        }
        "slime.channel.list" -> {
            ClientState.channels = data
            renderMenu()
        }
        // **오간 말은 계획과 따로 온다.** 처음 열 때 한 번에 오고(`messages`),
        // 그 뒤로는 한 줄씩 밀려온다(`message`).
        "slime.channel.messages" -> {
            ClientState.chatLines = ((data?.get("messages") as? JsonArray) ?: JsonArray(emptyList()))
                .mapNotNull { (it as? JsonObject)?.let(::chatLineOf) }
                .toMutableList()
            renderChat()
        }
        "slime.channel.message" -> {
            (data?.get("message") as? JsonObject)?.let(::chatLineOf)?.let {
                // **같은 줄을 두 번 넣지 않는다** — 낸 사람에게는 자기 것이 돌아오고,
                // 다시 열면 목록으로도 온다.
                if (ClientState.chatLines.none { line -> line.id == it.id }) {
                    ClientState.chatLines.add(it)
                    renderChat()
                }
            }
        }
        "slime.channel.error" -> {
            // **Hub가 이미 사람이 읽을 말로 보낸다** — society의 도메인 규칙이
            // *"역할이 충원되지 않았다"*처럼 한글 사유를 낸다. 렌더러가 고쳐 쓰지 않는다.
            val reason = data?.str("message").orEmpty()
            ClientState.channelError = reason
            log("거부 수신: $reason")
            if (ClientState.currentPlan != null) {
                renderCurrent()
            } else {
                // 계획이 오기 전에 거부당할 수 있다 — 채널을 고르는 자리가 그렇다.
                // 유지할 화면이 없으면 그 사실만 알린다 (`slime.ui-blocked`와 같은 처리)
                val app = document.getElementById("app") as? HTMLElement
                if (app != null) {
                    // **문자열로 조립하지 않는다.** 사유는 서버가 준 값이고
                    // `HtmlRenderer.esc`는 여기서 닿지 않는다 — `textContent`로 넣으면
                    // 이스케이프할 것 자체가 없다
                    val notice = document.createElement("div")
                    notice.setAttribute("class", "channel-error")
                    notice.setAttribute("role", "alert")
                    notice.textContent = "요청이 거부되었습니다 — $reason"
                    app.innerHTML = ""
                    app.appendChild(notice)
                }
            }
        }
        "slime.ui-distribution" -> {
            val roles = (data?.get("assignments") as? kotlinx.serialization.json.JsonArray)
                ?.mapNotNull { it as? JsonObject }
                ?.joinToString(", ") { "${it.str("surface")}:${it.str("role")}" }
            log("배치 수신: $roles")
        }
        "slime.ui-blocked" -> {
            // 계획을 버리지 않는다. 막혔다는 것은 새 계획이 없다는 뜻이지
            // 있던 화면을 지울 이유가 아니다 — 지우면 사용자는 하던 일을 잃는다.
            ClientState.blockedExplanation = data?.str("explanations") ?: ""
            log("차단 수신 — 화면 유지")
            if (ClientState.currentPlan != null) {
                renderCurrent()
            } else {
                // 첫 화면부터 막히면 유지할 것이 없다. 그 사실만 알린다.
                val app = document.getElementById("app") as? HTMLElement
                app?.innerHTML = """<div class="blocked-notice" role="status" aria-live="polite">""" +
                    "아직 표시할 수 있는 화면이 없습니다 — ${ClientState.blockedExplanation}</div>"
            }
        }
    }
}

/**
 * 계획이 음성 수단을 택했으면 실제로 읽는다.
 *
 * 읽지 않으면서 "음성으로 안내 중"이라고 적으면, 화면을 볼 수 없어 수단이 바뀐
 * 사용자에게 **화면으로** 음성 안내를 알리는 셈이 된다. 계약이 시각 표현을 함께
 * 요구하므로 내용이 유실되지는 않지만, 문구가 사실이 아니게 된다.
 *
 * 같은 계획을 두 번 읽지 않는다 — 재렌더마다 반복하면 소음이다.
 */
/**
 * 계획의 수단이 진동이면 **실제로 울린다** (`ACC-1` 확정 — *"음성과 진동"*).
 *
 * 종전에는 `HtmlRenderer`가 `"haptic" -> "진동으로"`라고 **낱말만 그렸다.**
 * 화면을 볼 수 없어 수단이 진동으로 바뀐 사용자에게 *"진동으로"*라는 글자는
 * **아무것도 전하지 못한다** — 그 글자를 읽으려면 화면을 봐야 하기 때문이다.
 *
 * **패턴을 지어내지 않는다.** 계약에 진동 패턴이 없으므로 한 번 짧게만 울린다.
 * *"길게 = 위험"* 같은 뜻을 여기서 만들면 **화면이 계약에 없는 말을 하게 된다.**
 *
 * ## ⚠️ 지금 이 함수는 **불리지 않는다**
 *
 * 플래너가 `HAPTIC`을 후보로 올리는 자리는 `handAvailability: none` 하나인데,
 * 그 규칙에 `modalityShift`가 **비어 있다**(`ContextModel.kt`) —
 * *"필요한 것은 비터치 입력이고 **그것이 아직 없다. 크게 만들어 보살핀 척하지 않는다**"*.
 *
 * **그 규칙을 여는 조건이 «인식 위치 확정»이다**(`nontouch-input.md` §5 ①,
 * `ADR-1` 축 나 — 주관자 미결). **여기를 먼저 세워 두는 이유는 하나다:**
 * 규칙이 열렸을 때 출력 경로가 없으면 **화면이 다시 «진동으로»라는 낱말만 그린다.**
 * 그것이 지금 고치는 결함이고, 순서를 반대로 두면 같은 결함이 한 번 더 난다.
 *
 * **「불리지 않는다」를 적어 두는 것이 이 주석의 몫이다** — 적지 않으면 다음에 읽는
 * 사람이 *"진동은 되는구나"*로 읽고, 그것은 되지 않는다.
 *
 * `nontouch-input.md` §2.4의 고위험 **확인**은 여기 없다. 그것은 STT가 선 뒤의 일이다.
 * 이 함수는 **출력**만 한다 — 출력은 인식 위치 축과 무관하다.
 *
 * 같은 계획을 두 번 울리지 않는다 — 낭독과 같은 이유다.
 */
private fun vibrateIfPlanned(plan: JsonObject) {
    val modality = plan.str("modality") ?: "visual"
    val planId = plan.str("planId")
    if (modality != "haptic" || planId == ClientState.vibratedPlanId) return
    ClientState.vibratedPlanId = planId

    val navigator = window.navigator.asDynamic()
    if (navigator.vibrate == null || navigator.vibrate == undefined) {
        // **화면 표시로 남는 것이 폴백이다.** 못 울린다고 조용히 넘어가면
        // 사용자는 알림이 온 적 없다고 여긴다
        log("이 기기는 진동을 지원하지 않는다 — 화면 표시로 남는다")
        return
    }
    navigator.vibrate(VIBRATE_MS)
}

/** 한 번 짧게. 계약에 패턴이 없으므로 **뜻을 담지 않는다** */
private const val VIBRATE_MS = 200

/**
 * 고위험 확인의 되읽기 (`nontouch-input.md` §2.1).
 *
 * **음성으로 부른 것을 음성으로 되읽으면 확인이 아니다** — 소음·억양·동음이의라는
 * 오인식의 원인이 확인 단계에서도 그대로 작동한다. 진동은 그 원인을 **하나도
 * 공유하지 않는** 유일한 채널이라 여기 쓴다.
 *
 * **어느 채널인지는 계획이 정한다**(`confirmVia`). 렌더러가 «음성이면 진동»을 스스로
 * 정하면 같은 규칙이 두 곳에 생기고, `PlanGuard`가 §2.1 위반을 잡아도 렌더러가
 * 조용히 메워 버린다.
 *
 * 진동이 안 되는 기기에서는 **화면의 확인 배너가 그대로 남는다** — 못 울린다고
 * 관문을 여는 일은 없다.
 */
private fun vibrateConfirmIfNeeded(plan: JsonObject) {
    val decision = plan["policyDecision"] as? JsonObject
    if (decision?.str("verdict") != "requireConfirmation" || ClientState.confirmed) return
    // **계획에서 읽는다.** DOM을 보면 형태 전환(`startViewTransition`)이 비동기라
    // 배너가 아직 안 그려진 순간에 조용히 아무것도 안 울린다 — 실제로 겪었다.
    if (decision.str("confirmVia") != "haptic") return

    val planId = plan.str("planId")
    if (planId == ClientState.confirmVibratedPlanId) return
    ClientState.confirmVibratedPlanId = planId

    val navigator = window.navigator.asDynamic()
    if (navigator.vibrate == null || navigator.vibrate == undefined) {
        log("이 기기는 진동을 지원하지 않는다 — 화면의 확인이 그대로 남는다")
        return
    }
    navigator.vibrate(CONFIRM_VIBRATE_MS)
}

/**
 * 확인 되읽기의 진동. **계획 도착 알림(`VIBRATE_MS`)과 길이를 달리 둔다** —
 * 같으면 «무언가 왔다»와 «확인이 필요하다»가 손끝에서 구별되지 않는다.
 * 계약에 패턴 어휘가 없으므로 **뜻을 담지는 않고**, 다르다는 것만 만든다.
 */
private const val CONFIRM_VIBRATE_MS = 500

/**
 * 음성 입력 (`nontouch-input.md` §1 ②·§2).
 *
 * 계획에 `implementation: voiceCommand`가 있으면 듣기 시작하고, 없으면 **닫는다.**
 * 손을 쓸 수 있게 된 사용자에게 마이크를 열어 둔 채로 두지 않는다 — 계획이 그
 * 사실을 이미 말하고 있으므로 여기서 따로 물을 것이 없다.
 *
 * ### 웹에는 «깨우는 말»이 없다 — 실측으로 확인했다 (2026-08-25)
 *
 * 설계 §1은 *"① 깨우는 말 → 그 전에는 마이크가 닫혀 있다"*를 첫 칸에 두었다.
 * **그것은 웹 표면에서 성립하지 않는다.** Chromium 141에 `HotwordDetector`도
 * `navigator.wakeWord`도 없고, 깨우는 말을 들으려면 `SpeechRecognition`을 켜야 하는데
 * **그것이 곧 마이크를 여는 것**이다. 깨우는 말로 경계를 만들려면 그 전에 이미
 * 경계가 열려 있어야 한다 — 순환이다.
 *
 * **그래서 웹에서는 계획이 경계다.** 마이크는 «손을 쓸 수 없다»는 맥락이 서서
 * 계획이 `voiceCommand`를 실어 올 때만 열리고, 그 맥락이 사라지면 닫힌다.
 *
 * | | 깨우는 말 (설계 §1) | **계획이 여는 것 (웹)** |
 * |---|---|---|
 * | 프라이버시 | 깨우는 말을 들으려면 **늘 열려 있어야 한다** | **필요할 때만 열린다 — 이쪽이 좁다** |
 * | 접근성 | 손 없이 스스로 시작할 수 있다 | **맥락이 서야 열린다 — 이쪽이 약하다** |
 *
 * **약한 쪽을 숨기지 않는다.** 웹에서 손을 전혀 못 쓰는 사용자가 **아무것도 없는
 * 상태에서 스스로** 음성 입력을 시작할 방법은 없다. 그 자리는 네이티브 표면의
 * 백그라운드 깨우는 말이 메워야 하고, 이 함수가 그것을 대신하지 않는다.
 *
 * ### 듣는 것은 낱말이지 문장이 아니다
 *
 * 화면에 있는 행동 이름만 듣는다(`data-voice-phrase`). 자유 발화를 명령으로 바꾸지
 * 않는 이유는 §2.3이다 — **STT는 조용히 실패하지 않고 그럴듯하게 실패한다.**
 * 후보를 화면에 있는 것으로 묶으면 잘못 들은 말이 갈 곳이 없다.
 */
private fun listenIfPlanned(plan: JsonObject) {
    val phrases = voicePhrases(plan)
    if (phrases.isEmpty()) {
        stopListening("음성 명령이 없는 계획")
        return
    }
    if (ClientState.voiceUnavailable || ClientState.recognition != null) return

    // 패턴은 `speakIfPlanned`와 같다 — 없으면 «화면 표시로 남는다».
    val ctor = window.asDynamic().SpeechRecognition ?: window.asDynamic().webkitSpeechRecognition
    if (ctor == null || ctor == undefined) {
        // 주관자 확정(2026-08-25): "불가시 기능 비활성". 버튼은 화면에 그대로 있다.
        ClientState.voiceUnavailable = true
        log("이 브라우저는 음성 인식을 지원하지 않는다 — 화면의 버튼으로 남는다")
        return
    }

    val recognition = js("new (window.SpeechRecognition || window.webkitSpeechRecognition)()")
    recognition.lang = "ko-KR"
    // **원문 오디오를 기기 밖으로 내보내지 않는다** (`ADR-1` 축 나-1 확정).
    // 기본값이 false이므로 명시하지 않으면 서버 경유가 된다.
    recognition.processLocally = true
    // 한 번 열면 계속 듣는다 — 매번 다시 열게 하면 그 «다시»를 손으로 해야 한다.
    recognition.continuous = true
    recognition.interimResults = false

    recognition.onresult = { event: dynamic ->
        val results = event.results
        val index = event.resultIndex as Int
        val best = results[index][0]
        val transcript = (best.transcript as? String).orEmpty().trim()
        val confidence = (best.confidence as? Double) ?: 0.0
        onHeard(transcript, confidence, phrases)
    }
    recognition.onerror = { event: dynamic ->
        val kind = (event.error as? String).orEmpty()
        // `no-speech`는 실패가 아니라 조용함이다. 나머지는 사용자가 알아야 한다.
        if (kind != "no-speech" && kind != "aborted") {
            log("음성 인식 오류: $kind — 화면의 버튼으로 남는다")
        }
        if (kind == "not-allowed" || kind == "service-not-allowed") {
            // 권한이 없으면 다시 시도해도 같은 답이 온다
            ClientState.voiceUnavailable = true
            stopListening("마이크 권한 없음")
        }
    }
    recognition.onend = {
        // continuous라도 브라우저가 끊는다. 맥락이 그대로면 다시 연다 —
        // 조용히 멈추면 사용자는 여전히 듣고 있다고 믿는다.
        val live = ClientState.recognition
        if (live != null) {
            try {
                live.asDynamic().start()
            } catch (_: Throwable) {
                stopListening("다시 열지 못했다")
            }
        }
    }

    ClientState.recognition = recognition
    try {
        recognition.start()
        log("음성 명령 대기 (${phrases.size}개: ${phrases.joinToString("·")})")
    } catch (_: Throwable) {
        ClientState.recognition = null
        ClientState.voiceUnavailable = true
        log("마이크를 열지 못했다 — 화면의 버튼으로 남는다")
    }
}

/** 마이크를 닫는다. **경계가 닫히는 유일한 자리다.** */
private fun stopListening(why: String) {
    val recognition = ClientState.recognition ?: return
    ClientState.recognition = null // onend가 다시 열지 않도록 먼저 지운다
    try {
        recognition.asDynamic().stop()
    } catch (_: Throwable) {
        // 이미 멈춘 인스턴스다. 닫으려던 목적은 이루어졌다.
    }
    log("음성 명령 종료 ($why)")
}

/**
 * 들은 말을 행동으로 바꾼다.
 *
 * **§2.2 — 못 알아들었을 때 실행되는 쪽으로 실패하지 않는다.** 맞는 낱말이 정확히
 * 하나일 때만 보낸다. 둘이 걸리면 어느 쪽인지 모르는 것이므로 아무것도 하지 않는다.
 *
 * **§2.3 — 문장이 나왔다는 것은 알아들었다는 뜻이 아니다.** 확신도가 문턱 아래면
 * «못 알아들었다»로 취급한다. STT는 잡음에도 무언가를 내놓으므로 이 문턱을
 * 만들어 주지 않으면 §2.2의 «못 알아들었을 때»가 자동으로 오지 않는다.
 */
private fun onHeard(transcript: String, confidence: Double, phrases: List<String>) {
    if (transcript.isEmpty()) return
    if (confidence > 0.0 && confidence < VOICE_CONFIDENCE_FLOOR) {
        log("잘 못 알아들었습니다 ($transcript, 확신도 ${(confidence * 100).toInt()}%)")
        return
    }
    val normalized = transcript.replace(" ", "")

    // 확인 관문이 열려 있으면 **그것부터 듣는다.** 관문 앞에서 다른 행동을 받으면
    // 확인을 건너뛰는 길이 생긴다 — 관문이 있는데 우회로가 있는 셈이다.
    val banner = document.querySelector(".confirm-banner") as? HTMLElement
    if (banner != null) {
        onHeardAtConfirm(normalized, transcript, banner)
        return
    }

    val matched = phrases.filter { normalized.contains(it.replace(" ", "")) }
    if (matched.size != 1) {
        val why = if (matched.isEmpty()) "화면에 없는 말" else "여러 행동에 걸림"
        log("실행하지 않았습니다 — $why ($transcript)")
        return
    }
    val phrase = matched.single()
    val button = document.querySelector("""[data-voice-phrase="$phrase"]""") as? HTMLElement
    if (button == null) {
        log("실행하지 않았습니다 — 그 행동이 화면에서 사라졌습니다 ($phrase)")
        return
    }
    // **버튼을 누른다.** 별도 경로를 만들면 권한·확인·비활성 판정이 두 벌이 되고,
    // 그러면 한쪽이 낡는 날 음성만 막히지 않는 행동이 생긴다.
    log("음성 명령: $phrase")
    button.click()
}

/**
 * 확인 관문 앞에서 들은 말 (`nontouch-input.md` §2.2·§2.4).
 *
 * **§2.2 — 오인식의 기본값은 «실행 안 함»이다.** 명시적 긍정이 있어야만 통과하고,
 * 못 알아들었을 때 실행되는 쪽으로 실패하지 않는다. 그래서 «확인»도 «취소»도 아닌
 * 말은 **아무것도 하지 않는다** — 되물을 뿐이다.
 *
 * **§2.4 — 진동은 절반만 닫는다.** 되읽기는 오인식과 무관한 채널(진동)로 갔지만
 * 사용자의 응답은 손을 못 쓰는 한 음성뿐이다. 이 함수가 그 나머지 절반이다.
 */
private fun onHeardAtConfirm(normalized: String, transcript: String, banner: HTMLElement) {
    val confirm = HtmlRenderer.CONFIRM_PHRASE
    val dismiss = HtmlRenderer.DISMISS_PHRASE
    // 둘 다 들리면 어느 쪽인지 모르는 것이다 — §2.2대로 실행하지 않는다.
    val saysConfirm = normalized.contains(confirm)
    val saysDismiss = normalized.contains(dismiss)
    when {
        saysConfirm && !saysDismiss -> {
            log("음성 확인: $confirm")
            (banner.querySelector("[data-confirm]") as? HTMLElement)?.click()
        }
        saysDismiss && !saysConfirm -> {
            log("음성 확인: $dismiss — 그대로 둡니다")
            (banner.querySelector("[data-dismiss]") as? HTMLElement)?.click()
        }
        else -> log("확인을 받지 못했습니다 — 「$confirm」 또는 「$dismiss」라고 말하세요 ($transcript)")
    }
}

/**
 * 이 확신도 아래는 «못 알아들었다»로 본다.
 *
 * **값의 근거를 지어내지 않는다** — 실제 발화로 분포를 재기 전까지 이것은 임의의
 * 수치이고, 그 사실을 여기 적어 둔다(`HandoffBudget`과 같은 처리). 다만 문턱이
 * 아예 없는 것과는 다르다: 없으면 잡음이 그대로 명령이 되고, 있으면 적어도
 * **틀릴 때 조용히 틀리지 않는다.** 브라우저가 확신도를 주지 않으면(0.0) 통과시킨다 —
 * 값이 없는 것과 낮은 것은 다르다.
 */
private const val VOICE_CONFIDENCE_FLOOR = 0.6

/** 화면에 실제로 있는 음성 명령 낱말. 계획이 낸 것만 듣는다. */
private fun voicePhrases(plan: JsonObject): List<String> =
    (plan["components"] as? kotlinx.serialization.json.JsonArray).orEmpty()
        .mapNotNull { it as? JsonObject }
        .filter { it.str("implementation") == "voiceCommand" }
        .mapNotNull { (it["accessibility"] as? JsonObject)?.str("name") }
        .filter { it.isNotEmpty() }

private fun speakIfPlanned(plan: JsonObject) {
    val modality = plan.str("modality") ?: "visual"
    val planId = plan.str("planId")
    if (modality != "speech" || planId == ClientState.spokenPlanId) return
    ClientState.spokenPlanId = planId

    val lines = (plan["components"] as? kotlinx.serialization.json.JsonArray).orEmpty()
        .mapNotNull { it as? JsonObject }
        .flatMap { c ->
            val text = (c["text"] as? kotlinx.serialization.json.JsonArray).orEmpty()
                .mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
            // 화면을 볼 수 없어 수단이 바뀐 사용자에게 내용만 읽으면, 누가 낸 말인지도
            // 어느 등급인지도 누가 비용을 지는지도 들리지 않는다 — 그 사용자에게는
            // 음성이 유일한 통로이므로 화면에 적힌 것이 여기서 빠지면 사라진 것이다.
            listOfNotNull(spokenAttribution(c)) + text
        }
    if (lines.isEmpty()) return

    val synth = window.asDynamic().speechSynthesis
    if (synth == null || synth == undefined) {
        log("이 브라우저는 음성 합성을 지원하지 않는다 — 화면 표시로 남는다")
        return
    }
    synth.cancel()
    val utterance = js("new SpeechSynthesisUtterance()")
    utterance.text = lines.joinToString(". ")
    utterance.lang = "ko-KR"
    synth.speak(utterance)
    log("음성 안내 시작 (${lines.size}줄)")
}

/**
 * 낭독용 출처 한 줄. 표시 문자열은 계획이 실어 온 것을 그대로 쓴다 (V-4).
 * 에이전트가 낸 조각이 아니면 null — 시스템이 낸 것에 출처를 붙이면 없는 출처를 만든다.
 */
private fun spokenAttribution(component: JsonObject): String? {
    val agent = component.str("sourceAgent")?.takeIf { it.isNotEmpty() } ?: return null
    val tier = component["agentTier"] as? JsonObject
    val party = component["bearingParty"] as? JsonObject
    return buildString {
        append("$agent 에이전트")
        tier?.str("label")?.takeIf { it.isNotEmpty() }?.let { label ->
            append(", $label")
            tier.str("evaluatedAt")?.takeIf { it.isNotEmpty() }?.let { append(", $it 판정") }
        }
        party?.str("label")?.takeIf { it.isNotEmpty() }?.let { append(", 비용은 ${it}이 집니다") }
    }
}

private fun kotlinx.serialization.json.JsonArray?.orEmpty(): List<kotlinx.serialization.json.JsonElement> =
    this ?: emptyList()

/**
 * 데모 토글을 Hub가 들고 있는 실제 맥락에 맞춘다.
 *
 * 되돌리기가 맥락을 바꿔 놓으면 토글이 옛 값을 가리킨 채 남는다 — 화면이
 * 사실과 다른 것을 말하는 상태다. 프로덕션에서는 맥락이 센서에서 오므로
 * 이 되먹임이 없다.
 */
private fun syncToggles(demoContext: JsonObject) {
    val map = mapOf(
        "toggle-walking" to "walking", "toggle-uncertain" to "uncertain",
        "toggle-bystander" to "bystander", "toggle-onehand" to "oneHand",
        "toggle-nohands" to "noHands",
        "toggle-eyesbusy" to "eyesBusy", "toggle-loud" to "loud",
        "toggle-weatherstep" to "checkingWeather", "toggle-risk" to "highRisk",
        "toggle-lock" to "layoutLock", "toggle-evalform" to "evaluationForm",
        "toggle-bigtargets" to "bigTargets", "toggle-fixed" to "fixedLayout",
    )
    for ((id, key) in map) {
        val checked = demoContext.str(key)?.toBooleanStrictOrNull() ?: continue
        (document.getElementById(id) as? HTMLInputElement)?.checked = checked
    }
}

private fun bindToggle(id: String, type: String, key: String) {
    (document.getElementById(id) as? HTMLInputElement)?.addEventListener("change", { event ->
        val checked = (event.target as HTMLInputElement).checked
        send(type, buildJsonObject { put(key, JsonPrimitive(checked)) })
        log("$key = $checked 전송")
    })
}

/**
 * 이 화면의 세션 토큰.
 *
 * **발급자가 아직 없다**(`INFRA-5` — `B5`=Identity Platform 확정, 배선 대기).
 * 그래서 **여기서 로그인을 흉내 내지 않는다** — 가짜 토큰을 만들어 두면 Hub가 거절하고,
 * 거절을 화면이 *"연결 실패"*로 그려 **없는 결함을 찾게 된다.**
 *
 * 지금은 **바깥이 넣어 준 값만 읽는다.** 로그인이 서면 그 흐름이 같은 자리에 값을 놓고,
 * **이 함수도 호출부도 바뀌지 않는다.**
 */
private fun sessionToken(): String? =
    (window.asDynamic().__slimeToken as? String)?.takeIf { it.isNotBlank() }

/**
 * 로그인 셸을 그리고 **동작은 호스트에 넘긴다**.
 *
 * Firebase 로그인과 토큰 교환은 배포마다 상대가 다르다(발급자 주소·프로젝트).
 * 렌더러가 그것을 알면 **번들이 배포에 묶인다** — `MenuShell`이 목록만 그리고
 * 고른 것을 호스트가 Hub로 보내는 것과 같은 경계다.
 *
 * 호스트는 `slime.login` 이벤트를 받아 처리하고, 결과는
 * `window.slimeLoginNotice(text, isError)`로 알린다.
 */
private fun renderLogin(registering: Boolean = false) {
    val host = document.getElementById("app") as? HTMLElement ?: return
    host.innerHTML = LoginShell.render(registering)

    (document.getElementById("login-toggle") as? HTMLElement)?.addEventListener("click", {
        renderLogin(!registering)
    })
    (document.getElementById("login-form") as? HTMLElement)?.addEventListener("submit", { event ->
        event.preventDefault()
        val email = (document.getElementById("login-email") as? HTMLInputElement)?.value.orEmpty()
        val password = (document.getElementById("login-password") as? HTMLInputElement)?.value.orEmpty()
        val detail = js("({})")
        detail.email = email
        detail.password = password
        detail.registering = registering
        // **비밀번호를 로그에 남기지 않는다.** `log()`를 부르지 않는 것이 그 자리다.
        document.dispatchEvent(CustomEvent("slime.login", CustomEventInit(detail = detail)))
    })

    // **비밀번호 재설정도 호스트의 몫이다** — 같은 경계다. 셸은 «누가 잊었는가»만
    // 실어 보낸다. 비밀번호는 싣지 않는다(잊은 것을 물을 수 없다).
    (document.getElementById("login-forgot") as? HTMLElement)?.addEventListener("click", {
        val email = (document.getElementById("login-email") as? HTMLInputElement)?.value.orEmpty()
        val detail = js("({})")
        detail.email = email
        document.dispatchEvent(CustomEvent("slime.login.reset", CustomEventInit(detail = detail)))
    })

    // 호스트가 진행 상태를 적을 자리. 셸을 다시 그리지 않고 문구만 바꾼다 —
    // 다시 그리면 사용자가 입력하던 것이 사라진다.
    window.asDynamic().slimeLoginNotice = { text: String, isError: Boolean ->
        val notice = document.getElementById("login-notice") as? HTMLElement
        if (notice != null) {
            notice.textContent = text
            notice.className = if (isError) "login-notice login-notice-error" else "login-notice"
        }
        Unit
    }
}

fun main() {
    if (js("typeof document === 'undefined'") as Boolean) return

    // **토큰이 없으면 채널을 열지 않는다.** 열어 봐야 `1008`로 닫히고, 그 자리에서
    // 사용자가 할 수 있는 것이 없다 — 로그인 셸이 그 자리다(`I-1`).
    if (sessionToken() == null) {
        renderLogin()
        return
    }

    val scheme = if (window.location.protocol == "https:") "wss" else "ws"
    val ws = WebSocketChannel("$scheme://${window.location.host}/channel", ::sessionToken)
    channel = ws
    ws.onAuthRejected {
        // **다시 붙지 않는다.** 토큰이 없거나 거절됐다는 것은 로그인이 필요하다는 뜻이고,
        // 그것은 채널이 풀 수 있는 문제가 아니다
        log("인증이 필요하다 — 로그인 뒤에 다시 연다")
        setConnectionState(ChannelState.CLOSED)
    }
    ws.onState { state ->
        setConnectionState(state)
        log("채널 상태: ${state.name}")
        ClientState.connected = state == ChannelState.OPEN
        renderCurrent() // 끊기면 조작을 막고, 다시 붙으면 되살린다
        renderWatch()
    }
    ws.onEnvelope(::onEnvelope)
    ws.connect()

    // 이 기기의 자리를 Hub에 알려 둔다 — 인계 시 토큰에 실려 다음 기기로 간다
    document.addEventListener("focusin", { event ->
        val id = (event.target as? HTMLElement)?.getAttribute("data-component-id")
        if (!ClientState.restoringFocus && id != null && id != ClientState.lastReportedFocus) {
            ClientState.lastReportedFocus = id
            send("slime.render.focus", buildJsonObject { put("componentId", JsonPrimitive(id)) })
        }
    })

    // 리스는 하트비트로만 유지된다 — 이것이 웹에 interactive를 줄 수 있는 근거다.
    // 탭이 배경으로 가 하트비트가 끊기면 리스가 만료되고 소유권이 회수된다.
    window.setInterval({
        if (!ClientState.heartbeatPaused && ClientState.connected) {
            send("slime.continuity.heartbeat", buildJsonObject {})
        }
    }, 10_000)
    window.setInterval({ tickDraft() }, 500)

    bindToggle("toggle-walking", "slime.context.fact", "walking")
    bindToggle("toggle-uncertain", "slime.context.fact", "uncertain")
    bindToggle("toggle-bystander", "slime.context.fact", "bystander")
    bindToggle("toggle-onehand", "slime.context.fact", "oneHand")
    bindToggle("toggle-nohands", "slime.context.fact", "noHands")
    bindToggle("toggle-eyesbusy", "slime.context.fact", "eyesBusy")
    bindToggle("toggle-loud", "slime.context.fact", "loud")
    bindToggle("toggle-weatherstep", "slime.context.fact", "checkingWeather")
    bindToggle("toggle-observe", "slime.user.setting", "observing")
    bindToggle("toggle-risk", "slime.user.setting", "highRisk")
    bindToggle("toggle-lock", "slime.user.setting", "layoutLock")
    bindToggle("toggle-evalform", "slime.user.setting", "evaluationForm")
    bindToggle("toggle-bigtargets", "slime.user.setting", "bigTargets")
    bindToggle("toggle-fixed", "slime.user.setting", "fixedLayout")

    // 하트비트 중단은 채널 상태와 별개다 — 연결은 살아 있는데 탭이 잠든 상황을 만든다
    (document.getElementById("toggle-sleep") as? HTMLInputElement)?.addEventListener("change", { event ->
        ClientState.heartbeatPaused = (event.target as HTMLInputElement).checked
        log("하트비트 ${if (ClientState.heartbeatPaused) "중단" else "재개"}")
    })
}

private fun JsonObject.str(key: String): String? =
    runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()

private fun org.w3c.dom.NodeList.asList(): List<org.w3c.dom.Node> =
    (0 until length).mapNotNull { item(it) }
