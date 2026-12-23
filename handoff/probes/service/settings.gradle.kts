rootProject.name = "trial"
pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement {
    repositories {
        maven(uri("/tmp/claude-1000/s/723638907577/scratchpad/qa-logger2/repo")) { content { includeGroup("com.fromwau.kern") } }
        mavenCentral()
    }
}
