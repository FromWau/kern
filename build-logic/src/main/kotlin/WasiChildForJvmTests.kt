import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.the
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinJsCompilation
import org.jetbrains.kotlin.gradle.targets.js.dsl.KotlinJsBinaryMode
import org.jetbrains.kotlin.gradle.targets.wasm.wasmtime.WasmtimeEnvSpec

/**
 * Builds the WASI compilation [name], from `src/wasmWasi<Name>` with the main code in view, into a module the JVM tests
 * run under wasmtime, as a WASI test cannot start a process. The JVM tests find the module's path in the environment
 * variable [moduleVariable], and wasmtime's in `KERN_WASMTIME`.
 */
@OptIn(ExperimentalWasmDsl::class)
fun KotlinMultiplatformExtension.kernWasiChildForJvmTests(
    name: String,
    moduleVariable: String,
    configure: KotlinJsCompilation.() -> Unit = {},
) {
    wasmWasi {
        val main = compilations.getByName("main")
        val child = compilations.create(name) {
            associateWith(main)
            configure()
        }
        val binary = binaries.executable(child).single { it.mode == KotlinJsBinaryMode.DEVELOPMENT }
        val module = binary.linkTask.flatMap { link ->
            link.destinationDirectory.file(link.compilerOptions.moduleName.map { "$it.wasm" })
        }
        val wasmtime = project.the<WasmtimeEnvSpec>()
        project.tasks
            .withType<Test>()
            .matching { it.name == "jvmTest" || it.name == "jvmTestOnTarget" }
            .configureEach {
                dependsOn(with(wasmtime) { project.wasmtimeSetupTaskProvider })
                inputs.files(binary.linkTask)
                val wasmtimeExecutable = wasmtime.executable
                doFirst {
                    environment(moduleVariable, module.get().asFile.absolutePath)
                    environment("KERN_WASMTIME", wasmtimeExecutable.get())
                }
            }
    }
}
