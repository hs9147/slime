plugins {
    kotlin("jvm")
    application
    // 반입 형태가 실행 가능 아티팩트로 확정돼 있다 (docs/feasible-scope.md).
    // 서버에서 빌드하지 않으므로 의존성까지 담은 단일 jar이어야 한다.
    id("com.gradleup.shadow") version "8.3.5"
}

repositories { mavenCentral() }

dependencies {
    implementation(project(":core"))
    implementation("io.ktor:ktor-server-core-jvm:3.0.3")
    implementation("io.ktor:ktor-server-netty-jvm:3.0.3")
    implementation("io.ktor:ktor-server-websockets-jvm:3.0.3")
    // SLF4J 프로바이더가 없으면 Ktor·애플리케이션 로그가 전부 NOP으로 버려진다.
    // 배포 아티팩트에서 이것이 빠지면 무엇이 잘못됐는지 알 방법이 사라진다.
    runtimeOnly("ch.qos.logback:logback-classic:1.5.12")
    testImplementation(kotlin("test"))
    // 실제 채널 프로토콜을 구동하는 통합 테스트 (브라우저 없이 CI에서 동작)
    testImplementation("io.ktor:ktor-server-test-host-jvm:3.0.3")
    testImplementation("io.ktor:ktor-client-websockets-jvm:3.0.3")
}

kotlin { jvmToolchain(21) }
application { mainClass.set("slime.hub.dev.MainKt") }

// 정적 산출물 경로를 저장소 루트 기준으로 해석한다
tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
    // -Dslime.*는 Gradle JVM이 받는다. 애플리케이션 JVM으로 넘기지 않으면
    // 포트·리스 지정이 조용히 무시되고 기본값으로 뜬다.
    listOf("slime.port", "slime.webdist", "slime.lease").forEach { key ->
        providers.systemProperty(key).orNull?.let { systemProperty(key, it) }
    }
}
tasks.test { useJUnitPlatform() }
