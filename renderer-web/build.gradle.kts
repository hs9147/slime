plugins {
    kotlin("multiplatform")
}

repositories {
    mavenCentral()
}

kotlin {
    js(IR) {
        browser {
            commonWebpackConfig {
                outputFileName = "renderer-web.js"
            }
            testTask {
                // 브라우저(Karma) 테스트는 CI 이관 시 활성화 — 로컬은 nodejs 테스트 사용
                enabled = false
            }
        }
        nodejs()
        binaries.executable()
    }

    sourceSets {
        jsMain.dependencies {
            implementation(project(":core"))
        }
        jsTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
