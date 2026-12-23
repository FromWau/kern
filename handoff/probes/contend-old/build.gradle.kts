plugins { kotlin("multiplatform") version "2.5.0" }
kotlin {
    linuxX64 { binaries.executable { entryPoint = "main" } }
    sourceSets { commonMain.dependencies { implementation("com.fromwau.kern:logger:0.7.0"); implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0") } }
}
