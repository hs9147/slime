package slime.core.plan

/**
 * 설명 문구를 조립할 때 필요한 조사 선택.
 *
 * 맥락 축이 늘어나면 상황 표현도 늘어난다("걷는 중", "한 손만 쓸 수 있는 상태").
 * 조사를 고정하면 어느 한쪽이 반드시 어색해지므로, 받침으로 판정한다.
 */
internal object KoreanParticle {

    /** 으로 / 로 */
    fun ro(word: String): String {
        val last = word.lastOrNull() ?: return "으로"
        val code = last.code
        if (code !in 0xAC00..0xD7A3) return "으로" // 한글 음절이 아니면 보수적으로
        return when ((code - 0xAC00) % 28) {
            0 -> "로"    // 받침 없음: 상세로
            8 -> "로"    // ㄹ 받침: 서울로
            else -> "으로" // 그 외: 요약으로
        }
    }
}
