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
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("com.fromwau.kern:logger-test:$kernVersion")
            implementation("com.fromwau.kern:result-test:$kernVersion")
        }
    }
}

val jvmLibs by tasks.registering(Sync::class) {
    val main = kotlin.jvm().compilations["main"]
    from(main.output.allOutputs) { into("classes") }
    from(main.runtimeDependencyFiles!!) { into("lib") }
    into(layout.buildDirectory.dir("run"))
}
