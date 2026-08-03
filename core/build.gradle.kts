plugins {
    kotlin("jvm")
}

repositories {
    mavenCentral()
}

dependencies {
    // JsonElement 트리 파싱만 사용 — 컴파일러 플러그인 불필요
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnitPlatform()
}
