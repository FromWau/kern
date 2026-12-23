plugins { kotlin("multiplatform") version "2.5.0" }

val kernVersion = "0.7.0"

kotlin {
    jvmToolchain(25)
    jvm { mainRun { mainClass = "MainKt" } }

    sourceSets {
        commonMain.dependencies {
            implementation("com.fromwau.kern:logger:$kernVersion")
            implementation("com.fromwau.kern:logger-file:$kernVersion")
            implementation("com.fromwau.kern:path:$kernVersion")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("com.fromwau.kern:logger-test:$kernVersion")
        }
        jvmMain.dependencies { 
            implementation("com.fromwau.kern:terminal:$kernVersion")
            runtimeOnly("com.fromwau.kern:logger-slf4j:$kernVersion")
            implementation("ch.qos.logback:logback-classic:1.5.18")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-slf4j:1.11.0")
            implementation("com.zaxxer:HikariCP:6.3.0")
            implementation("com.h2database:h2:2.3.232")
            implementation("org.apache.httpcomponents.client5:httpclient5:5.5")
        }
    }
}

tasks.register("writeCp") {
    val cp = configurations.named("jvmRuntimeClasspath")
    val out = layout.projectDirectory.file("cp.txt").asFile
    val classes = tasks.named("jvmMainClasses")
    dependsOn(classes)
    doLast { out.writeText((listOf("build/classes/kotlin/jvm/main", "build/classes/java/jvmMain", "build/processedResources/jvm/main").map { file(it).path } + cp.get().files.map { it.path }).joinToString(":")) }
}
