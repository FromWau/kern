plugins {
    id("kern-module")
}

description = "A test double for kern:permissions: FakePermissions holds the grants a test chooses, answers each " +
    "request as scripted, and records what was requested."

kotlin {
    sourceSets {
        commonMain.dependencies {
            // api: FakePermissions is a Permissions.
            api(project(":permissions"))
        }

        commonTest.dependencies {
            implementation(project(":result-test"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
