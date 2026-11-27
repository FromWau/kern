plugins {
    id("kern-module")
}

description = "Approximate string matching for Kotlin Multiplatform: a \"did you mean\" suggestion " +
    "and edit distance."

kotlin {
    kernEveryTarget()
}
