package slime.renderer.web

/**
 * 채팅 셸 — **방 아래에 늘 있는 자리다.**
 *
 * `MenuShell`·`LoginShell`과 같은 층이다. **`UIPlan` 계약 밖이고 `PlanGuard`를
 * 지나지 않는다** — 계획은 «지금 무엇을 할 수 있는가»를 그리는 것이고, 말은
 * 그것과 무관하게 오간다. 계획이 없는 방에서도 말은 할 수 있어야 한다.
 *
 * **동작을 여기 두지 않는다.** 보낸 말이 어디로 가는지(사람에게만인가, 그 방의
 * 에이전트에게도인가), 얼마가 나가는지는 **배포와 방마다 다르다** — 셸은
 * 모양만 내고 호스트가 `slime.chat.send`를 받아 처리한다. 렌더러가 그것을 알면
 * 번들이 배포에 묶인다.
 *
 * **상대가 없는 방에는 내지 않는다.** 부르는 쪽이 `enabled`로 그것을 말한다 —
 * 셸이 방의 종류를 알아야 한다면 그 지식이 두 곳에 살게 된다.
 */
object ChatShell {

    /** 화면에 나가는 말. 계약값이 아니라 이 셸의 것이다(`V-4`). */
    private const val PLACEHOLDER = "메시지를 입력하세요"
    private const val SEND = "보내기"

    /** 한 줄. **`authorKind`가 곧 누가 말했는가다** — 계약값이므로 그대로 쓴다. */
    data class Line(val id: String, val authorKind: String, val authorName: String, val body: String)

    /**
     * @param lines 오래된 것부터. **자르지 않는다** — 자를지는 부르는 쪽이 정한다.
     * @param enabled 이 방에 말할 상대가 있는가. 없으면 입력란을 잠근다.
     * @param note 입력란 아래 한 줄 — 잔고·단가처럼 **누르기 전에 보여야 하는 것**.
     */
    fun render(
        lines: List<Line>,
        enabled: Boolean,
        note: String = "",
        /**
         * 이력을 펴 둘 것인가. **접어도 말은 남는다** — 보이지 않을 뿐이다.
         *
         * 떠 있는 창이라 펴 두면 방의 아래쪽을 계속 가린다. 접는 길이 없으면
         * 말이 쌓일수록 방이 좁아지고, 그것을 되돌릴 방법이 사람에게 없다.
         */
        open: Boolean = true,
    ): String {
        val body =
            if (lines.isEmpty()) {
                """<p class="chat-empty">아직 오간 말이 없습니다.</p>"""
            } else {
                lines.joinToString("") { line ->
                    // **누가 말했는지를 형태로도 가른다.** 색만으로 가르면 화면 읽기에
                    // 아무것도 남지 않으므로 이름을 함께 적는다.
                    """<li class="chat-line chat-${esc(line.authorKind)}">""" +
                        """<span class="chat-who">${esc(line.authorName)}</span>""" +
                        """<span class="chat-body">${esc(line.body)}</span></li>"""
                }
            }

        val noteHtml =
            if (note.isEmpty()) "" else """<p class="chat-note" id="chat-note">${esc(note)}</p>"""

        // **접었을 때도 몇 줄인지 보인다.** 안 보이면 «비었나 접혔나»를 가릴 수 없다.
        val count = if (lines.isEmpty()) "" else " (${lines.size})"

        // `<details>`를 쓴다 — 접기·펴기와 화면 읽기 취급이 브라우저에 이미 있다.
        // 우리가 다시 만들면 키보드와 보조기기에서 그만큼을 다시 맞춰야 한다.
        //
        // `aria-live`는 `polite`다 — 새 말이 올 때마다 읽던 것을 끊지 않는다.
        return """<section class="chat-shell" aria-label="대화">
<details class="chat-history" id="chat-history"${if (open) " open" else ""}>
<summary class="chat-summary">대화 이력$count</summary>
<ul class="chat-lines" id="chat-lines" aria-live="polite">$body</ul>
</details>
<form class="chat-form" id="chat-form" novalidate>
<label class="sr-only" for="chat-input">$PLACEHOLDER</label>
<div class="chat-box">
<textarea class="chat-input" id="chat-input" rows="1" placeholder="${esc(PLACEHOLDER)}"${if (enabled) "" else " disabled"}></textarea>
<button class="chat-send" id="chat-send" type="submit"${if (enabled) "" else " disabled"}>$SEND</button>
</div>
</form>
$noteHtml
</section>"""
    }

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
