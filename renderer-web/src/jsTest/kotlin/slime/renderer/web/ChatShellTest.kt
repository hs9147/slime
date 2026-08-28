package slime.renderer.web

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

class ChatShellTest {

    private fun line(kind: String, name: String, body: String) =
        ChatShell.Line(id = "$kind-$body", authorKind = kind, authorName = name, body = body)

    @Test
    fun 오간_말이_없으면_그_사실을_적는다() {
        // 빈 목록에 아무것도 없으면 «못 불러온 것»과 «없는 것»이 같아 보인다.
        assertContains(ChatShell.render(emptyList(), enabled = true), "아직 오간 말이 없습니다")
    }

    @Test
    fun 누가_말했는지가_이름으로_보인다() {
        val html = ChatShell.render(listOf(line("agent", "AFO", "안녕하세요")), enabled = true)
        assertContains(html, "AFO")
        assertContains(html, "안녕하세요")
        // 색만으로 가르지 않는다 — 종류가 클래스로도 남는다
        assertContains(html, "chat-agent")
    }

    @Test
    fun 상대가_없으면_입력란이_잠긴다() {
        val html = ChatShell.render(emptyList(), enabled = false)
        assertContains(html, "disabled")
    }

    @Test
    fun 남의_말을_그대로_넣지_않는다() {
        // 오간 말에는 무엇이든 들어올 수 있다 — 에이전트의 답도 사람의 말도.
        val html = ChatShell.render(
            listOf(line("user", """<img src=x onerror="alert(1)">""", """<script>""")),
            enabled = true,
        )
        assertFalse(html.contains("<img"), "이스케이프되지 않았다: $html")
        assertFalse(html.contains("<script>"), "이스케이프되지 않았다: $html")
    }

    @Test
    fun 누르기_전에_보여야_하는_것을_적을_자리가_있다() {
        // 잔고·단가처럼 «보내면 무슨 일이 나는가»를 미리 말하는 자리.
        assertContains(ChatShell.render(emptyList(), enabled = true, note = "잔고 20팸"), "잔고 20팸")
    }

    @Test
    fun 보내기가_입력칸_안에_있다() {
        // 옆에 두면 좁은 화면에서 입력칸이 그만큼 줄어든다 — 긴 말을 쓸수록
        // 쓰는 자리가 좁아진다.
        val html = ChatShell.render(emptyList(), enabled = true)
        val box = html.substringAfter("""<div class="chat-box">""").substringBefore("</div>")
        assertContains(box, """id="chat-input"""")
        assertContains(box, """id="chat-send"""")
    }

    @Test
    fun 이력을_접을_수_있다() {
        assertContains(ChatShell.render(emptyList(), enabled = true, open = true), "<details")
        // 접힌 상태가 마크업에 남는다 — 다시 그려도 그대로여야 한다.
        assertFalse(
            ChatShell.render(emptyList(), enabled = true, open = false).contains("<details class=\"chat-history\" id=\"chat-history\" open>"),
            "접었는데 펴져 있다",
        )
    }

    @Test
    fun 접어도_몇_줄인지_보인다() {
        // 안 보이면 «비었나 접혔나»를 가릴 수 없다.
        val html = ChatShell.render(
            listOf(line("user", "나", "가"), line("agent", "AFO", "나")),
            enabled = true,
            open = false,
        )
        assertContains(html, "대화 이력 (2)")
    }
}
