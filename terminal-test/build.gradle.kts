plugins {
    id("kern-module")
}

description = "A test Terminal for kern:terminal: RecordingTerminal keeps what each stream was sent and fails a " +
    "stream's writes when told to."

kotlin {
    // The same targets as terminal, so the tests of anything that writes to a terminal can use this one.
    kernTerminalTargets()
    compilerOptions {
        optIn.add("com.fromwau.kern.text.InternalKernApi")
    }
    js {
        // The terminal's own tests, which use this module, are bundled as kern-terminal-test, the name this module's
        // JS file would get.
        outputModuleName = "kern-terminal-testing"
    }

    sourceSets {
        commonMain.dependencies {
            // api: RecordingTerminal is a Terminal and reports WriteErrors.
            api(project(":terminal"))

            implementation(libs.kotlinx.atomicfu)
            // RecordingTerminal.readInRecords builds each record as an OsString.
            implementation(project(":path"))
            // RecordingTerminal reads its input through terminal's StandardInput, marked with text's InternalKernApi,
            // and reads and builds each Write's bytes with text's UTF-8 codec.
            implementation(project(":text"))
        }

        commonTest.dependencies {
            implementation(project(":result-test"))
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
