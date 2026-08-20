package slime.renderer.web

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 메뉴 셸 — **연결된 채널이 곧 메뉴다** (`IR-11`·`IR-13` ①).
 *
 * `HtmlRenderer`와 **일부러 분리했다.** 셸은 `UIPlan` 계약 밖이고(회신 §1),
 * 계획을 그리는 코드와 같은 파일에 두면 그 경계가 코드에서 보이지 않는다.
 * 여기 있는 것은 계획이 아니므로 `PlanGuard`를 지나지 않고, 그래서
 * **계획이 할 수 있는 일을 하지 않는다** — 내용을 싣지 않고 이름만 그린다.
 *
 * **메뉴는 제안이 아니라 사실이다.** 내가 속한 채널은 society가 아는 것이고
 * 누구도 "이리로 오라"를 제안하지 않는다. 그래서 이 목록에는 신뢰 표기도
 * 되돌리기도 붙지 않는다 — 붙일 추정이 없다.
 */
object MenuShell {

    /**
     * @param data `slime.channel.list` 봉투의 본문.
     *
     * **표시 문자열을 만들지 않는다** (`V-4`·`V-5`). `kind`(`C1`~`C4`)를 사람이 읽는
     * 말로 바꾸는 표를 두지 않고, 이름은 society가 실어 보낸 `label`을 그대로 쓴다.
     * `kind`는 `data-kind`로만 남는다 — 분류는 스타일이 쓸 수 있지만 **화면에 나가는
     * 말이 아니다.** 표를 들면 그 표가 낡는 날 같은 채널이 화면마다 다르게 불린다.
     */
    fun render(data: JsonObject?): String {
        val channels = (data?.get("channels") as? JsonArray)
            ?.mapNotNull { runCatching { it.jsonObject }.getOrNull() }
            ?: emptyList()
        if (channels.isEmpty() || data == null) return ""
        val selected = data.str("selected")

        val items = channels.joinToString("") { c ->
            val id = c.str("channelId")
            val label = c.str("label")
            // 이름 없는 채널은 그리지 않는다. 식별자를 이름 삼아 보여주면
            // 렌더러가 이름을 지어낸 것이 된다 (HIG §10 — 이름은 계획이 정한다).
            if (id.isEmpty() || label.isEmpty()) return@joinToString ""
            val current = id == selected
            """<button class="menu-item" role="tab" type="button" """ +
                """data-channel-id="${esc(id)}" data-kind="${esc(c.str("kind"))}" """ +
                """aria-selected="$current"${if (current) """ aria-current="page"""" else ""}>""" +
                """${esc(label)}</button>"""
        }
        if (items.isEmpty()) return ""

        return """<nav class="menu-shell" role="tablist" aria-label="연결된 채널">$items</nav>"""
    }

    private fun JsonObject.str(key: String): String =
        runCatching { this[key]?.jsonPrimitive?.content }.getOrNull().orEmpty()

    private fun esc(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")
}
