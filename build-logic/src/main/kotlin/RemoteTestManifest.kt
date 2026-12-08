import groovy.json.JsonOutput
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.Serializable

/**
 * One Kotlin/Native test binary as its test task would run it. [binary] and [workingDir] are relative to the root
 * project's directory when they lie inside it.
 */
data class RemoteTest(
    val task: String,
    val binary: String,
    val workingDir: String,
    val args: List<String>,
    val environment: Map<String, String>,
) : Serializable

/**
 * Writes [manifest]: the Kotlin/Native test binaries of [target] that exist, each with the working directory,
 * arguments and environment its test task sets, so a host that cannot build them can still run them as Gradle would.
 */
@DisableCachingByDefault(because = "Writing a small file is cheaper than caching it")
abstract class RemoteTestManifest : DefaultTask() {
    @get:Input
    abstract val target: Property<String>

    @get:Input
    abstract val tests: ListProperty<RemoteTest>

    /** Environment values hold absolute paths, so a runner rewrites this prefix to its own checkout. */
    @get:Input
    abstract val rootPath: Property<String>

    @get:Internal
    abstract val rootDirectory: DirectoryProperty

    /** The test tasks' input files, so the binaries and what they start are linked first. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val testInputs: ConfigurableFileCollection

    @get:OutputFile
    abstract val manifest: RegularFileProperty

    @TaskAction
    fun write() {
        val root = rootDirectory.get().asFile
        val linked = tests.get().filter { root.resolve(it.binary).isFile }.map { test ->
            mapOf(
                "task" to test.task,
                "binary" to test.binary,
                "workingDir" to test.workingDir,
                "args" to test.args,
                "environment" to test.environment.toSortedMap(),
            )
        }
        val json = mapOf("target" to target.get(), "root" to rootPath.get(), "tests" to linked)
        manifest.get().asFile.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(json)) + "\n")
    }
}
