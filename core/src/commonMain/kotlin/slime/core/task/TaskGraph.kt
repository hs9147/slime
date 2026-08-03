package slime.core.task

/**
 * contracts/task-graph.schema.json의 도메인 표현.
 * Hub가 권위 사본을 보유하며 version은 단조 증가한다 (원칙 P1).
 */
data class TaskGraph(
    val taskId: String,
    val version: Long,
    val intent: String,
    val risk: Risk,
    val nodes: List<TaskNode>,
    val owner: Owner,
    val accessibilityProfile: String = "user-default",
    val createdBy: String? = null,
) {
    init {
        require(nodes.isNotEmpty()) { "nodes must not be empty" }
        require(nodes.map { it.nodeId }.toSet().size == nodes.size) { "duplicate nodeId" }
        val ids = nodes.map { it.nodeId }.toSet()
        nodes.forEach { node ->
            node.requires.forEach { dep ->
                require(dep in ids) { "node ${node.nodeId} requires unknown node $dep" }
            }
        }
    }

    fun node(nodeId: String): TaskNode =
        nodes.firstOrNull { it.nodeId == nodeId }
            ?: throw TaskGraphException.UnknownNode(taskId, nodeId)
}

data class TaskNode(
    val nodeId: String,
    val kind: NodeKind,
    val state: NodeState,
    val requires: List<String> = emptyList(),
    val payloadRef: String? = null,
    val risk: Risk? = null,
)

data class Owner(val userId: String, val activeDevice: String? = null)

enum class Risk { LOW, MEDIUM, HIGH }

enum class NodeKind { REVIEW, COMPOSE, CONFIRM, MONITOR, SELECT, INPUT }

enum class NodeState { PENDING, ACTIVE, DONE, SUSPENDED, FAILED }

sealed class TaskGraphException(message: String) : Exception(message) {
    class UnknownTask(taskId: String) :
        TaskGraphException("unknown task: $taskId")

    class UnknownNode(taskId: String, nodeId: String) :
        TaskGraphException("unknown node: $taskId/$nodeId")

    class VersionConflict(taskId: String, expected: Long, actual: Long) :
        TaskGraphException("version conflict on $taskId: expected=$expected actual=$actual")

    class IllegalTransition(taskId: String, nodeId: String, from: NodeState, to: NodeState) :
        TaskGraphException("illegal transition $from -> $to on $taskId/$nodeId")

    class RequirementsNotMet(taskId: String, nodeId: String, unmet: List<String>) :
        TaskGraphException("cannot activate $taskId/$nodeId, unmet requires: $unmet")
}
