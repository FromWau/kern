import org.gradle.internal.component.resolution.failure.exception.AbstractResolutionFailureException
import org.gradle.internal.exceptions.MultiCauseException

// CI's warm-up job runs this as `--init-script`, so the jobs after it find every dependency in the Gradle home it
// caches. It downloads every resolvable configuration's external artifacts, compiling nothing, and runs the Kotlin
// plugin's tool setups, whose Node.js, Yarn, Binaryen and wasmtime come through configurations of their own.

gradle.lifecycle.beforeProject {
    // Declared in here: Gradle isolates this action, which may hold no reference to the script.
    val toolSetups = setOf(
        "kotlinNodeJsSetup",
        "kotlinYarnSetup",
        "kotlinWasmNodeJsSetup",
        "kotlinWasmYarnSetup",
        "kotlinWasmBinaryenSetup",
        "kotlinWasmWasmtimeSetup",
    )
    // A failure is allowed only when each root cause is Gradle's own verdict that the graph breaks its matching rules,
    // such as no variant matching the configuration's attributes: internal types, but the one typed signal.
    fun causes(failure: Throwable): List<Throwable> =
        if (failure is MultiCauseException) failure.causes else listOfNotNull(failure.cause)
    fun rootCauses(failure: Throwable): List<Throwable> =
        causes(failure).flatMap(::rootCauses).ifEmpty { listOf(failure) }
    fun isResolutionRuleFailure(failure: Throwable): Boolean =
        rootCauses(failure).all { it is AbstractResolutionFailureException }

    tasks.register("resolveDependencies") {
        description = "Downloads every resolvable configuration's dependencies and the JS and Wasm tools."
        dependsOn(tasks.matching { it.name in toolSetups })
        notCompatibleWithConfigurationCache("collects the failures of a lenient resolution")
        // Resolved in the action, not declared as inputs: an input's build dependencies would compile the projects
        // it depends on. External components alone, as a project's own artifacts are not built here.
        // The Kotlin/Native toolchain's archive too: every build resolves it, even where ~/.konan holds it unpacked.
        // AGP's androidJdkImage holds only a file of the Android SDK, and asks for the SDK's location even when lenient:
        // on the arm64 image, which has no SDK, it fails the warm-up and would download nothing anywhere.
        val artifacts = project.configurations
            .filter { it.isCanBeResolved && it.name != "androidJdkImage" }
            .map { configuration ->
                configuration.name to configuration.incoming.artifactView {
                    lenient(true)
                    componentFilter { it is ModuleComponentIdentifier }
                }.artifacts
            }
        doLast {
            // Lenient, as a configuration no consumer resolves can fail to match a variant. Any other failure, such
            // as a 429 that outlasted the retries, fails the task, so no partial Gradle home is saved.
            val failures = artifacts.flatMap { entry ->
                val collection = entry.second
                collection.artifactFiles.files
                collection.failures.filterNot(::isResolutionRuleFailure).map { entry.first to it }
            }
            failures.forEach { failure -> logger.error("${failure.first}: ${failure.second}") }
            if (failures.isNotEmpty()) {
                throw GradleException("${failures.size} dependencies failed to resolve", failures.first().second)
            }
        }
    }
}
