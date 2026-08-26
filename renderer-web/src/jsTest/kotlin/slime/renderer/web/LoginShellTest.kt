package slime.renderer.web

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoginShellTest {

    @Test
    fun 로그인_모드가_기본이다() {
        val html = LoginShell.render()
        assertContains(html, ">로그인<")
        assertContains(html, "계정이 없으신가요? 등록하기")
        // 브라우저 비밀번호 관리자가 «기존»과 «새»를 다르게 다룬다.
        assertContains(html, """autocomplete="current-password"""")
    }

    @Test
    fun 등록_모드는_같은_폼을_쓴다() {
        val html = LoginShell.render(registering = true)
        assertContains(html, "등록하고 시작하기")
        assertContains(html, "이미 계정이 있으신가요? 로그인")
        assertContains(html, """autocomplete="new-password"""")
        // **폼이 하나다.** 화면을 나누면 «어느 쪽이었지»가 생긴다.
        assertTrue(html.split("<form").size == 2, "폼이 하나가 아니다: $html")
    }

    @Test
    fun 알림_자리는_비어_있어도_있다() {
        // 비어 있다고 없애면 호스트가 나중에 채울 자리가 사라진다 —
        // 그러면 셸을 다시 그려야 하고, 그 순간 입력하던 것이 지워진다.
        assertContains(LoginShell.render(), """id="login-notice"""")
    }

    @Test
    fun 알림은_색만으로_가르지_않는다() {
        val html = LoginShell.render(notice = "틀렸습니다", noticeIsError = true)
        assertContains(html, "login-notice-error")
        // 화면 읽기에도 드러나야 한다.
        assertContains(html, """role="alert"""")
    }

    @Test
    fun 알림을_그대로_넣지_않는다() {
        // 호스트가 넣는 말에는 발급자·서버가 준 문자열이 섞일 수 있다.
        val html = LoginShell.render(notice = """<img src=x onerror="alert(1)">""")
        assertFalse(html.contains("<img"), "이스케이프되지 않았다: $html")
        assertContains(html, "&lt;img")
    }

    @Test
    fun 비밀번호는_입력값으로만_있고_마크업에_없다() {
        // 셸은 모양만 낸다 — 값은 DOM 안에서만 살고 렌더 결과에 실리지 않는다.
        val html = LoginShell.render()
        assertContains(html, """type="password"""")
        assertFalse(html.contains("value="), "입력값이 마크업에 실렸다: $html")
    }
}
