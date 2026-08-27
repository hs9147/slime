package slime.renderer.web

/**
 * 로그인 셸 — **채널이 열리기 전의 화면이다** (`I-1`).
 *
 * `MenuShell`과 같은 자리다. 셸은 `UIPlan` 계약 밖이고(회신 §1) `PlanGuard`를
 * 지나지 않는다. 다른 것은 **여기가 계약보다도 앞이라는 것**이다 — 계획은
 * 인증된 채널로 오는데, 이 화면은 그 채널을 열기 위한 것이라 **받을 계획이
 * 없다.** 그래서 셸이 문자열을 직접 갖는다.
 *
 * **`V-4`의 예외가 아니다.** 그 조항이 막는 것은 *"표면이 **계약값**을 사람이
 * 읽는 말로 바꾸는 표를 드는 것"*이고(`certified → 공인`), 여기 있는 «이메일»·
 * «비밀번호»는 계약값이 아니라 **입력 항목의 이름**이다. 바꿔 부를 정본이
 * 어디에도 없으므로 낡을 표도 없다.
 *
 * **왜 society가 아니라 slime인가** — `I-1`이 *"society는 자체 UI를 만들지
 * 않는다. 모든 사용자 표면은 slime UI 계약"*으로 정했고, 총괄이 *"«society 앱»은
 * society가 만드는 것이 아니라 **slime이 그리는 것**"*으로 적었다.
 *
 * **동작을 여기 두지 않는다.** Firebase 로그인·토큰 교환은 배포마다 상대가
 * 다르고(발급자 주소·프로젝트), 그것을 렌더러가 알면 **번들이 배포에 묶인다.**
 * 이 셸은 **모양만** 내고 호스트가 `submit` 이벤트를 받아 처리한다 —
 * `MenuShell`이 목록만 그리고 고른 것을 호스트가 Hub로 보내는 것과 같다.
 */
object LoginShell {

    /** 화면에 나가는 말. 계약값이 아니라 이 셸의 것이다. */
    private const val TITLE = "Society"
    /**
     * **«이메일»이 아니라 «cho-fam ID»다.**
     *
     * 값의 모양은 이메일이 맞다. 그러나 이 화면에서 그것이 하는 일은 연락처가
     * 아니라 **하나의 신원**이다 — 여기서 한 번 들어가면 방 안의 에이전트들에
     * 각각 다시 로그인하지 않는다(주관자 확정: *"society 내에서는 cho-fam id가
     * sso"*). 「이메일」이라고 부르면 그 사실이 화면 어디에도 없고, 사람은
     * 서비스마다 계정이 따로 있다고 짐작한다.
     *
     * **`V-4`의 예외가 아니다** — 계약값을 옮긴 말이 아니라 입력 항목의 이름이다.
     */
    private const val EMAIL = "cho-fam ID"
    private const val PASSWORD = "비밀번호"
    private const val FORGOT = "비밀번호를 잊으셨나요?"

    /**
     * @param registering 등록 모드인가. **폼을 나누지 않는다** — 화면을 둘로
     *        두면 *"어느 쪽이었지"*가 생기고, 실제로 다른 것은 호스트가 부르는
     *        함수 하나뿐이다.
     * @param notice 화면에 띄울 말. 오류·진행 상태를 호스트가 넣는다.
     * @param noticeIsError 오류로 표시할 것인가. **색만으로 가르지 않는다** —
     *        `role="alert"`가 함께 붙어 화면 읽기에도 드러난다.
     */
    fun render(
        registering: Boolean = false,
        notice: String = "",
        noticeIsError: Boolean = false,
    ): String {
        val submitLabel = if (registering) "등록하고 시작하기" else "로그인"
        val toggleLabel =
            if (registering) "이미 계정이 있으신가요? 로그인" else "계정이 없으신가요? 등록하기"
        // 브라우저의 비밀번호 관리자가 «새 비밀번호»와 «기존 비밀번호»를 다르게
        // 다룬다. 등록에 `current-password`를 주면 저장을 제안하지 않는다.
        val passwordAutocomplete = if (registering) "new-password" else "current-password"

        // **등록 중에는 내지 않는다.** 아직 계정이 없는 사람에게 «비밀번호를
        // 잊으셨나요»는 답할 수 없는 물음이고, 누르면 «그런 계정이 없다»만 돌아온다.
        val forgotHtml =
            if (registering) {
                ""
            } else {
                """<button class="login-forgot" id="login-forgot" type="button">$FORGOT</button>"""
            }

        val noticeHtml =
            if (notice.isEmpty()) {
                """<p class="login-notice" id="login-notice" role="alert"></p>"""
            } else {
                val cls = if (noticeIsError) "login-notice login-notice-error" else "login-notice"
                """<p class="$cls" id="login-notice" role="alert">${esc(notice)}</p>"""
            }

        return """<section class="login-shell">
<h1 class="login-title">$TITLE</h1>
<form class="login-form" id="login-form" novalidate>
<label class="login-label" for="login-email">$EMAIL</label>
<input class="login-input" id="login-email" name="email" type="email" autocomplete="username" required>
<label class="login-label" for="login-password">$PASSWORD</label>
<input class="login-input" id="login-password" name="password" type="password" autocomplete="$passwordAutocomplete" required>
<button class="login-submit" id="login-submit" type="submit">${esc(submitLabel)}</button>
</form>
<button class="login-toggle" id="login-toggle" type="button" aria-pressed="$registering">${esc(toggleLabel)}</button>
$forgotHtml
$noticeHtml
</section>"""
    }

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
