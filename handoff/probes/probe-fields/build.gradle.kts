plugins { kotlin("multiplatform") version "2.5.0" }
kotlin {
    jvmToolchain(25)
    jvm { mainRun { mainClass = "MainKt" } }
    linuxX64 { binaries.executable { entryPoint = "main" } }
    sourceSets { commonMain.dependencies { implementation("com.fromwau.kern:logger:0.7.0") } }
}
