package slime.core.plan

/**
 * Agent Fusion — 여러 에이전트의 제안을 하나로 합친다.
 *
 * 핵심 불변조건은 **병합이 제약을 풀지 못한다**는 것이다. 제안을 하나 더 얹는 것만으로
 * 다른 에이전트가 걸어 둔 금지가 사라진다면, 낮은 신뢰 에이전트가 높은 신뢰 에이전트의
 * 판단을 우회하는 경로가 생긴다. 따라서 합칠 때 제약은 언제나 **더 조이는 쪽**으로 간다:
 * 노출 금지는 합집합, 확인 요구는 논리합, 허용 수단은 교집합.
 *
 * 만료 판정은 여기서 하지 않는다 — 시계를 가진 Hub가 만료된 제안을 걸러 넘긴다.
 */
class AgentFusion(
    /**
     * 에이전트가 요청할 수 없는 역할의 접두.
     *
     * 로그인·계정처럼 플랫폼이 소유하는 표면은 제안 경로로 들어오면 안 된다.
     * Hub 구현이 누구의 것이든(외부 조직이 core를 라이브러리로 안고 Hub를 돌려도)
     * 이 검사를 지나가도록 core에 둔다.
     */
    private val reservedRolePrefixes: Set<String> = setOf("platform."),
) {

    data class Contribution(val agentId: String, val roles: List<String>)

    data class Dropped(val agentId: String, val role: String?, val reason: String)

    data class Result(
        /** 합쳐진 제안. 살아남은 것이 없으면 null. */
        val proposal: IntentProposal?,
        val contributions: List<Contribution>,
        val dropped: List<Dropped>,
    )

    fun fuse(proposals: List<IntentProposal>): Result {
        if (proposals.isEmpty()) return Result(null, emptyList(), emptyList())

        val dropped = mutableListOf<Dropped>()
        // 신뢰 등급이 높은 제안부터 본다. 같은 등급이면 원래 순서를 지킨다(결정적).
        val ordered = proposals.sortedByDescending { trustRank(it.trustTier) }

        val base = ordered.first()
        var modalities = base.allowedModalities
        val accepted = mutableListOf<Pair<IntentProposal, ProposalComponent>>()
        val takenRoles = mutableMapOf<String, IntentProposal>()

        for (proposal in ordered) {
            // 허용 수단은 교집합이다. 겹치는 것이 없으면 이 제안은 통째로 버린다 —
            // 억지로 합치면 누군가는 금지한 수단으로 전달되게 된다.
            val narrowed = modalities intersect proposal.allowedModalities
            if (narrowed.isEmpty()) {
                dropped += Dropped(
                    proposal.agentId, null,
                    "허용 수단이 겹치지 않음 — 합치면 금지된 수단이 열린다",
                )
                continue
            }
            modalities = narrowed

            for (component in proposal.components) {
                val reserved = reservedRolePrefixes.firstOrNull { component.role.startsWith(it) }
                if (reserved != null) {
                    dropped += Dropped(
                        proposal.agentId, component.role,
                        "'$reserved' 역할은 플랫폼 전용 — 제안으로 요청할 수 없다",
                    )
                    continue
                }
                val holder = takenRoles[component.role]
                if (holder != null) {
                    dropped += Dropped(
                        proposal.agentId, component.role,
                        "같은 역할을 ${holder.agentId}(${holder.trustTier})가 이미 맡음",
                    )
                    continue
                }
                takenRoles[component.role] = proposal
                accepted += proposal to component.copy(sourceAgent = proposal.agentId)
            }
        }

        if (accepted.isEmpty()) return Result(null, emptyList(), dropped)

        val survivors = accepted.map { it.first }.distinct()
        val fused = base.copy(
            proposalId = "fused-${base.proposalId}",
            agentId = "agent-fusion",
            components = accepted.map { it.second },
            allowedModalities = modalities,
            // 아래 셋은 모두 "더 조이는 쪽"이다
            mustShow = survivors.flatMap { it.mustShow }.distinct(),
            mustNotExpose = survivors.flatMap { it.mustNotExpose }.distinct(),
            requiresConfirmation = survivors.any { it.requiresConfirmation },
            // 여럿이 원하면 가벼운 쪽으로 — 부족하면 사용자가 펼칠 수 있지만,
            // 넘치게 보여준 주의는 되돌릴 수 없다
            preferredDensity = survivors.minByOrNull { it.preferredDensity.ordinal }!!.preferredDensity,
            // 합친 결과의 확신은 가장 약한 고리를 넘지 못한다
            confidence = survivors.minOf { it.confidence },
            // 가장 먼저 만료되는 제안이 전체의 유효기간이다
            expiresAt = survivors.minOf { it.expiresAt },
        )

        val contributions = survivors.map { agent ->
            Contribution(
                agent.agentId,
                accepted.filter { it.first === agent }.map { it.second.role },
            )
        }
        return Result(fused, contributions, dropped)
    }

    /** 알 수 없는 등급은 가장 낮게 본다 — 모르는 에이전트에게 우선권을 주지 않는다. */
    private fun trustRank(tier: String): Int = when (tier) {
        "system" -> 3
        "domain" -> 2
        "community" -> 1
        else -> 0
    }
}
