import org.jetbrains.kotlin.gradle.targets.js.npm.tasks.KotlinNpmInstallTask
import org.jetbrains.kotlin.gradle.targets.js.npm.tasks.KotlinToolingSetupTask

plugins {
    id("kern-publish") apply false
    alias(libs.plugins.kotlinSerialization) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.composeMultiplatform) apply false
}

// KT-92901: a yarn that waits more than a minute for another one (--mutex network) exits 0 and installs nothing, so
// the tests then miss kotlin-web-helpers. One yarn task at a time never waits. Remove with a Kotlin that holds the fix.
abstract class YarnQueue : BuildService<BuildServiceParameters.None>

val yarnQueue = gradle.sharedServices.registerIfAbsent("yarnQueue", YarnQueue::class) { maxParallelUsages = 1 }

/** Fails a yarn task that passed without installing, which a yarn of another build on the machine can still cause. */
fun Task.requireInstalled(nodeModules: Provider<Directory>) {
    val marker = nodeModules.map { it.file(".yarn-integrity").asFile }
    doLast { check(marker.get().exists()) { "yarn passed but installed nothing: ${marker.get()} is missing" } }
}

tasks.withType<KotlinNpmInstallTask>().configureEach {
    usesService(yarnQueue)
    requireInstalled(nodeModules)
}
tasks.withType<KotlinToolingSetupTask>().configureEach {
    usesService(yarnQueue)
    requireInstalled(nodeModules)
}
