plugins {
    kotlin("jvm")
}

repositories {
    mavenCentral()
}

dependencies {
    // JsonElement 트리 파싱만 사용 — 컴파일러 플러그인 불필요
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    // 정책 소스(YAML) 파싱 — 컴파일 시점에만 사용, 평가기는 YAML을 모른다
    implementation("org.yaml:snakeyaml:2.2")
    testImplementation(kotlin("test"))
    // 생성된 UIPlan이 contracts/ 스키마를 통과하는지 검증 (CI 게이트 1)
    testImplementation("com.networknt:json-schema-validator:1.5.1")
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnitPlatform()
}
