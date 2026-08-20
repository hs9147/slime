package slime.renderer.web

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MenuShellTest {

    private fun channels(
        selected: String = "ch.society",
        entries: List<Triple<String, String, String>> = listOf(
            Triple("ch.society", "C1", "우리 파티"),
            Triple("ch.guild", "C4", "등산 길드"),
            Triple("ch.mentor", "C3", "mentor"),
        ),
    ): JsonObject = buildJsonObject {
        put("selected", selected)
        put("channels", buildJsonArray {
            entries.forEach { (id, kind, label) ->
                add(buildJsonObject {
                    if (id.isNotEmpty()) put("channelId", id)
                    if (kind.isNotEmpty()) put("kind", kind)
                    if (label.isNotEmpty()) put("label", label)
                })
            }
        })
    }

    @Test
    fun connectedChannelsBecomeTheMenu() {
        val html = MenuShell.render(channels())
        assertTrue("menu-shell" in html)
        assertEquals(3, Regex("class=\"menu-item\"").findAll(html).count())
        assertTrue("우리 파티" in html)
        assertTrue("등산 길드" in html)
    }

    @Test
    fun theSelectedChannelIsMarkedForAssistiveTechToo() {
        // 색으로만 고른 칸을 표시하면 보조 기술 사용자는 어디 있는지 모른다
        val html = MenuShell.render(channels(selected = "ch.mentor"))
        val selected = Regex("""<button[^>]*data-channel-id="ch\.mentor"[^>]*>""").find(html)!!.value
        assertTrue("""aria-selected="true"""" in selected, selected)
        assertTrue("""aria-current="page"""" in selected, selected)
        val other = Regex("""<button[^>]*data-channel-id="ch\.society"[^>]*>""").find(html)!!.value
        assertTrue("""aria-selected="false"""" in other, other)
    }

    @Test
    fun theShellNeverTurnsAKindIntoAWord() {
        // C1~C4를 사람이 읽는 말로 바꾸는 표를 두면 그 표가 낡는 날
        // 같은 채널이 화면마다 다르게 불린다 (V-4·V-3)
        val html = MenuShell.render(channels())
        assertTrue("""data-kind="C1"""" in html, "분류는 남긴다: $html")
        listOf("파티 채널", "길드 채널", "에이전트 채널", "커뮤니티").forEach {
            assertFalse(it in html, "렌더러가 지어낸 말: $it")
        }
    }

    @Test
    fun aChannelWithNoNameIsNotDrawn() {
        // 식별자를 이름 삼아 보여주면 렌더러가 이름을 지어낸 것이 된다 (HIG §10)
        val html = MenuShell.render(
            channels(entries = listOf(Triple("ch.society", "C1", ""), Triple("ch.guild", "C4", "등산 길드")))
        )
        assertEquals(1, Regex("class=\"menu-item\"").findAll(html).count(), html)
        assertFalse("ch.society" in html, html)
    }

    @Test
    fun theMenuCarriesNoPlanMachinery() {
        // 셸은 계약 밖이라 PlanGuard를 지나지 않는다. 그러므로 계획이 하는 일을
        // 흉내 내지 않는다 — 되돌리기도 신뢰 표기도 붙일 추정이 없다.
        val html = MenuShell.render(channels())
        listOf("agent-trust", "explain-undo-chip", "confidence-badge", "data-component-id")
            .forEach { assertFalse(it in html, "셸이 계획을 흉내 낸다: $it") }
    }

    @Test
    fun noChannelsMeansNoShellAtAll() {
        // 빈 메뉴 껍데기를 그리면 "채널이 없다"가 아니라 "고장 났다"로 읽힌다
        assertEquals("", MenuShell.render(null))
        assertEquals("", MenuShell.render(buildJsonObject { put("selected", "ch.x") }))
    }

    @Test
    fun channelLabelsAreEscaped() {
        val html = MenuShell.render(
            channels(entries = listOf(Triple("ch.x", "C1", "<script>alert(1)</script>")))
        )
        assertFalse("<script>" in html, html)
        assertTrue("&lt;script&gt;" in html, html)
    }
}
