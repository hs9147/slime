package slime.core.plan

/**
 * 초점 연속성 (HIG §10).
 *
 * 유동 UI는 사용자가 손대지 않아도 화면을 다시 그린다. 그때마다 키보드·스위치
 * 사용자의 초점이 사라지면, 자동 적응은 그 사용자에게 작업 중단과 같다.
 *
 * 규칙:
 * 1. 있던 자리가 그대로 있으면 그 자리로 되돌린다.
 * 2. 그 자리가 사라졌으면 그것이 속했던 컴포넌트로 올린다
 *    (예: 가려진 항목의 행동 → 가려진 항목 자체).
 * 3. 둘 다 없으면 null — 호출자가 화면 컨테이너로 초점을 옮긴다.
 *    (초점을 문서 처음으로 되돌리지 않기 위한 최소 보장)
 */
object FocusContinuity {

    fun nextFocus(previous: String?, available: List<String>): String? {
        if (previous.isNullOrEmpty()) return null
        if (previous in available) return previous
        val parent = previous.substringBeforeLast('.', missingDelimiterValue = "")
        return parent.takeIf { it.isNotEmpty() && it in available }
    }
}
