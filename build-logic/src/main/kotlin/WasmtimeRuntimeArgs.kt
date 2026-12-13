import org.gradle.api.internal.tasks.testing.TestExecutionSpec
import org.gradle.api.provider.ListProperty
import org.gradle.api.reflect.TypeOf
import org.jetbrains.kotlin.gradle.internal.testing.TCServiceMessagesTestExecutionSpec
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTestFramework
import org.jetbrains.kotlin.gradle.utils.processes.ProcessLaunchOptions

private const val WASMTIME_ARGS = "wasmtimeArgs"
private val stringList = object : TypeOf<ListProperty<String>>() {}

/**
 * What this wasmtime test task puts before the module on wasmtime's command line, such as `--dir` or
 * `-S inherit-env`: Kotlin's wasmtime runner passes only its own arguments.
 */
val KotlinJsTest.wasmtimeArgs: ListProperty<String>
    get() = extensions.findByType(stringList) ?: project.objects.listProperty(String::class.java).also { args ->
        extensions.add(stringList, WASMTIME_ARGS, args)
        inputs.property(WASMTIME_ARGS, args)
        onTestFrameworkSet {
            if (this !is WasmtimeWithArgs) testFramework = WasmtimeWithArgs(this, args)
        }
    }

private class WasmtimeWithArgs(
    private val kotlinRunner: KotlinJsTestFramework,
    private val args: ListProperty<String>,
) : KotlinJsTestFramework by kotlinRunner {
    override fun createTestExecutionSpec(
        task: KotlinJsTest,
        launchOpts: ProcessLaunchOptions,
        nodeJsArgs: MutableList<String>,
        debug: Boolean,
    ): TestExecutionSpec {
        val spec = kotlinRunner.createTestExecutionSpec(task, launchOpts, nodeJsArgs, debug)
        check(spec is TCServiceMessagesTestExecutionSpec) {
            "Kotlin's wasmtime test runner made a ${spec::class.qualifiedName}, so kern cannot add its wasmtime " +
                "arguments: a Kotlin upgrade changed KotlinWasmtime."
        }
        val module = task.inputFileProperty.get().asFile.absolutePath
        check(module in spec.processArgs) {
            "Kotlin's wasmtime test runner no longer passes the module $module: a Kotlin upgrade changed " +
                "KotlinWasmtime."
        }
        return TCServiceMessagesTestExecutionSpec(
            processLaunchOptions = launchOpts,
            processArgs = args.get() + spec.processArgs.withModulePathRepeated(module),
            checkExitCode = spec.checkExitCode,
            clientSettings = spec.clientSettings,
            dryRunArgs = spec.dryRunArgs?.let { args.get() + it.withModulePathRepeated(module) },
        )
    }
}

/**
 * Kotlin's test runner skips the first two words, Node's path and the script's under Node, but wasmtime gives only
 * one, the module's file name: without the module's path repeated after the module, the runner skips `--include` and
 * runs every test, a dry run included.
 */
private fun List<String>.withModulePathRepeated(module: String): List<String> {
    val afterModule = indexOf(module) + 1
    return take(afterModule) + module + drop(afterModule)
}
