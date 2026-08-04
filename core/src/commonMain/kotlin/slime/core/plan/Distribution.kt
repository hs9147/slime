package slime.core.plan

/**
 * 기기 역할.
 *
 * 조작 권한(Continuity의 interactive)을 가진 기기가 주 기기다. 나머지는 알림 면이며,
 * 여기서 조작을 시도하면 렌더러가 막고 "이 기기로 가져오기"를 제시한다.
 */
enum class DeviceRole(val wire: String) {
    PRIMARY("primary"), NOTICE("notice");
}

data class Assignment(
    val device: DeviceView,
    val role: DeviceRole,
    val outcome: PlanOutcome,
)

/**
 * 분배 계획 (manifest).
 *
 * UIPlan은 여전히 기기 하나를 향한다 — 기기는 자기 계획만 받고 자기 방어선으로 검증한다.
 * 분배는 "누가 무엇을 맡았는지"를 따로 기술해, 계약을 깨지 않고 여러 표면을 동시에 다룬다.
 */
data class Distribution(
    val taskId: String,
    val stateVersion: Long,
    val assignments: List<Assignment>,
) {
    init {
        val primaries = assignments.count { it.role == DeviceRole.PRIMARY }
        // 소유권 규칙과 같다: 조작 주체는 둘일 수 없다. 다른 기기가 쥐고 있으면 0일 수 있다.
        require(primaries <= 1) { "주 기기는 하나뿐이어야 한다: $primaries" }
    }

    fun planFor(deviceRef: String): UiPlan? =
        assignments.firstOrNull { it.device.deviceRef == deviceRef }
            ?.outcome
            ?.let { it as? PlanOutcome.Planned }
            ?.plan
}
