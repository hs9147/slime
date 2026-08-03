package slime.core.task

/**
 * Task Graph에 대한 유일한 쓰기 경로.
 * eventId는 멱등키, expectedVersion은 오래된 상태 덮어쓰기 방지 (제안서 §인터페이스 계약).
 */
sealed class TaskEvent {
    abstract val eventId: String
    abstract val taskId: String
    abstract val expectedVersion: Long

    data class NodeStateChange(
        override val eventId: String,
        override val taskId: String,
        override val expectedVersion: Long,
        val nodeId: String,
        val newState: NodeState,
    ) : TaskEvent()

    data class SetActiveDevice(
        override val eventId: String,
        override val taskId: String,
        override val expectedVersion: Long,
        val device: String,
    ) : TaskEvent()
}

data class ApplyResult(val graph: TaskGraph, val replayed: Boolean)
