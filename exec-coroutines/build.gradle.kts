plugins {
    id("kern-module")
}

description = "Coroutine helpers for kern:exec: a child's output as a Flow and its exit as a suspending call."

kotlin {
    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    kernLinuxArm64()

    sourceSets {
        commonMain.dependencies {
            api(project(":exec"))
            // api: the output is a Flow.
            api(libs.kotlinx.coroutines.core)
            // What a detach throws while a cancellation is under way is reported as every kern module reports it.
            implementation(project(":host"))
        }

        commonTest.dependencies {
            implementation(project(":test-support"))
            implementation(project(":result-test"))
            implementation(libs.kotlinx.coroutines.test)
            implementation(project(":exec-test"))
        }
    }
}
