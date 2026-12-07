plugins {
    id("kern-module")
}

description = "Test doubles for kern:exec: a scripted Starter that runs no process."

kotlin {
    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }

    kernLinuxArm64()

    sourceSets {
        commonMain.dependencies {
            api(project(":exec"))

            implementation(libs.kotlinx.atomicfu)
            // api: FakeChild is a SuspendingChild, which it awaits and blocks on through kotlinx-coroutines.
            api(project(":exec-coroutines"))
            // A stopped child's exit code by kern's one rule for it, marked with text's InternalKernApi through host.
            implementation(project(":host"))
        }

        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
