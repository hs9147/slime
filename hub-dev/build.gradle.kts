plugins {
    kotlin("jvm")
    application
}

repositories { mavenCentral() }

dependencies {
    implementation(project(":core"))
    implementation("io.ktor:ktor-server-core-jvm:3.0.3")
    implementation("io.ktor:ktor-server-netty-jvm:3.0.3")
    implementation("io.ktor:ktor-server-websockets-jvm:3.0.3")
    testImplementation(kotlin("test"))
    // 실제 채널 프로토콜을 구동하는 통합 테스트 (브라우저 없이 CI에서 동작)
    testImplementation("io.ktor:ktor-server-test-host-jvm:3.0.3")
    testImplementation("io.ktor:ktor-client-websockets-jvm:3.0.3")
}

kotlin { jvmToolchain(21) }
application { mainClass.set("slime.hub.dev.MainKt") }

// 정적 산출물 경로를 저장소 루트 기준으로 해석한다
tasks.named<JavaExec>("run") { workingDir = rootProject.projectDir }
tasks.test { useJUnitPlatform() }
