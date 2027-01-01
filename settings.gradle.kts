@file:Suppress("UnstableApiUsage")

rootProject.name = "kern"

pluginManagement {
    includeBuild("build-logic")

    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        gradlePluginPortal()
        maven("https://maven.frommhund.xyz/releases") {
            mavenContent { includeGroupAndSubgroups("com.fromwau") }
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()

        // The tools the JS, Wasm and WASI tests run with. The Kotlin plugin would add these repositories to the
        // project, which the mode above forbids, so they are declared here and the kern-module convention turns the
        // plugin's off.
        ivy("https://nodejs.org/dist") {
            patternLayout { artifact("v[revision]/[artifact]-v[revision]-[classifier].[ext]") }
            metadataSources { artifact() }
            content { includeModule("org.nodejs", "node") }
        }
        ivy("https://github.com/yarnpkg/yarn/releases/download") {
            patternLayout { artifact("v[revision]/[artifact](-v[revision]).[ext]") }
            metadataSources { artifact() }
            content { includeModule("com.yarnpkg", "yarn") }
        }
        ivy("https://github.com/WebAssembly/binaryen/releases/download") {
            patternLayout { artifact("version_[revision]/binaryen-version_[revision]-[classifier].[ext]") }
            metadataSources { artifact() }
            content { includeModule("com.github.webassembly", "binaryen") }
        }
        ivy("https://github.com/bytecodealliance/wasmtime/releases/download") {
            patternLayout { artifact("v[revision]/[artifact]-v[revision]-[classifier].[ext]") }
            metadataSources { artifact() }
            content { includeModule("bytecodealliance.wasmtime", "wasmtime") }
        }
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

gradle.lifecycle.beforeProject {
    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }
}

include(":result")
include(":result-test")
include(":result-coroutines")
include(":text")
include(":host")
include(":path")
include(":ffm")
include(":test-support")
include(":terminal")
include(":terminal-test")
include(":terminal-coroutines")
include(":logger")
include(":logger-file")
include(":logger-sentry")
include(":logger-slf4j")
include(":logger-test")
include(":logger-benchmark")
include(":crash-screen")
include(":dirs")
include(":fs")
include(":fs-test")
include(":fs-coroutines")
include(":permissions")
include(":permissions-test")
include(":fuzzy")
include(":number")
include(":time")
include(":process")
include(":process-test")
include(":env")
include(":exec")
include(":exec-coroutines")
include(":exec-test")
include(":socket")
