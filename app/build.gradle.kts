plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.example.imitate"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.example.imitate"
        minSdk = 26
        targetSdk = 34
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        versionName = "1.0"
    }
    // 저장소에 같이 넣은 서명 키: 새 apk가 기존 앱 위에 업데이트로 깔림
    signingConfigs {
        create("imit") {
            storeFile = rootProject.file("imitate.jks"); storePassword = "imitate"
            keyAlias = "imitate"; keyPassword = "imitate"
        }
    }
    buildTypes { getByName("debug") { signingConfig = signingConfigs.getByName("imit") } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions {
        unitTests.all {
            it.testLogging {
                showStandardStreams = true
                events("passed", "failed")
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
    }
}
dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
}
