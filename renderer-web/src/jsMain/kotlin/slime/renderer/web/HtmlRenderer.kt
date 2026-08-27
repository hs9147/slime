package slime.renderer.web

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import slime.core.continuity.DraftCheckpoint
import slime.core.plan.PlanGuard

/** 렌더러가 아는 장치 관점의 상태 — Continuity grant, Propose 승인 여부, 채널 연결. */
data class RenderContext(
    val deviceRef: String,
    val grant: String,          // "interactive" | "observe"
    val confirmed: Boolean = false, // requireConfirmation 계획의 사용자 승인 여부
    val connected: Boolean = true,  // 채널이 끊기면 조작을 막는다 (DegradedModeShell)
    /**
     * 보관하지 않는 작성 영역에서 리스 만료가 임박했는가.
     * 판단은 `DraftCheckpoint.shouldWarnOfLoss`가 하고 여기서는 표시만 한다.
     */
    val draftLossImminent: Boolean = false,
    /**
     * 정책이 요청한 변경을 막았을 때의 설명.
     *
     * 이때 화면은 **바뀌지 않은 채로 남는다** — 막혔다는 것은 새 계획이 없다는
     * 뜻이지 있던 화면을 지울 이유가 아니다.
     */
    val blockedExplanation: String? = null,
    /**
     * Hub가 요청 자체를 거부했을 때의 사유(`slime.channel.error`).
     *
     * **[blockedExplanation]과 다른 사실이다.** 저것은 **정책 게이트**가 계획을 막은
     * 것이고 이것은 **도메인 규칙**이 요청을 거절한 것이다 — *"역할이 충원되지
     * 않았다"* 같은 말이 여기로 온다. **섞으면 감사에서 정책과 규칙을 가릴 수 없다.**
     *
     * `role="alert"`이다. 사용자가 방금 누른 것이 안 됐으므로 **정중히 기다리지 않는다.**
     */
    val channelError: String? = null,
)

/**
 * 웹 렌더러 (ADR-7: 웹은 1차로 검토·관찰 표면).
 *
 * UIPlan JSON → HTML 문자열의 순수 함수. DOM 배선(이벤트)은 Bootstrap이 담당한다.
 * 규칙:
 * - 렌더링 전 PlanGuard 통과 필수 — 실패하면 거부 카드만 표시 (P3·P5 이중 방어)
 * - grant=observe면 모든 행동 비활성 + "이 기기로 가져오기" 제시 (암묵 강탈 금지)
 * - verdict=requireConfirmation이면 승인 배너가 뜨고 승인 전까지 행동 비활성 (Propose)
 * - adaptation 설명은 Explain & Undo 칩으로 상시 표시
 * - 계획에서 온 모든 문자열은 이스케이프 (콘텐츠 주입 방어)
 */
object HtmlRenderer {

    fun render(planJson: JsonObject, context: RenderContext): String {
        val result = PlanGuard.validate(planJson, expectedDevice = context.deviceRef)
        if (result is PlanGuard.Result.Rejected) {
            // 거부 사유는 계약 위반을 가리키는 개발자용 문장이다. 그대로 role=alert로
            // 띄우면 사용자는 "components[0]: 허용 목록 밖의 패턴"을 낭독으로 듣게 되고,
            // 정작 자기가 무엇을 할 수 있는지는 한 글자도 못 듣는다.
            // 사용자에게는 상황과 다음 행동을, 사유는 접어서 개발자에게 남긴다.
            return """
                |<div class="plan-rejected" role="alert">
                |  <strong>이 화면을 표시할 수 없습니다</strong>
                |  <p>보내온 화면 구성이 이 기기의 안전 검사를 통과하지 못했습니다.
                |  작업은 그대로 있으니 다시 시도하거나 다른 기기에서 이어갈 수 있습니다.</p>
                |</div>
                |<details class="plan-rejected-detail">
                |  <summary>기술 정보</summary>
                |  <ul>${result.reasons.joinToString("") { "<li>${esc(it)}</li>" }}</ul>
                |</details>
            """.trimMargin()
        }
        val accepted = result as PlanGuard.Result.Accepted
        val plan = accepted.plan

        val needsConfirmation = accepted.verdict == "requireConfirmation" && !context.confirmed
        val observing = context.grant != "interactive"
        // 끊긴 채널로 보낸 조작은 나중에 조용히 실행되어 사용자를 놀라게 한다 — 아예 막는다
        val actionsDisabled = observing || needsConfirmation || !context.connected

        val sb = StringBuilder()
        sb.append(
            """<div class="ui-plan" tabindex="-1" aria-label="현재 화면" """ +
                """data-plan-id="${esc(plan.str("planId"))}">"""
        )

        // 막힌 것은 변경이지 화면이 아니다. 있던 화면 위에 사실만 얹는다.
        context.blockedExplanation?.takeIf { it.isNotEmpty() }?.let {
            sb.append(
                """<div class="blocked-notice" role="status" aria-live="polite">""" +
                    """요청한 변경이 막혀 화면을 그대로 둡니다 — ${esc(it)}</div>"""
            )
        }

        // 거부는 방금 누른 것에 대한 답이다. 화면은 그대로 두고 사실만 얹는다.
        context.channelError?.takeIf { it.isNotEmpty() }?.let {
            sb.append(
                """<div class="channel-error" role="alert">""" +
                    """요청이 거부되었습니다 — ${esc(it)}</div>"""
            )
        }

        if (!context.connected) {
            sb.append(
                """<div class="degraded-shell" role="status" aria-live="polite">""" +
                    """연결이 끊겨 마지막 화면을 유지합니다 — 다시 연결되면 이어집니다</div>"""
            )
        }

        // 만료 후에는 할 수 있는 일이 없다 — 사후 복구가 아니라 지금 할 행동을 말한다.
        // role=alert: 잃을 수 있는 일이므로 정중히 기다리지 않는다.
        if (context.draftLossImminent) {
            sb.append(
                """<div class="draft-loss-warning" role="alert">""" +
                    """작성 중인 내용은 임시 저장되지 않습니다 — 지금 제출하거나 창을 활성 상태로 두세요""" +
                    """</div>"""
            )
        }

        if (needsConfirmation) {
            // 확인을 어느 채널로 되읽는지는 **계획이 정한다** (`nontouch-input.md` §2.1).
            // 손을 못 쓰는 계획이면 `haptic`이 오고, `Main.kt`가 그것을 보고 울린다 —
            // 렌더러가 «음성이면 진동»을 스스로 정하면 그 규칙이 두 곳에 생긴다.
            val channel = confirmChannelOf(plan)
            val spoken = channel == "haptic"
            sb.append(
                """<div class="confirm-banner" role="alertdialog" aria-label="확인 필요" """ +
                    """data-confirm-via="${esc(channel)}">""" +
                    """<span>이 변경에는 확인이 필요합니다</span>""" +
                    """<button class="confirm-apply" data-confirm>적용</button>""" +
                    """<button class="confirm-dismiss" data-dismiss>유지</button>""" +
                    // 손으로 누를 수 없는 사용자에게 버튼 둘만 주면 관문이 벽이 된다.
                    // 부를 낱말은 실행 낱말과 겹치지 않아야 한다 — 겹치면 «적용»이
                    // 다시 행동으로 읽힌다.
                    (if (spoken) {
                        """<p class="voice-hint" data-for="confirm">""" +
                            """「$CONFIRM_PHRASE」 또는 「$DISMISS_PHRASE」라고 말하세요</p>"""
                    } else "") +
                    """</div>"""
            )
        }
        if (observing) {
            sb.append(
                """<div class="observe-notice" role="status" aria-live="polite">""" +
                    """다른 기기에서 작업 중 — 여기서는 보기만 가능합니다 """ +
                    """<button class="takeover" data-takeover""" +
                    (if (!context.connected) """ disabled aria-disabled="true"""" else "") +
                    """>이 기기로 가져오기</button></div>"""
            )
        }

        for (el in plan.getValue("components").jsonArray) {
            val c = el.jsonObject
            val id = c.str("componentId")
            // 이름은 계획이 정한다 — 렌더러가 지어내지 않는다 (HIG §10)
            val a11y = c["accessibility"] as? JsonObject
            val name = a11y?.str("name")?.takeIf { it.isNotEmpty() } ?: label(id)
            val describedBy = a11y?.str("description")?.takeIf { it.isNotEmpty() }
            val text = (c["text"] as? JsonArray).orEmpty()
                .mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
            // 작성 영역은 패턴이 아니라 구현체 힌트로 갈린다 — 같은 Detail이라도
            // 사용자가 쓰는 자리이면 읽는 자리와 다르게 그려야 한다.
            // 에이전트 자신의 화면 조각. **계획이 «들이기로 정한 것»만 온다** —
            // 표면이 맞는지는 계획기가 이미 보았으므로 여기서는 «있으면 들인다»다.
            // 프레임을 들일 수 없어 계획이 그림으로 내려온 자리
            val image = c["image"] as? JsonObject
            if (c.str("implementation") == "imageSurface" && image != null) {
                sb.append(imageArea(c, name, describedBy, text, image))
                continue
            }
            val embed = c["embed"] as? JsonObject
            if (c.str("implementation") == "embeddedSurface" && embed != null) {
                sb.append(embeddedArea(c, name, describedBy, text, embed))
                continue
            }
            if (c.str("implementation") == "composeField") {
                sb.append(composeArea(c, name, describedBy, text, actionsDisabled))
                sb.append(attributionLine(c))
                continue
            }
            when (val pattern = c.str("pattern")) {
                "SemanticAction" -> {
                    val disabledAttrs = if (actionsDisabled) """ disabled aria-disabled="true"""" else ""
                    // 손을 쓸 수 없으면 계획이 `voiceCommand`를 낸다. **버튼을 지우지 않는다** —
                    // 부를 수 있게 하는 것이지 누를 수 없게 하는 것이 아니고, 손을 못 쓴다는
                    // 추정이 틀렸을 때 사용자에게 빈손을 주지 않기 위해서다. 대신 무엇이라
                    // 말하면 되는지를 함께 적고, 그 낱말이 곧 STT가 듣는 낱말이다.
                    val spoken = c.str("implementation") == "voiceCommand"
                    // **이 행동은 호스트가 실행한다.** 왜인지는 모른다 — 자격이 필요한
                    // 일일 수도 있고 배포마다 다르다. 렌더러가 아는 것은 «어디로
                    // 보낼지»뿐이고, 그것이 `implementation`의 뜻이다("렌더러가 최종 결정").
                    val hostAttr = if (c.str("implementation") == "hostAction") " data-host-action" else ""
                    val phraseAttr = if (spoken) """ data-voice-phrase="${esc(name)}"""" else ""
                    sb.append(
                        """<button class="semantic-action" data-component-id="${esc(id)}" """ +
                            """data-action-id="${esc(c.str("actionId"))}" """ +
                            """data-risk="${esc(c.str("risk"))}" """ +
                            // 입력 정밀도 축의 산출. 등급만 오고 실제 치수는 표면이 정한다.
                            """data-target="${esc(c.str("targetSize").ifEmpty { "standard" })}" """ +
                            """aria-label="${esc(name)}"""" +
                            (describedBy?.let { """ title="${esc(it)}"""" } ?: "") +
                            """$phraseAttr$hostAttr$disabledAttrs>${esc(name)}</button>"""
                    )
                    if (spoken) {
                        sb.append(
                            """<p class="voice-hint" data-for="${esc(id)}">""" +
                                """「${esc(name)}」이라고 말하세요</p>"""
                        )
                    }
                }
                "PrivacyVeil" -> {
                    // 내용은 가리되 무엇이 가려졌는지는 알려준다
                    sb.append(
                        """<section class="pattern-privacyveil" role="region" tabindex="-1" """ +
                            """aria-label="${esc(name)} — ${esc(describedBy ?: "내용 가림")}" """ +
                            """data-component-id="${esc(id)}">""" +
                            """<h3>${esc(name)}</h3>""" +
                            """<p class="veil-note">${esc(describedBy ?: "내용을 가렸습니다")}</p>""" +
                            """<p class="veil-mask" aria-hidden="true">••••••••••</p></section>"""
                    )
                }
                "DeviceHandoff" -> {
                    // 잘렸다는 사실을 알린다 — 조용히 사라지지 않는다
                    sb.append(
                        """<p class="handoff-notice" role="note" data-component-id="${esc(id)}" """ +
                            """aria-label="${esc(name)}">""" +
                            esc(text.firstOrNull() ?: name) + """</p>"""
                    )
                }
                "ProgressiveReveal" -> {
                    // 접힌 상태로 보낸다. 자동으로 펴지 않는다 — 펴는 것은 사용자의 요청이다.
                    sb.append(
                        """<details class="progressive-reveal" data-component-id="${esc(id)}">""" +
                            """<summary>${esc(name)}</summary>""" +
                            text.joinToString("") { """<p class="reveal-line">${esc(it)}</p>""" } +
                            """</details>"""
                    )
                }
                "ConfidenceBadge" -> {
                    // 추정을 사실처럼 보여주지 않는다 (약속 5)
                    val percent = c["confidence"]?.jsonPrimitive?.content
                        ?.toDoubleOrNull()?.let { (it * 100).toInt() }
                    val description = describedBy ?: "추정 정보"
                    sb.append(
                        """<p class="confidence-badge" role="note" """ +
                            """data-component-id="${esc(id)}" """ +
                            """aria-label="${esc(name)} — 신뢰도 ${percent ?: 0}퍼센트. ${esc(description)}">""" +
                            """추정 · 신뢰도 ${percent ?: 0}%</p>"""
                    )
                }
                "GlanceCapsule", "List", "Detail", "StepFlow" -> {
                    val density = c.str("density")
                    sb.append(
                        """<section class="pattern-${pattern.lowercase()}" role="region" tabindex="-1" """ +
                            """aria-label="${esc(name)}" data-component-id="${esc(id)}" """ +
                            """data-density="${esc(density)}">""" +
                            """<h3>${esc(name)}</h3>""" +
                            (describedBy?.let { """<p class="a11y-description">${esc(it)}</p>""" } ?: "") +
                            text.joinToString("") { """<p class="content-line">${esc(it)}</p>""" } +
                            """<p class="density-note">${esc(densityNote(density))}</p></section>"""
                    )
                }
                else -> {
                    // PlanGuard 허용 목록 내 기타 패턴 — 1차 웹 표면에서는 자리표시만
                    sb.append(
                        """<section class="pattern-${pattern.lowercase()}" role="region" """ +
                            """aria-label="${esc(name)}" data-component-id="${esc(id)}">""" +
                            """${esc(name)}</section>"""
                    )
                }
            }
            // 패턴 바깥에 둔다. 특정 패턴 안에만 두면 다른 패턴으로 온 에이전트 내용이
            // 표기 없이 그려진다 — 계약이 요구하는 값을 화면이 버리는 자리가 된다.
            sb.append(attributionLine(c))
        }

        // 수단이 바뀌었으면 알린다. 시각 표현은 그대로 두므로 사용자는 둘 다 쓸 수 있다.
        val modality = plan.str("modality").ifEmpty { "visual" }
        if (modality != "visual") {
            sb.append(
                """<p class="modality-notice" role="status" aria-live="polite" """ +
                    """data-modality="${esc(modality)}">""" +
                    """${esc(modalityLabel(modality))} 안내 중 — 화면 표시도 함께 유지됩니다</p>"""
            )
        }

        // 무엇이 관찰되고 있는지는 화면에 상주해야 한다 — 접었다 펴는 정보가 아니다
        val sensing = (plan["sensing"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        if (sensing.isNotEmpty()) {
            val entries = sensing.joinToString(", ") { s ->
                val sources = (s["sources"] as? JsonArray).orEmpty()
                    .mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                val where = if (sources.isEmpty()) "" else " (${sources.joinToString(", ")})"
                "${s.str("kind")}$where"
            }
            sb.append(
                """<p class="sensing-disclosure" role="note" """ +
                    """aria-label="지금 이 화면이 근거로 삼는 센싱: ${esc(entries)}">""" +
                    """관찰 중 · ${esc(entries)}</p>"""
            )
        }

        val adaptation = plan.getValue("adaptation").jsonObject
        // 자동 변경의 이유는 화면을 보지 않는 사용자에게도 전달되어야 한다 (약속 2).
        // aria-live로 전환 직후 낭독되게 한다.
        sb.append(
            """<div class="explain-undo-chip" role="status" aria-live="polite">""" +
                """<span class="explanation">${esc(adaptation.str("explanation"))}</span>""" +
                """<button class="undo" aria-label="원래대로 되돌리기" """ +
                """data-revert="${esc(adaptation.str("revertToken"))}"""" +
                (if (observing || !context.connected) """ disabled aria-disabled="true"""" else "") +
                """>원래대로</button></div>"""
        )

        sb.append("</div>")
        return sb.toString()
    }

    /**
     * 사용자가 직접 쓰는 자리.
     *
     * 미전송 입력이 어떻게 되는지는 **상시 표시**한다 — 만료가 임박했을 때만 알리면
     * 그때는 이미 늦고, 그 전에 쓴 사람은 저장되는 줄 알고 썼을 수 있다.
     *
     * `data-component-id`는 textarea에만 둔다. 이 자리에서 사용자의 위치는 감싼 영역이
     * 아니라 입력란 자체이므로, 초점 복귀가 입력란으로 가야 한다.
     */
    /**
     * 에이전트 자신의 화면 조각을 들인다.
     *
     * **`allow-scripts`와 `allow-same-origin`을 함께 준다.** 이 둘의 조합이 위험한
     * 것은 **같은 오리진**을 들일 때다 — 그때 프레임이 부모의 오리진으로 빠져나온다.
     * 여기 들어가는 것은 항상 다른 오리진(에이전트의 것)이라 그 경로가 없고, 둘 다
     * 없으면 화면이 돌지 않거나(스크립트) 자기 API도 못 부른다(불투명 오리진).
     *
     * **글을 함께 남긴다.** 프레임이 막히거나 늦으면 화면에 빈칸만 남는데, 그때
     * 무엇이 있어야 했는지를 아무도 말하지 않는다. 계획이 실어 보낸 글이 그 자리다.
     *
     * **높이는 계획이 말한 것을 쓴다.** 교차 오리진 프레임은 자기 높이를 부모에게
     * 알릴 수 없다.
     */
    /**
     * 그림 하나로 보인다 — 프레임을 들일 수 없을 때.
     *
     * **`alt`가 비면 안 된다.** 계획기가 이미 그것을 요구하지만, 여기서도 빈 값이면
     * 화면 읽기에 아무것도 남지 않는다 — **«보인다»가 아니라 «보이는 사람에게만
     * 보인다»가 된다.**
     *
     * **글을 함께 남긴다.** 그림이 못 뜨면 `alt`가 읽히지만, 그것은 그림의 설명이지
     * 조각의 내용이 아니다. 계획이 실어 보낸 글은 그대로 둔다.
     */
    private fun imageArea(
        c: JsonObject,
        name: String,
        describedBy: String?,
        text: List<String>,
        image: JsonObject,
    ): String {
        val id = c.str("componentId")
        return """<section class="pattern-detail image-surface" role="region" """ +
            """aria-label="${esc(name)}" data-component-id="${esc(id)}">""" +
            """<h3>${esc(name)}</h3>""" +
            (describedBy?.let { """<p class="a11y-description">${esc(it)}</p>""" } ?: "") +
            text.joinToString("") { """<p class="content-line">${esc(it)}</p>""" } +
            """<img class="surface-image" src="${esc(image.str("src"))}" """ +
            """alt="${esc(image.str("alt"))}" loading="lazy">""" +
            """</section>"""
    }

    private fun embeddedArea(
        c: JsonObject,
        name: String,
        describedBy: String?,
        text: List<String>,
        embed: JsonObject,
    ): String {
        val id = c.str("componentId")
        val height = runCatching { embed["height"]?.jsonPrimitive?.content?.toIntOrNull() }.getOrNull() ?: 480
        return """<section class="pattern-detail embedded-surface" role="region" """ +
            """aria-label="${esc(name)}" data-component-id="${esc(id)}">""" +
            """<h3>${esc(name)}</h3>""" +
            (describedBy?.let { """<p class="a11y-description">${esc(it)}</p>""" } ?: "") +
            text.joinToString("") { """<p class="content-line">${esc(it)}</p>""" } +
            """<iframe class="embedded-frame" src="${esc(embed.str("url"))}" """ +
            """height="$height" title="${esc(name)}" loading="lazy" """ +
            """referrerpolicy="no-referrer" """ +
            """sandbox="allow-scripts allow-same-origin allow-forms"></iframe>""" +
            """</section>"""
    }

    private fun composeArea(
        component: JsonObject,
        name: String,
        describedBy: String?,
        text: List<String>,
        actionsDisabled: Boolean,
    ): String {
        val id = component.str("componentId")
        val policy = component.str("draft")
        // 상한을 문구에서 빼면 두 번째 조용한 유실 경로가 생긴다 — 이틀 뒤에 돌아온
        // 사용자는 "저장됩니다"라고 안내받은 초안이 사라진 것을 발견한다.
        // 숫자는 상수에서 유도한다: 보존 기간이 바뀌면 문구도 함께 바뀌어야 한다.
        val note = if (policy == "persisted") {
            "작성 중인 내용은 ${DraftCheckpoint.MAX_RETENTION_MS / 3_600_000}시간까지 임시 저장됩니다"
        } else {
            "작성 중인 내용은 임시 저장되지 않습니다"
        }
        val disabled = if (actionsDisabled) """ disabled aria-disabled="true"""" else ""
        return """<section class="pattern-detail compose-area">""" +
            """<h3>${esc(name)}</h3>""" +
            (describedBy?.let { """<p class="a11y-description">${esc(it)}</p>""" } ?: "") +
            """<textarea class="compose-field" data-component-id="${esc(id)}" """ +
            """data-draft="${esc(policy)}" rows="3" """ +
            """aria-label="${esc(name)}" aria-describedby="draft-note-${esc(id)}"""" +
            """$disabled>${esc(text.joinToString("\n"))}</textarea>""" +
            """<p class="draft-note" id="draft-note-${esc(id)}">${esc(note)}</p>""" +
            """</section>"""
    }

    /**
     * 에이전트가 낸 내용에는 누가 냈는지·어떤 등급인지·누가 비용을 지는지를 함께 보인다.
     * 계약이 이 값들을 요구하므로(PlanGuard), 화면에서 빠지면 요구가 무의미해진다.
     *
     * **표시 문자열을 여기서 만들지 않는다** (V-4). `certified → 공인` 표를 렌더러가 들면
     * 표를 든 표면이 늘어날 때마다 같은 에이전트가 화면마다 다르게 불린다. 등급 값은
     * `data-tier`로만 남기고, 사람이 읽는 말은 계획이 실어 온 것을 그대로 쓴다.
     *
     * **감출 수 있는 수단을 제공하지 않는다.** 계획에 `sourceAgent`가 있으면 이 줄이 나가고,
     * 이것을 끄는 옵션도 토큰도 없다. 스타일시트를 직접 고치는 소비자까지 막을 수는 없지만,
     * 그것은 계약을 어기는 일이지 이 렌더러가 열어 둔 문이 아니다.
     */
    private fun attributionLine(component: JsonObject): String {
        val agent = component.str("sourceAgent").takeIf { it.isNotEmpty() } ?: return ""
        val tier = component["agentTier"] as? JsonObject
        val party = component["bearingParty"] as? JsonObject
        // 신뢰도는 확정 사실(factual)에는 없다. 등급은 사실에도 붙는다 —
        // "이 말을 한 것이 공인된 에이전트인가"는 추정이든 사실이든 같은 물음이다.
        val percent = component["confidence"]?.jsonPrimitive?.content
            ?.toDoubleOrNull()?.let { (it * 100).toInt() }

        val tierLabel = tier?.str("label").orEmpty()
        val evaluatedAt = tier?.str("evaluatedAt").orEmpty()
        val partyLabel = party?.str("label").orEmpty()

        val parts = mutableListOf(esc(agent))
        if (tierLabel.isNotEmpty()) {
            parts += """<span class="agent-tier" data-tier="${esc(tier!!.str("value"))}">""" +
                """${esc(tierLabel)}</span>""" +
                // 판정 시점을 값 옆에 붙인다. 따로 두면 한쪽만 읽히는 자리가 생기고,
                // 그때 사용자는 만료됐을 수 있는 등급을 지금의 등급으로 본다.
                (if (evaluatedAt.isNotEmpty()) {
                    """ <time class="tier-evaluated" datetime="${esc(evaluatedAt)}">""" +
                        """(${esc(evaluatedAt)} 판정)</time>"""
                } else "")
        }
        if (percent != null) parts += "신뢰도 ${percent}%"
        if (partyLabel.isNotEmpty()) {
            parts += """<span class="bearing-party" """ +
                """data-party="${esc(party!!.str("partyId"))}">비용 ${esc(partyLabel)}</span>"""
        }

        val spoken = buildString {
            append("$agent 에이전트")
            if (tierLabel.isNotEmpty()) {
                append(", $tierLabel")
                if (evaluatedAt.isNotEmpty()) append(", $evaluatedAt 판정")
            }
            if (percent != null) append(", 신뢰도 ${percent}퍼센트")
            if (partyLabel.isNotEmpty()) append(", 비용은 ${partyLabel}이 집니다")
        }
        return """<p class="agent-trust" role="note" """ +
            """data-component-id="${esc(component.str("componentId"))}" """ +
            """aria-label="${esc(spoken)}">${parts.joinToString(" · ")}</p>"""
    }

    private fun label(componentId: String): String = componentId.substringAfterLast('.')

    /**
     * 확인을 되읽을 채널. 고위험 행동이 실어 온 값을 그대로 쓴다.
     *
     * **렌더러가 정하지 않는다** — 정하면 같은 규칙이 플래너와 여기 두 곳에 생기고,
     * `PlanGuard`가 막는 것(§2.1 위반)을 렌더러가 조용히 메우게 된다.
     * 값이 없으면 `visual`이다: 확인 배너는 원래 보이는 것이다.
     */
    private fun confirmChannelOf(plan: JsonObject): String =
        (plan["policyDecision"] as? JsonObject)?.str("confirmVia")?.takeIf { it.isNotEmpty() }
            ?: "visual"

    private fun modalityLabel(modality: String): String = when (modality) {
        "speech" -> "음성으로"
        "audio" -> "소리로"
        "haptic" -> "진동으로"
        else -> "화면으로"
    }

    private fun densityNote(density: String): String = when (density) {
        "summary" -> "요약 보기"
        "standard" -> "표준 보기"
        "detail" -> "상세 보기"
        else -> ""
    }

    private fun JsonArray?.orEmpty(): List<kotlinx.serialization.json.JsonElement> =
        this ?: emptyList()

    /**
     * 고위험 확인의 응답 낱말.
     *
     * **행동 이름과 겹치면 안 된다** — 겹치면 «적용»이 확인이 아니라 행동으로 다시
     * 읽힌다. 화면에 실제로 적어 두는 낱말이므로 렌더러와 `Main.kt`가 **같은 상수를
     * 본다**: 두 벌이면 화면이 말한 낱말과 듣는 낱말이 갈리는 날이 온다.
     */
    const val CONFIRM_PHRASE = "확인"
    const val DISMISS_PHRASE = "취소"

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.content ?: ""

    private fun esc(s: String): String = buildString(s.length) {
        for (ch in s) when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(ch)
        }
    }
}
