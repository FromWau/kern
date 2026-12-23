import com.android.build.api.dsl.KotlinMultiplatformAndroidLibraryTarget

plugins {
    id("kern-module")
}

description = "An SLF4J 2.0 provider for kern:logger, added at runtime only: what a library logs through SLF4J " +
    "reaches the sinks of the app's Log, with the MDC, markers and key-value pairs as fields."

kotlin {
    // Declaring a source set by hand switches the default hierarchy off; re-applying it keeps the sets of the targets.
    applyDefaultHierarchyTemplate()

    // The tests find the provider through ServiceLoader there too, from the resources the Android library packs.
    (this as ExtensionAware).extensions.configure<KotlinMultiplatformAndroidLibraryTarget>("android") {
        withHostTest {}
        // Renamed by R8, KernLogger.log would not be found, and SLF4J would drop what was logged while it started.
        optimization {
            consumerKeepRules.publish = true
            consumerKeepRules.file("consumer-rules.pro")
        }
    }

    sourceSets {
        // SLF4J is a Java library, so all of the module's code is in the set the JVM and Android share.
        val jvmAndroidMain = create("jvmAndroidMain") {
            dependsOn(commonMain.get())
        }
        listOf(jvmMain, androidMain).forEach { it.get().dependsOn(jvmAndroidMain) }

        val jvmAndroidTest = create("jvmAndroidTest") {
            dependsOn(commonTest.get())
        }
        jvmTest.get().dependsOn(jvmAndroidTest)
        named("androidHostTest") { dependsOn(jvmAndroidTest) }

        jvmAndroidMain.dependencies {
            // Not api: an app adds this module at runtime only and compiles against neither.
            implementation(project(":logger"))
            implementation(libs.slf4j.api)
        }

        jvmAndroidTest.dependencies {
            implementation(project(":logger-test"))
            implementation(project(":result-test"))
            // The logger's hook for kern's own tests is marked with text's InternalKernApi.
            implementation(project(":text"))
        }

        jvmTest.dependencies {
            implementation(project(":test-support"))
        }
    }
}
