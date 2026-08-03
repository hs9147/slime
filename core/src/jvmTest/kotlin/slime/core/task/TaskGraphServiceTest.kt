package slime.core.task

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TaskGraphServiceTest {

    private fun sampleGraph() = TaskGraph(
        taskId = "msg.reply.7f3a",
        version = 0,
        intent = "replyToMessage",
        risk = Risk.LOW,
        nodes = listOf(
            TaskNode("n1", NodeKind.REVIEW, NodeState.ACTIVE),
            TaskNode("n2", NodeKind.COMPOSE, NodeState.PENDING, requires = listOf("n1")),
            TaskNode("n3", NodeKind.CONFIRM, NodeState.PENDING, requires = listOf("n2"), risk = Risk.MEDIUM),
        ),
        owner = Owner("u1", "device:watch.a"),
    )

    private fun service() = TaskGraphService().also { it.create(sampleGraph()) }

    @Test
    fun versionIncrementsMonotonically() {
        val svc = service()
        val r1 = svc.apply(TaskEvent.NodeStateChange("e1", "msg.reply.7f3a", 0, "n1", NodeState.DONE))
        assertEquals(1, r1.graph.version)
        val r2 = svc.apply(TaskEvent.NodeStateChange("e2", "msg.reply.7f3a", 1, "n2", NodeState.ACTIVE))
        assertEquals(2, r2.graph.version)
    }

    @Test
    fun staleVersionIsRejected() {
        val svc = service()
        svc.apply(TaskEvent.NodeStateChange("e1", "msg.reply.7f3a", 0, "n1", NodeState.DONE))
        assertFailsWith<TaskGraphException.VersionConflict> {
            svc.apply(TaskEvent.NodeStateChange("e2", "msg.reply.7f3a", 0, "n2", NodeState.ACTIVE))
        }
    }

    @Test
    fun duplicateEventIdReplaysWithoutMutation() {
        val svc = service()
        val first = svc.apply(TaskEvent.NodeStateChange("e1", "msg.reply.7f3a", 0, "n1", NodeState.DONE))
        assertFalse(first.replayed)
        // 동일 eventId 재전송 — expectedVersion이 낡았어도 저장된 결과를 반환해야 한다
        val replay = svc.apply(TaskEvent.NodeStateChange("e1", "msg.reply.7f3a", 0, "n1", NodeState.DONE))
        assertTrue(replay.replayed)
        assertEquals(first.graph, replay.graph)
        assertEquals(1, svc.get("msg.reply.7f3a").version)
    }

    @Test
    fun cannotActivateNodeWithUnmetRequirements() {
        val svc = service()
        val e = assertFailsWith<TaskGraphException.RequirementsNotMet> {
            svc.apply(TaskEvent.NodeStateChange("e1", "msg.reply.7f3a", 0, "n2", NodeState.ACTIVE))
        }
        assertTrue("n1" in e.message!!)
    }

    @Test
    fun illegalTransitionIsRejected() {
        val svc = service()
        // PENDING -> DONE은 불가 (ACTIVE를 거쳐야 함)
        assertFailsWith<TaskGraphException.IllegalTransition> {
            svc.apply(TaskEvent.NodeStateChange("e1", "msg.reply.7f3a", 0, "n2", NodeState.DONE))
        }
        // DONE은 종결 상태
        svc.apply(TaskEvent.NodeStateChange("e2", "msg.reply.7f3a", 0, "n1", NodeState.DONE))
        assertFailsWith<TaskGraphException.IllegalTransition> {
            svc.apply(TaskEvent.NodeStateChange("e3", "msg.reply.7f3a", 1, "n1", NodeState.ACTIVE))
        }
    }

    @Test
    fun suspendAndResume() {
        val svc = service()
        svc.apply(TaskEvent.NodeStateChange("e1", "msg.reply.7f3a", 0, "n1", NodeState.SUSPENDED))
        assertEquals(NodeState.SUSPENDED, svc.get("msg.reply.7f3a").node("n1").state)
        svc.apply(TaskEvent.NodeStateChange("e2", "msg.reply.7f3a", 1, "n1", NodeState.ACTIVE))
        assertEquals(NodeState.ACTIVE, svc.get("msg.reply.7f3a").node("n1").state)
    }

    @Test
    fun handoffUpdatesActiveDevice() {
        val svc = service()
        val r = svc.apply(TaskEvent.SetActiveDevice("e1", "msg.reply.7f3a", 0, "device:foldable.a"))
        assertEquals("device:foldable.a", r.graph.owner.activeDevice)
        assertEquals(1, r.graph.version)
    }

    @Test
    fun graphValidationRejectsUnknownRequires() {
        assertFailsWith<IllegalArgumentException> {
            TaskGraph(
                taskId = "t", version = 0, intent = "x", risk = Risk.LOW,
                nodes = listOf(TaskNode("n1", NodeKind.REVIEW, NodeState.PENDING, requires = listOf("ghost"))),
                owner = Owner("u1"),
            )
        }
    }
}
