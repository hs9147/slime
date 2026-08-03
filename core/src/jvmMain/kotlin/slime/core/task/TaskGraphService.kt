package slime.core.task

/**
 * 인메모리 Task Graph 서비스 (M1).
 *
 * 보장:
 * - 버전 단조 증가: 성공한 이벤트마다 version+1
 * - 낙관적 동시성: expectedVersion 불일치 시 VersionConflict
 * - 멱등성: 동일 eventId 재적용은 상태를 바꾸지 않고 당시 결과를 반환
 * - 전이 규칙: PENDING→ACTIVE는 requires 노드가 모두 DONE일 때만
 */
class TaskGraphService {
    private val graphs = mutableMapOf<String, TaskGraph>()
    private val appliedEvents = mutableMapOf<String, TaskGraph>() // eventId -> 적용 직후 그래프

    private val legalTransitions: Map<NodeState, Set<NodeState>> = mapOf(
        NodeState.PENDING to setOf(NodeState.ACTIVE, NodeState.FAILED),
        NodeState.ACTIVE to setOf(NodeState.DONE, NodeState.SUSPENDED, NodeState.FAILED),
        NodeState.SUSPENDED to setOf(NodeState.ACTIVE, NodeState.FAILED),
        NodeState.DONE to emptySet(),
        NodeState.FAILED to emptySet(),
    )

    @Synchronized
    fun create(graph: TaskGraph): TaskGraph {
        require(graph.taskId !in graphs) { "task already exists: ${graph.taskId}" }
        graphs[graph.taskId] = graph
        return graph
    }

    @Synchronized
    fun get(taskId: String): TaskGraph =
        graphs[taskId] ?: throw TaskGraphException.UnknownTask(taskId)

    @Synchronized
    fun apply(event: TaskEvent): ApplyResult {
        appliedEvents[event.eventId]?.let { return ApplyResult(it, replayed = true) }

        val current = get(event.taskId)
        if (current.version != event.expectedVersion) {
            throw TaskGraphException.VersionConflict(
                event.taskId, event.expectedVersion, current.version
            )
        }

        val updated = when (event) {
            is TaskEvent.NodeStateChange -> applyNodeStateChange(current, event)
            is TaskEvent.SetActiveDevice ->
                current.copy(owner = current.owner.copy(activeDevice = event.device))
        }.copy(version = current.version + 1)

        graphs[event.taskId] = updated
        appliedEvents[event.eventId] = updated
        return ApplyResult(updated, replayed = false)
    }

    private fun applyNodeStateChange(
        graph: TaskGraph,
        event: TaskEvent.NodeStateChange,
    ): TaskGraph {
        val node = graph.node(event.nodeId)
        if (event.newState !in legalTransitions.getValue(node.state)) {
            throw TaskGraphException.IllegalTransition(
                graph.taskId, node.nodeId, node.state, event.newState
            )
        }
        if (event.newState == NodeState.ACTIVE && node.state == NodeState.PENDING) {
            val unmet = node.requires.filter { graph.node(it).state != NodeState.DONE }
            if (unmet.isNotEmpty()) {
                throw TaskGraphException.RequirementsNotMet(graph.taskId, node.nodeId, unmet)
            }
        }
        return graph.copy(
            nodes = graph.nodes.map {
                if (it.nodeId == event.nodeId) it.copy(state = event.newState) else it
            }
        )
    }
}
