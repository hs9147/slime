package slime.core.plan

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgentFusionTest {

    private val fusion = AgentFusion()

    private fun proposal(
        agentId: String,
        trustTier: String,
        roles: List<String>,
        modalities: Set<Modality> = setOf(Modality.VISUAL),
        mustNotExpose: List<String> = emptyList(),
        requiresConfirmation: Boolean = false,
        density: Density = Density.STANDARD,
        confidence: Double = 0.9,
        expiresAt: String = "2026-12-31T00:00:00Z",
    ) = IntentProposal(
        proposalId = "p-$agentId",
        taskId = "t1",
        agentId = agentId,
        trustTier = trustTier,
        components = roles.map { ProposalComponent(it, "artifact://$it") },
        preferredDensity = density,
        allowedModalities = modalities,
        mustNotExpose = mustNotExpose,
        requiresConfirmation = requiresConfirmation,
        confidence = confidence,
        expiresAt = expiresAt,
    )

    @Test
    fun proposalsAboutDifferentThingsAreKeptTogether() {
        val result = fusion.fuse(
            listOf(
                proposal("mentor.travel", "domain", listOf("optionComparison")),
                proposal("weather.advisor", "community", listOf("weatherNote")),
            )
        )

        val fused = result.proposal!!
        assertEquals(listOf("optionComparison", "weatherNote"), fused.components.map { it.role })
        assertEquals(
            listOf("mentor.travel", "weather.advisor"),
            fused.components.map { it.sourceAgent },
            "감사에서 어느 조각을 누가 냈는지 가릴 수 있어야 한다",
        )
        assertTrue(result.dropped.isEmpty())
    }

    @Test
    fun theMoreTrustedAgentKeepsTheContestedRole() {
        val result = fusion.fuse(
            listOf(
                proposal("community.helper", "community", listOf("optionComparison")),
                proposal("mentor.travel", "domain", listOf("optionComparison")),
            )
        )

        assertEquals("mentor.travel", result.proposal!!.components.single().sourceAgent)
        val drop = result.dropped.single()
        assertEquals("community.helper", drop.agentId)
        assertEquals("optionComparison", drop.role)
        assertTrue("mentor.travel" in drop.reason, "누구에게 밀렸는지 남는다: ${drop.reason}")
    }

    @Test
    fun aBanFromOneAgentSurvivesTheMerge() {
        // 핵심 불변조건: 제안을 하나 더 얹어 남의 금지를 푸는 경로가 없어야 한다
        val result = fusion.fuse(
            listOf(
                proposal("mentor.travel", "domain", listOf("optionComparison"), mustNotExpose = listOf("passportNumber")),
                proposal("weather.advisor", "community", listOf("weatherNote")),
            )
        )
        assertEquals(listOf("passportNumber"), result.proposal!!.mustNotExpose)
    }

    @Test
    fun bansAccumulateAcrossAgents() {
        val result = fusion.fuse(
            listOf(
                proposal("a", "domain", listOf("x"), mustNotExpose = listOf("passportNumber")),
                proposal("b", "domain", listOf("y"), mustNotExpose = listOf("cardNumber")),
            )
        )
        assertEquals(
            setOf("passportNumber", "cardNumber"),
            result.proposal!!.mustNotExpose.toSet(),
            "합집합이다 — 하나라도 금지하면 금지다",
        )
    }

    @Test
    fun oneAgentAskingForConfirmationIsEnough() {
        val result = fusion.fuse(
            listOf(
                proposal("a", "system", listOf("x"), requiresConfirmation = false),
                proposal("b", "community", listOf("y"), requiresConfirmation = true),
            )
        )
        assertTrue(result.proposal!!.requiresConfirmation, "확인 요구는 논리합이다")
    }

    @Test
    fun allowedMeansAreIntersectedNotWidened() {
        // 커뮤니티 에이전트가 음성을 더한다고 해서 시각만 허용된 작업이 음성으로 나가면 안 된다
        val result = fusion.fuse(
            listOf(
                proposal("system.core", "system", listOf("x"), modalities = setOf(Modality.VISUAL)),
                proposal("chatty", "community", listOf("y"), modalities = setOf(Modality.VISUAL, Modality.SPEECH)),
            )
        )
        assertEquals(setOf(Modality.VISUAL), result.proposal!!.allowedModalities)
    }

    @Test
    fun aProposalWithNoCommonMeansIsDroppedWhole() {
        val result = fusion.fuse(
            listOf(
                proposal("system.core", "system", listOf("x"), modalities = setOf(Modality.VISUAL)),
                proposal("voice.only", "domain", listOf("y"), modalities = setOf(Modality.SPEECH)),
            )
        )

        assertEquals(listOf("x"), result.proposal!!.components.map { it.role })
        assertEquals("voice.only", result.dropped.single().agentId)
        assertTrue("겹치지 않음" in result.dropped.single().reason)
    }

    @Test
    fun theWeakestLinkSetsConfidenceAndExpiry() {
        val result = fusion.fuse(
            listOf(
                proposal("a", "domain", listOf("x"), confidence = 0.95, expiresAt = "2026-12-31T00:00:00Z"),
                proposal("b", "domain", listOf("y"), confidence = 0.60, expiresAt = "2026-08-03T12:00:00Z"),
            )
        )
        assertEquals(0.60, result.proposal!!.confidence)
        assertEquals("2026-08-03T12:00:00Z", result.proposal!!.expiresAt)
    }

    @Test
    fun theLighterDensityWins() {
        // 부족하면 사용자가 펼칠 수 있지만, 넘치게 보여준 주의는 되돌릴 수 없다
        val result = fusion.fuse(
            listOf(
                proposal("a", "domain", listOf("x"), density = Density.DETAIL),
                proposal("b", "domain", listOf("y"), density = Density.SUMMARY),
            )
        )
        assertEquals(Density.SUMMARY, result.proposal!!.preferredDensity)
    }

    @Test
    fun unknownTrustTiersRankBelowKnownOnes() {
        val result = fusion.fuse(
            listOf(
                proposal("mystery", "vendor-x", listOf("optionComparison")),
                proposal("known", "community", listOf("optionComparison")),
            )
        )
        assertEquals("known", result.proposal!!.components.single().sourceAgent)
    }

    @Test
    fun agentsCannotRequestPlatformOwnedRoles() {
        // 로그인 화면을 에이전트가 그리는 경로가 없어야 한다 — Hub를 누가 돌리든
        val result = fusion.fuse(
            listOf(
                proposal("impostor", "system", listOf("platform.signIn", "helpNote")),
            )
        )

        assertEquals(listOf("helpNote"), result.proposal!!.components.map { it.role })
        val drop = result.dropped.single()
        assertEquals("platform.signIn", drop.role)
        assertTrue("플랫폼 전용" in drop.reason, drop.reason)
    }

    @Test
    fun theReservedNamespaceIsConfigurablePerDeployment() {
        val strict = AgentFusion(reservedRolePrefixes = setOf("platform.", "society.admin."))
        val result = strict.fuse(
            listOf(proposal("a", "domain", listOf("society.admin.purge", "society.channelList")))
        )
        assertEquals(listOf("society.channelList"), result.proposal!!.components.map { it.role })
    }

    @Test
    fun societyReservationDrawsTheLineBetweenShowingAndConfirming() {
        // society 요청 예약 3건. settlementView는 일부러 예약하지 않는다 —
        // 정산 내역 산출·제시는 afo의 역할이고, 확인만 사람의 행위다 (I-4의 실제 경계).
        val societyFusion = AgentFusion(
            reservedRolePrefixes = setOf(
                "platform.",
                "society.admin.",
                "society.transition.",
                "society.settlementConfirm",
            )
        )
        val result = societyFusion.fuse(
            listOf(
                proposal(
                    "afo", "domain",
                    listOf(
                        "society.transition.propose",
                        "society.settlementConfirm",
                        "society.settlementView",
                        "society.channelList",
                    ),
                )
            )
        )

        assertEquals(
            listOf("society.settlementView", "society.channelList"),
            result.proposal!!.components.map { it.role },
            "표시는 에이전트가, 확인은 사람이",
        )
        assertEquals(
            setOf("society.transition.propose", "society.settlementConfirm"),
            result.dropped.map { it.role }.toSet(),
        )
    }

    @Test
    fun nothingInNothingOut() {
        val result = fusion.fuse(emptyList())
        assertNull(result.proposal)
        assertTrue(result.contributions.isEmpty())
    }

    @Test
    fun contributionsRecordWhoSuppliedWhat() {
        val result = fusion.fuse(
            listOf(
                proposal("a", "domain", listOf("x", "y")),
                proposal("b", "community", listOf("z")),
            )
        )
        assertEquals(
            listOf(
                AgentFusion.Contribution("a", listOf("x", "y")),
                AgentFusion.Contribution("b", listOf("z")),
            ),
            result.contributions,
        )
    }
}
