plugins { kotlin("multiplatform") version "2.5.0" }

val kernVersion = "0.7.0"

kotlin {
    jvmToolchain(25)
    jvm { mainRun { mainClass = "MainKt" } }
    linuxX64 { binaries.executable { entryPoint = "main" } }
    js { nodejs { testTask { useMocha { timeout = "60s" } } }; binaries.executable() }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs { nodejs(); binaries.executable() }
    sourceSets {
        commonMain.dependencies {
            implementation("com.fromwau.kern:logger:$kernVersion")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("com.fromwau.kern:logger-test:$kernVersion")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
        jvmMain.dependencies {
            implementation("com.fromwau.kern:logger-sentry:$kernVersion")
            implementation("io.sentry:sentry-kotlin-multiplatform:0.27.0")
        }
    }
}
