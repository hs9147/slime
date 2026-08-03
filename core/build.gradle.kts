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
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnitPlatform()
}
