import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    kotlin("multiplatform")
}

repositories {
    mavenCentral()
}

kotlin {
    jvmToolchain(21)

    // Hub (Android/JVM). 렌더러·Hub 서비스가 소비한다.
    jvm()
    // 웹 로컬 정책 게이트의 이식성 실증 타깃 (플랫폼 검토 §5-4).
    js(IR) {
        nodejs()
        // **society가 Node에서 `import`한다** (`ADR-1` 안 A). 종전에는 타깃만 있고
        // 라이브러리 산출물이 없어 **Gradle 안에서 Kotlin/JS끼리만** 쓸 수 있었다
        binaries.library()
    }

    // Kotlin/Native 이식성 게이트.
    //
    // Apple 타깃은 macOS 호스트에서만 컴파일된다 — Linux CI에서는 존재하지 않는다.
    // 그래서 어느 호스트에서나 도는 linuxX64를 함께 둔다. 디바이스 측 코드에 JVM·JS
    // 종속이 섞이는 순간 여기서 깨지므로, macOS 러너를 기다리지 않고도 잡힌다.
    // (실제 iOS 산출물의 검증은 아래 appleTargets가 활성화된 호스트에서 한다.)
    linuxX64()

    val appleTargets = mutableListOf<KotlinNativeTarget>()
    if (org.gradle.internal.os.OperatingSystem.current().isMacOsX) {
        appleTargets += iosArm64()
        appleTargets += iosSimulatorArm64()
        appleTargets += watchosArm64()
    }
    appleTargets.forEach { target ->
        // 디바이스는 정책 테이블과 계획만 받는다 — 컴파일러는 Hub에 남는다 (아키텍처 §5.1)
        target.binaries.framework { baseName = "SlimeCore" }
    }

    sourceSets {
        commonMain.dependencies {
            // JsonElement 트리 파싱만 사용 — 컴파일러 플러그인 불필요. JS·Native 지원.
            // 계약 페이로드(UIPlan 등)가 JsonObject로 오가므로 렌더러에 api로 노출한다.
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        jvmMain.dependencies {
            // 정책 소스(YAML) 파싱 — Hub 전용. 디바이스는 컴파일된 테이블만 받는다.
            implementation("org.yaml:snakeyaml:2.2")
        }
        jvmTest.dependencies {
            // 생성된 UIPlan·토큰이 contracts/ 스키마를 통과하는지 검증 (CI 게이트 1)
            implementation("com.networknt:json-schema-validator:1.5.1")
        }
    }
}

tasks.named<Test>("jvmTest") {
    useJUnitPlatform()
}

/**
 * 정책 표를 컴파일해 **산출물로 낸다** — society가 Node에서 읽는다(`ADR-1` 안 A).
 *
 * `core`의 JS 라이브러리(`binaries.library()`)와 같은 계열이다: **정본은 slime에 남고
 * 소비자는 산출물을 읽는다.** society가 YAML 사본을 지니면 정책이 두 곳에서 갈린다.
 */
// **정본은 `core`가 든다.**
//
// 종전에는 `hub-dev/src/main/resources/`에 있었다 — 개발용 대역의 리소스 파일이
// **배포된 society의 관문**이었다는 뜻이다(`SLIME_POLICY_PATH`가 이 산출물을
// 가리킨다). 대역을 고치는 사람은 자기가 운영 관문을 고친다는 것을 모른다.
//
// `hub-dev`는 그대로 `getResourceAsStream("/policy.yaml")`로 읽는다 —
// `core`에 의존하므로 이 리소스가 그쪽 클래스패스에 그대로 실린다.
val policySource = layout.projectDirectory.file("src/jvmMain/resources/policy.yaml")
val policyOutput = layout.buildDirectory.file("policy/policy.compiled.json")

tasks.register<JavaExec>("compilePolicy") {
    group = "build"
    description = "policy.yaml을 규칙 표 JSON으로 컴파일한다 (society가 읽는다)"
    val main = kotlin.jvm().compilations.getByName("main")
    classpath = files(main.output.allOutputs, main.runtimeDependencyFiles)

    // **실행 JVM을 여기서 못 박는다.** 없으면 이 태스크는 Gradle 자신의 JVM으로
    // 돌고, 클래스는 위의 `jvmToolchain(21)`로 컴파일된다 — 둘이 갈리는 순간
    // `UnsupportedClassVersionError`(class file 65.0 vs 61.0)로 죽는다.
    //
    // 툴체인은 **컴파일에만** 걸리므로 `-Porg.gradle.java.installations.paths`로도
    // 안 풀린다. 되고 안 되고가 "Gradle을 어느 JVM으로 띄웠는가"에 달려 있었다 —
    // JDK 17 호스트에서 실측으로 확인했다.
    javaLauncher.set(
        javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) },
    )
    mainClass.set("slime.core.policy.PolicyCompilerCli")
    argumentProviders.add {
        listOf(policySource.asFile.path, policyOutput.get().asFile.path)
    }
    inputs.file(policySource)
    outputs.file(policyOutput)
}
