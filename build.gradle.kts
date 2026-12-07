plugins {
    id("kern-publish") apply false
    alias(libs.plugins.kotlinSerialization) apply false
}

// kern.webTargets adds JS and Wasm to more modules, which pulls in more npm packages, so each setting keeps its own
// lock: the Kotlin plugin fails a build whose packages differ from its lock.
val yarnLockName = if (findProperty("kern.webTargets")?.toString()?.toBooleanStrict() == true) {
    "yarn-web.lock"
} else {
    "yarn.lock"
}
plugins.withType<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnPlugin> {
    the<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootExtension>().lockFileName = yarnLockName
}
plugins.withType<org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnPlugin> {
    the<org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnRootExtension>().lockFileName = yarnLockName
}
