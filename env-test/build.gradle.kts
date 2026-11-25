plugins {
    id("kern-module")
}

description = "A test double for kern:env: FakeVariables holds the variables a test chooses."

kotlin {
    // The same targets as env, so the tests of anything that takes Variables can use this one.
    kernAllTargets()

    sourceSets {
        commonMain.dependencies {
            // api: FakeVariables is a Variables.
            api(project(":env"))
        }
    }
}
