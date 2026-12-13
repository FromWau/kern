import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import java.io.File

private const val DRIVER_CALL = "new WASI("
private const val DRIVER_MARKER = "env, });"
private const val DRIVER_REWRITE = "env: { ...env, TMPDIR: '/tmp' }, preopens: { '/tmp': %s } });"

/**
 * Makes the WASI tests of this module run with `/tmp` pre-opened onto `<build>/wasi-root` and `TMPDIR` set to `/tmp`,
 * on Node.js and on wasmtime: Kotlin's generated Node driver gives `new WASI(...)` no preopens, and its wasmtime runner
 * passes no `--dir`.
 */
fun Project.wasiTestPreopen() {
    val root = layout.buildDirectory.dir("wasi-root").get().asFile
    val drivers = layout.buildDirectory.dir("compileSync/wasmWasi/test/testDevelopmentExecutable/kotlin").get().asFile
    tasks.withType(KotlinJsTest::class.java).matching { it.name == "wasmWasiNodeTest" }.configureEach {
        doFirst(PreopenDriverAction(root, drivers))
    }
    tasks.withType(KotlinJsTest::class.java).matching { it.name == "wasmWasiWasmtimeTest" }.configureEach {
        doFirst(MakeFolderAction(root))
        wasmtimeArgs.addAll("--dir", "${root.absolutePath}::/tmp")
        // Not `--env`: wasmtime lists the inherited variables first, and kern takes a name's first value.
        environment("TMPDIR", "/tmp")
    }
}

private class MakeFolderAction(private val folder: File) : Action<Task> {
    override fun execute(task: Task) {
        folder.mkdirs()
    }
}

/** Only files and strings, so the configuration cache can store it. */
private class PreopenDriverAction(
    private val root: File,
    private val drivers: File,
) : Action<Task> {
    override fun execute(task: Task) {
        root.mkdirs()
        val files = drivers.listFiles { file -> file.isFile && file.extension == "mjs" }.orEmpty()
        val rewrite = DRIVER_REWRITE.format(jsonString(root.absolutePath))
        val holding = files.filter { DRIVER_CALL in it.readText() }
        if (holding.isEmpty()) fail("no .mjs in $drivers holds `$DRIVER_CALL`")
        for (file in holding) {
            val text = file.readText()
            when {
                DRIVER_MARKER in text -> file.writeText(text.replace(DRIVER_MARKER, rewrite))
                rewrite in text -> Unit
                else -> fail("$file holds neither `$DRIVER_MARKER` nor the pre-open rewrite")
            }
        }
    }

    private fun jsonString(value: String): String = buildString {
        append('"')
        for (char in value) {
            when {
                char == '"' -> append("\\\"")
                char == '\\' -> append("\\\\")
                char < ' ' || char == '\u2028' || char == '\u2029' -> append("\\u%04x".format(char.code))
                else -> append(char)
            }
        }
        append('"')
    }

    private fun fail(reason: String): Nothing = throw GradleException(
        "WASI test driver changed, so /tmp cannot be pre-opened: $reason. A Kotlin upgrade changed the generated " +
            "driver; kotlinx-io's build names it KT-65179.",
    )
}
