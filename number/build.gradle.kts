plugins {
    id("kern-module")
}

description = "Numbers read alike on every Kotlin Multiplatform target, where the standard library's own reading " +
    "differs: a C hex float to the nearest double."

kotlin {
    kernEveryTarget()
}
