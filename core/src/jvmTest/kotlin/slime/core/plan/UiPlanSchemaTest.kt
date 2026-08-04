package slime.core.plan

import com.fasterxml.jackson.databind.ObjectMapper
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.SchemaLocation
import com.networknt.schema.SpecVersion
import slime.core.policy.PolicyCompiler
import slime.core.policy.PolicyEngine
import java.io.File
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * CI 게이트 1: 코드가 생성한 UIPlan이 contracts/ui-plan.schema.json을
 * 실제로 통과하는지 검증한다. 스키마와 구현이 어긋나면 여기서 깨진다.
 */
class UiPlanSchemaTest {

    private val contractsDir = File("../contracts").absoluteFile.normalize()

    private val factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012) { builder ->
        builder.schemaMappers { mappers ->
            // $id가 https://slime.dev/... 이므로 네트워크 대신 로컬 파일로 매핑
            mappers.mapPrefix("https://slime.dev/contracts/v1/", contractsDir.toURI().toString())
        }
    }

    private val schema = factory.getSchema(
        SchemaLocation.of("https://slime.dev/contracts/v1/ui-plan.schema.json")
    )

    @Test
    fun generatedDistributionManifestValidatesAgainstContractSchema() {
        val table = PolicyCompiler.compile(
            javaClass.getResourceAsStream("/policy-source/default.yaml")!!
                .readBytes().decodeToString()
        ).table
        val planner = VariantPlanner(PolicyEngine())

        val request = PlanRequest(
            taskId = "trip.plan.seoul", stateVersion = 12, taskRisk = "low",
            proposal = IntentProposal(
                proposalId = "01J6TEST", taskId = "trip.plan.seoul",
                agentId = "mentor.travel", trustTier = "domain",
                components = listOf(
                    ProposalComponent(
                        "optionComparison", "artifact://travel/options/7",
                        actions = listOf("select"), risk = "low", privacy = "personal",
                        summary = "3박 4일",
                    )
                ),
                preferredDensity = Density.STANDARD,
                confidence = 0.91, expiresAt = "2026-08-02T10:15:00+09:00",
            ),
            target = DeviceView("device:foldable.a", "foldable"),
            trigger = "demo", snapshotRef = "snapshot://task/seoul/v12",
        )

        val distribution = planner.distribute(
            table, request,
            listOf(
                DeviceView("device:foldable.a", "foldable"),
                DeviceView("device:watch.a", "watch"),
                DeviceView("device:wall.a", "publicDisplay"),
            ),
            interactiveDevice = "device:foldable.a",
        )

        val schema = factory.getSchema(
            SchemaLocation.of("https://slime.dev/contracts/v1/ui-distribution.schema.json")
        )
        val json = PlanJson.toJson(distribution).toString()
        val errors = schema.validate(ObjectMapper().readTree(json))
        assertTrue(errors.isEmpty(), "스키마 위반:\n" + errors.joinToString("\n") + "\n$json")
    }

    @Test
    fun generatedPlansValidateAgainstContractSchema() {
        val table = PolicyCompiler.compile(
            javaClass.getResourceAsStream("/policy-source/default.yaml")!!
                .readBytes().decodeToString()
        ).table
        val planner = VariantPlanner(PolicyEngine())

        val proposal = IntentProposal(
            proposalId = "01J6TEST",
            taskId = "trip.plan.seoul",
            agentId = "mentor.travel",
            trustTier = "domain",
            components = listOf(
                ProposalComponent("optionComparison", "artifact://travel/options/7",
                    actions = listOf("select", "expand"), risk = "low", privacy = "personal")
            ),
            preferredDensity = Density.STANDARD,
            confidence = 0.91,
            expiresAt = "2026-08-02T10:15:00+09:00",
        )

        val requests = listOf(
            // allow 경로 (워치 + 걷기)
            PlanRequest(
                taskId = "trip.plan.seoul", stateVersion = 12, taskRisk = "low",
                proposal = proposal,
                target = DeviceView("device:watch.a", "watch"),
                facts = listOf(ContextFactView("cf-91", "mobility", "walking", 0.86)),
                trigger = "context:mobility", snapshotRef = "snapshot://task/seoul/v12",
            ),
            // requireConfirmation 경로 (고위험)
            PlanRequest(
                taskId = "trip.plan.seoul", stateVersion = 12, taskRisk = "high",
                proposal = proposal,
                target = DeviceView("device:foldable.a", "foldable"),
                trigger = "task:review", snapshotRef = "snapshot://task/seoul/v12",
            ),
        )

        val mapper = ObjectMapper()
        for (request in requests) {
            val outcome = planner.plan(table, request)
            val plan = assertIs<PlanOutcome.Planned>(outcome).plan
            val json = PlanJson.toJson(plan).toString()

            val errors = schema.validate(mapper.readTree(json))
            assertTrue(
                errors.isEmpty(),
                "스키마 위반 (${request.target.surface}):\n" +
                    errors.joinToString("\n") { "  - $it" } + "\nJSON: $json"
            )
        }
    }
}
