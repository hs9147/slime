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

    @Test
    fun 로그인_화면에는_비밀번호_찾기가_있다() {
        val html = LoginShell.render()
        assertContains(html, """id="login-forgot"""")
    }

    @Test
    fun 등록_중에는_비밀번호_찾기를_내지_않는다() {
        // 계정이 아직 없는 사람에게는 답할 수 없는 물음이다 —
        // 누르면 «그런 계정이 없다»만 돌아온다.
        val html = LoginShell.render(registering = true)
        assertFalse(html.contains("login-forgot"), "등록 화면에 나왔다: $html")
    }

    @Test
    fun 신원을_cho_fam_ID로_부른다() {
        // 값의 모양은 이메일이지만 하는 일은 하나의 신원이다 — 여기서 한 번
        // 들어가면 방 안의 에이전트들에 각각 다시 로그인하지 않는다.
        val html = LoginShell.render()
        assertContains(html, "cho-fam ID")
        // `autocomplete`는 그대로 `username`이다. 브라우저의 비밀번호 관리자가
        // 그 낱말로 짝을 찾는다 — 이름을 바꾼다고 그것까지 바꾸면 저장된 자격이 끊긴다.
        assertContains(html, """autocomplete="username"""")
    }
}
