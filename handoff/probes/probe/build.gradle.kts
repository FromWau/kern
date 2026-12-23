plugins { kotlin("multiplatform") version "2.5.0" }
val kernVersion = "0.7.0"
kotlin {
    jvmToolchain(25)
    jvm { mainRun { mainClass = "MainKt" } }
    linuxX64 { binaries.executable { entryPoint = "main" } }
    js { nodejs(); binaries.executable() }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class) wasmJs { nodejs(); binaries.executable() }
    sourceSets {
        commonMain.dependencies { implementation("com.fromwau.kern:logger:$kernVersion") }
        commonTest.dependencies { implementation(kotlin("test")); implementation("com.fromwau.kern:logger-test:$kernVersion") }
        jvmMain.dependencies { implementation("com.fromwau.kern:logger-file:$kernVersion"); implementation("com.fromwau.kern:path:$kernVersion"); implementation("org.slf4j:slf4j-api:2.0.17"); runtimeOnly("com.fromwau.kern:logger-slf4j:$kernVersion") }
        linuxX64Main.dependencies { implementation("com.fromwau.kern:logger-file:$kernVersion") }
    }
}
