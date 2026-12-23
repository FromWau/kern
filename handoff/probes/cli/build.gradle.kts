plugins { kotlin("multiplatform") version "2.5.0" }

val kernVersion = "0.7.0"

kotlin {
    jvmToolchain(25)
    jvm { mainRun { mainClass = "MainKt" } }
    linuxX64 { binaries.executable { entryPoint = "main" } }
    sourceSets {
        commonMain.dependencies {
            implementation("com.fromwau.kern:logger:$kernVersion")
            implementation("com.fromwau.kern:logger-file:$kernVersion")
            implementation("com.fromwau.kern:process:$kernVersion")
            implementation("com.fromwau.kern:path:$kernVersion")
            implementation("com.fromwau.kern:terminal:$kernVersion")
            implementation("com.fromwau:klap:0.6.2")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("com.fromwau.kern:logger-test:$kernVersion")
            implementation("com.fromwau.kern:result-test:$kernVersion")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
    }
}

val jvmLibs by tasks.registering(Sync::class) {
    val main = kotlin.jvm().compilations["main"]
    from(main.output.allOutputs) { into("classes") }
    from(main.runtimeDependencyFiles!!) { into("lib") }
    into(layout.buildDirectory.dir("run"))
}
