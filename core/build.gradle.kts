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
    // iOS(Kotlin/Native) 타깃은 macOS 빌드 호스트가 필요해 CI 이관 시 추가한다.
    js(IR) {
        nodejs()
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
