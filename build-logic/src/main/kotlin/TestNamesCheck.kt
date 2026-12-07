import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Fails on a backtick test name in [sources] that some KMP target cannot hold: Kotlin/Native refuses a comma, and
 * Android's DEX takes only letters, digits, spaces, `-`, `_` and `$` below U+00A1.
 */
abstract class TestNamesCheck : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** Written when every name passes, so an unchanged tree is not scanned again. */
    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val refused = sources.files.filter { it.extension == "kt" }.flatMap { file ->
            TEST_NAME.findAll(file.readText()).map { it.groupValues[1] }
                .filter { name -> name.any { !it.fitsEveryTarget() } }
                .map { name -> "${file.path}: `$name`" }
        }
        if (refused.isNotEmpty()) {
            val chars = "letters, digits, spaces, - and _"
            throw GradleException("Test names may hold only $chars:\n" + refused.joinToString("\n"))
        }
        report.get().asFile.writeText("ok\n")
    }

    private fun Char.fitsEveryTarget(): Boolean = isLetterOrDigit() || this in " -_$" || code >= 0xa1

    private companion object {
        val TEST_NAME = Regex("fun `([^`]+)`")
    }
}
